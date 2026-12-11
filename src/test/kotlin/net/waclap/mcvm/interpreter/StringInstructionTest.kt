// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.PackedByteArray
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/** 文字列命令（要件 12.1–12.12）のテスト。 */
class StringInstructionTest {

    private val kit = BytecodeTestKit()
    private val functions = HashMap<Int, Pair<String, FrameImage>>()

    init {
        register(I.TADD, "T", "T")
        register(I.C2T, "I")
        register(I.I2T, "I")
        register(I.L2T, "L")
        register(I.F2T, "I")
        register(I.D2T, "L")
        register(I.GETC, "T", "I")
        register(I.SUBSTR, "T", "I", "I")
        register(I.STRLEN, "T")
        register(I.STR2ARRAY, "T")
        register(I.ARRAY2STR, "[B")
        register(I.TCMP, "T", "T")
        kit.confirm()
    }

    /** [op] を 1 命令 + `ret` の関数として登録する。 */
    private fun register(op: Int, vararg params: String) {
        val signature = "${McvmInstructionSet.nameOf(op)}(${params.joinToString(";")})"
        functions[op] = signature to kit.function(signature) { append(op, I.RET) }
    }

    private fun signatureOf(op: Int): String =
        functions[op]?.first ?: error("not registered: ${McvmInstructionSet.nameOf(op)}")

    private fun run(op: Int, args: BytecodeTestKit.Args.() -> Unit) = kit.run(signatureOf(op), args)

    /** [op] を実行し、String スタックに積まれた 1 つの文字列を返す（他のスタックは空であること）。 */
    private fun runString(op: Int, args: BytecodeTestKit.Args.() -> Unit): String? {
        run(op, args)
        kit.assertDepths(string = 1)
        return kit.popStrings().single()
    }

    /** [op] を実行し、Int スタックに積まれた 1 つの値を返す（他のスタックは空であること）。 */
    private fun runInt(op: Int, args: BytecodeTestKit.Args.() -> Unit): Int {
        run(op, args)
        kit.assertDepths(int = 1)
        return kit.popInts().single()
    }

    /** `str2array` で [text] をパック形式のバイト配列にする。 */
    private fun toArray(text: String): IntArray {
        run(I.STR2ARRAY) { string(text) }
        assertEquals(1, kit.vm.stackDepth(StackType.INT_ARRAY))
        val array = kit.vm.popIntArray()
        kit.assertDepths()
        return assertNotNull(array)
    }

    /** バイト列 [bytes] のパック形式のバイト配列を作る。 */
    private fun packed(vararg bytes: Int): IntArray {
        val array = PackedByteArray.create(bytes.size)
        bytes.forEachIndexed { i, b -> array[i] = b.toByte() }
        return array.raw
    }

    /** [op] が [kind] の組み込み例外で終わり、発生位置が命令の位置で、スタックが空に戻ることを確認する。 */
    private fun assertFails(op: Int, kind: BuiltinExceptionKind, vararg parts: String, args: BytecodeTestKit.Args.() -> Unit) {
        val e = kit.runFailing(signatureOf(op), args)
        kit.assertBuiltin(e, kind, *parts)
        assertSame(functions[op]?.second, e.originFunction, McvmInstructionSet.nameOf(op))
        assertEquals(0, e.originPc, McvmInstructionSet.nameOf(op))
        kit.assertDepths()
    }

    // ---- 連結（要件 12.1） ----

    @Test
    fun `tadd appends a to b`() {
        assertEquals("foobar", runString(I.TADD) { string("foo", "bar") })
        assertEquals("x", runString(I.TADD) { string("", "x") })
        assertEquals("日本語😀", runString(I.TADD) { string("日本", "語😀") })
    }

    // ---- 文字列化（要件 12.2–12.4） ----

    @Test
    fun `c2t uses the low 16 bits as a UTF-16 code unit`() {
        assertEquals("A", runString(I.C2T) { int(0x41) })
        assertEquals("A", runString(I.C2T) { int(0x12340041) })
        assertEquals(Char(0xFFFF).toString(), runString(I.C2T) { int(-1) })
        assertEquals("あ", runString(I.C2T) { int(0x3042) })
        assertEquals("\u0000", runString(I.C2T) { int(0x10000) })
        assertEquals("\uD83D", runString(I.C2T) { int(0xD83D) })
    }

    @Test
    fun `i2t and l2t produce decimal notation`() {
        assertEquals("0", runString(I.I2T) { int(0) })
        assertEquals("-42", runString(I.I2T) { int(-42) })
        assertEquals("2147483647", runString(I.I2T) { int(Int.MAX_VALUE) })
        assertEquals("-2147483648", runString(I.I2T) { int(Int.MIN_VALUE) })
        assertEquals("9223372036854775807", runString(I.L2T) { long(Long.MAX_VALUE) })
        assertEquals("-9223372036854775808", runString(I.L2T) { long(Long.MIN_VALUE) })
        assertEquals("123", runString(I.L2T) { long(123L) })
    }

    @Test
    fun `f2t and d2t use the standard Kotlin notation`() {
        val floats = listOf(
            1.0f to "1.0", Float.NaN to "NaN", Float.POSITIVE_INFINITY to "Infinity",
            Float.NEGATIVE_INFINITY to "-Infinity", -0.0f to "-0.0", 1.0e10f to "1.0E10", 0.1f to "0.1",
        )
        for ((value, text) in floats) {
            assertEquals(text, runString(I.F2T) { int(value.toRawBits()) })
        }
        val doubles = listOf(
            1.0 to "1.0", Double.NaN to "NaN", Double.POSITIVE_INFINITY to "Infinity",
            Double.NEGATIVE_INFINITY to "-Infinity", -0.0 to "-0.0", 1.0e10 to "1.0E10", 0.1 to "0.1",
        )
        for ((value, text) in doubles) {
            assertEquals(text, runString(I.D2T) { long(value.toRawBits()) })
        }
    }

    // ---- 取り出し・部分文字列・長さ（要件 12.5–12.7） ----

    @Test
    fun `getc returns the UTF-16 code unit at the index`() {
        assertEquals('b'.code, runInt(I.GETC) { int(1); string("abc") })
        assertEquals('あ'.code, runInt(I.GETC) { int(0); string("あい") })
        // 絵文字はサロゲートペアの 2 コード単位
        assertEquals(0xD83D, runInt(I.GETC) { int(0); string("😀") })
        assertEquals(0xDE00, runInt(I.GETC) { int(1); string("😀") })
    }

    @Test
    fun `substr pops string then end then start`() {
        // 開始 1 → 終了 3 の順に積む（取り出しは終了 → 開始）
        assertEquals("bc", runString(I.SUBSTR) { int(1, 3); string("abcd") })
        assertEquals("", runString(I.SUBSTR) { int(2, 2); string("abcd") })
        assertEquals("abcd", runString(I.SUBSTR) { int(0, 4); string("abcd") })
        assertEquals("", runString(I.SUBSTR) { int(4, 4); string("abcd") })
        assertEquals("本語", runString(I.SUBSTR) { int(1, 3); string("日本語") })
    }

    @Test
    fun `strlen counts UTF-16 code units`() {
        assertEquals(0, runInt(I.STRLEN) { string("") })
        assertEquals(3, runInt(I.STRLEN) { string("abc") })
        assertEquals(3, runInt(I.STRLEN) { string("日本語") })
        assertEquals(2, runInt(I.STRLEN) { string("😀") })
    }

    // ---- UTF-8 変換（要件 12.8, 12.9） ----

    @Test
    fun `str2array encodes UTF-8 into a packed byte array`() {
        val ascii = PackedByteArray(toArray("Hi"))
        assertEquals(2, ascii.size)
        assertEquals(listOf('H'.code, 'i'.code), List(ascii.size) { ascii[it].toInt() })

        val text = "あ😀"
        val expected = text.encodeToByteArray()
        val array = PackedByteArray(toArray(text))
        assertEquals(7, array.size)
        assertEquals(expected.toList(), List(array.size) { array[it] })

        assertEquals(0, PackedByteArray(toArray("")).size)
    }

    @Test
    fun `Japanese and emoji round trip through UTF-8`() {
        for (text in listOf("", "abc", "日本語のテキスト", "😀👍🏽 絵文字", "混在 mixed 🎉 テスト")) {
            val array = toArray(text)
            assertEquals(text, runString(I.ARRAY2STR) { intArray(array) })
        }
    }

    @Test
    fun `array2str replaces invalid UTF-8 with the replacement character`() {
        // 単独の継続バイト
        assertEquals("a${REPLACEMENT}b", runString(I.ARRAY2STR) { intArray(packed(0x61, 0x80, 0x62)) })
        // 不正な先頭バイト
        assertEquals("$REPLACEMENT", runString(I.ARRAY2STR) { intArray(packed(0xFF)) })
        // 途中で切れた 3 バイト列
        val cut = runString(I.ARRAY2STR) { intArray(packed(0xE3, 0x81)) }
        assertNotNull(cut)
        assertTrue(cut.isNotEmpty() && cut.all { it == REPLACEMENT }, "unexpected: $cut")
        // 正しい部分は保つ
        assertEquals("あ$REPLACEMENT", runString(I.ARRAY2STR) { intArray(packed(0xE3, 0x81, 0x82, 0xC0)) })
    }

    // ---- 比較（要件 12.10） ----

    @Test
    fun `tcmp compares b with a and normalizes to -1 0 1`() {
        // b を先に積み、a を後に積む
        assertEquals(-1, runInt(I.TCMP) { string("a", "b") })
        assertEquals(1, runInt(I.TCMP) { string("b", "a") })
        assertEquals(0, runInt(I.TCMP) { string("same", "same") })
        // compareTo が 1 以外の大きさを返す場合も正規化する
        assertEquals(-1, runInt(I.TCMP) { string("a", "z") })
        assertEquals(1, runInt(I.TCMP) { string("abcdef", "a") })
        assertEquals(-1, runInt(I.TCMP) { string("", "abc") })
        // UTF-16 コード単位の辞書順（U+FF61 > U+D83D）
        assertEquals(1, runInt(I.TCMP) { string(Char(0xFF61).toString(), "😀") })
    }

    // ---- null（要件 12.11） ----

    @Test
    fun `null strings and arrays are null pointer`() {
        val npe = BuiltinExceptionKind.NULL_POINTER
        assertFails(I.TADD, npe) { string(null, "a") }
        assertFails(I.TADD, npe) { string("a", null) }
        assertFails(I.GETC, npe) { int(0); string(null) }
        assertFails(I.SUBSTR, npe) { int(0, 0); string(null) }
        assertFails(I.STRLEN, npe) { string(null) }
        assertFails(I.STR2ARRAY, npe) { string(null) }
        assertFails(I.ARRAY2STR, npe) { intArray(null) }
        assertFails(I.TCMP, npe) { string(null, "a") }
        assertFails(I.TCMP, npe) { string("a", null) }
    }

    // ---- 範囲外（要件 12.12） ----

    @Test
    fun `getc out of range is index out of bounds`() {
        val oob = BuiltinExceptionKind.INDEX_OUT_OF_BOUNDS
        assertFails(I.GETC, oob, "3") { int(3); string("abc") }
        assertFails(I.GETC, oob, "-1") { int(-1); string("abc") }
        assertFails(I.GETC, oob) { int(0); string("") }
    }

    @Test
    fun `substr with invalid range is index out of bounds`() {
        val oob = BuiltinExceptionKind.INDEX_OUT_OF_BOUNDS
        assertFails(I.SUBSTR, oob) { int(-1, 2); string("abcd") } // 開始が負
        assertFails(I.SUBSTR, oob) { int(0, 5); string("abcd") } // 終了が長さを超える
        assertFails(I.SUBSTR, oob) { int(3, 2); string("abcd") } // 開始 > 終了
        assertFails(I.SUBSTR, oob) { int(-3, -1); string("abcd") }
    }

    private companion object {
        /** UTF-8 の不正なバイト列を置き換える置換文字（U+FFFD）。 */
        val REPLACEMENT = Char(0xFFFD)
    }
}
