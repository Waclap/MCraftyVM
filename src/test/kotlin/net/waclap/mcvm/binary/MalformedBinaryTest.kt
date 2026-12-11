// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import net.waclap.mcvm.binary.RecordCodecTest.Companion.sampleFunction
import net.waclap.mcvm.model.DefinitionError
import net.waclap.mcvm.model.McvmDefinitionException
import net.waclap.mcvm.model.NativeProcess

/**
 * 不正なバイト列を公開の読み込み入口 [McvmBinaryReader] から拒否できることの検証
 * （要件 5.2, 5.3, 6.1–6.9, 9.7, 9.8）。
 *
 * 書き出した正しいバイト列を 1 か所ずつ壊したもの、および書き出しでは作れない定義（重複名・未知の親・
 * クラスモデルが拒否する定義など）を手組みのレコードから符号化したものを読み込み、誤りの種類と位置を確かめる。
 * 登録拒否（[BinaryFormatError.DEFINITION_REJECTED]）以外のすべてのケースで、読み込み前後の VM の登録済みクラスが同じで、
 * VM が未確定のままであることも確かめる。
 */
class MalformedBinaryTest {
    private val process = NativeProcess { }

    /** ネイティブ関数 f() とネイティブの初期化子の処理を返す対応付け。 */
    private val natives = NativeBinder.fromMap(
        mapOf(("A" to "f()") to process, ("A" to NativeBinder.CLASS_INITIALIZER) to process),
    )

    /**
     * クラス A（親なし）とネイティブ関数 f() を書き出した 52 バイト。
     *
     * 0 識別子 / 4 版 / 6 クラス数 / 10 クラス区画（11 長さ 0x25）/ 15 名前 / 20 親 / 24 メンバー数 / 28 フィールド数 /
     * 32 関数数 / 36 関数区画（37 長さ 7、41 シグネチャ）/ 48 初期化子数
     */
    private val nativeFunction: ByteArray = written {
        createClass("A").createNativeFun("f()").setProcess(process)
    }

    /**
     * クラス A とネイティブの初期化子を書き出した 45 バイト。
     *
     * 10 クラス区画（11 長さ 0x1E）/ 32 関数数 0 / 36 初期化子数 1 / 40 初期化子区画（41 長さ 0）
     */
    private val nativeInitializer: ByteArray = written {
        createClass("A").createNativeClassInitializer().setProcess(process)
    }

    /**
     * クラス A と通常関数 g() を書き出したバイト列（[sampleFunction] と同じ内容）。
     *
     * 36 関数区画 / 48 サイズ / 80 コード長 / 85 シグネチャプール数 / 96 クラスプール数 / 105 文字列プール数 /
     * 114 Long プール数 / 126 アンカー数 / 134 コマンド配列数 / 147 例外テーブル項目数
     */
    private val normalFunction: ByteArray = written {
        createClass("A").createNormalFun("g()", 1, 2, 3, 4, 5, 6, 7, 8).apply {
            append(0x07)
            addSignaturePool("g()")
            addClassPool("^A")
            addStringPool("s")
            addLongPool(0x0102030405060708L)
            addCommandArray("x")
            addAnchor(0)
            addExceptionHandler(0, 0, 0)
        }
    }

    /** 確定したテスト用 VM で [build] したクラスを書き出したバイト列。 */
    private fun written(build: BinaryTestModel.() -> Unit): ByteArray {
        val vm = BinaryTestModel()
        vm.build()
        vm.confirm()
        return McvmBinaryWriter.write(vm)
    }

    /** 読み込み先の VM。「変わらない」ことに意味を持たせるため、クラスを 1 つ登録しておく。 */
    private fun targetVm(): BinaryTestModel = BinaryTestModel().apply { createClass("Existing") }

    @Test
    fun `written fixtures have the documented layout`() {
        assertContentEquals(
            RecordEncoder.encode(listOf(ClassRecord("A", null, 0, 0, listOf(NativeFunctionRecord("f()"))))),
            nativeFunction,
        )
        assertContentEquals(
            RecordEncoder.encode(
                listOf(ClassRecord("A", null, 0, 0, emptyList(), NativeFunctionRecord(NativeBinder.CLASS_INITIALIZER))),
            ),
            nativeInitializer,
        )
        assertContentEquals(RecordEncoder.encode(listOf(ClassRecord("A", null, 0, 0, listOf(sampleFunction("g()"))))), normalFunction)
        assertEquals(52, nativeFunction.size)
        assertEquals(45, nativeInitializer.size)
        // 壊す前のバイト列は公開入口から読み込める
        for (bytes in listOf(nativeFunction, nativeInitializer, normalFunction)) {
            val vm = targetVm()
            assertEquals(listOf("A"), McvmBinaryReader.read(vm, bytes, natives).map { it.name })
            assertEquals(listOf("Existing", "A"), vm.classes.map { it.name })
        }
    }

    // ---- 識別子・版（6.1, 6.2） ----

    @Test
    fun `wrong magic is rejected at offset 0`() {
        assertRejected(BinaryFormatError.BAD_MAGIC, 0, nativeFunction.with(0, 0x58))
        assertRejected(BinaryFormatError.BAD_MAGIC, 0, nativeFunction.with(3, 0x00))
    }

    @Test
    fun `version 2 is unsupported and the detail has the version`() {
        val error = assertRejected(BinaryFormatError.UNSUPPORTED_VERSION, 4, nativeFunction.with(5, 2))
        assertTrue("2" in error.detail, error.detail)
        assertRejected(BinaryFormatError.UNSUPPORTED_VERSION, 4, nativeFunction.with(5, 0))
    }

    // ---- 切り詰め・過大な個数（6.3） ----

    @Test
    fun `cutting the written bytes at any position is truncated at the value being read`() {
        for (length in 0 until nativeFunction.size) {
            val expected = when {
                length < 4 -> 0 // magic
                length < 6 -> 4 // version
                length < 15 -> 6 // class count 1 needs at least one 5-byte section header
                else -> 11 // class section length larger than the rest
            }
            assertRejected(BinaryFormatError.TRUNCATED, expected, nativeFunction.copyOf(length), "length $length")
        }
    }

    @Test
    fun `counts and lengths larger than the rest are truncated at the field`() {
        assertRejected(BinaryFormatError.TRUNCATED, 6, nativeFunction.withInt(6, 9))
        assertRejected(BinaryFormatError.TRUNCATED, 11, nativeFunction.withInt(11, 0x26))
        assertRejected(BinaryFormatError.TRUNCATED, 15, nativeFunction.withInt(15, Int.MAX_VALUE))
        assertRejected(BinaryFormatError.TRUNCATED, 32, nativeFunction.withInt(32, Int.MAX_VALUE))
        assertRejected(BinaryFormatError.TRUNCATED, 37, nativeFunction.withInt(37, Int.MAX_VALUE))
        assertRejected(BinaryFormatError.TRUNCATED, 80, normalFunction.withInt(80, Int.MAX_VALUE))
        assertRejected(BinaryFormatError.TRUNCATED, 85, normalFunction.withInt(85, Int.MAX_VALUE))
        assertRejected(BinaryFormatError.TRUNCATED, 114, normalFunction.withInt(114, 0x1000_0000))
        assertRejected(BinaryFormatError.TRUNCATED, 126, normalFunction.withInt(126, 0x1000_0000))
        assertRejected(BinaryFormatError.TRUNCATED, 134, normalFunction.withInt(134, 0x1000_0000))
        assertRejected(BinaryFormatError.TRUNCATED, 147, normalFunction.withInt(147, Int.MAX_VALUE))
    }

    // ---- 区画長の不一致（6.4） ----

    @Test
    fun `section lengths changed by one are a length mismatch at the section start`() {
        assertRejected(BinaryFormatError.LENGTH_MISMATCH, 10, nativeFunction.withInt(11, 0x26) + 0)
        assertRejected(BinaryFormatError.LENGTH_MISMATCH, 10, nativeFunction.withInt(11, 0x24))
        assertRejected(BinaryFormatError.LENGTH_MISMATCH, 36, nativeFunction.withInt(37, 6))
        assertRejected(BinaryFormatError.LENGTH_MISMATCH, 36, nativeFunction.withInt(37, 8))
        // 関数区画がクラス区画の終わりを越える
        assertRejected(BinaryFormatError.LENGTH_MISMATCH, 10, nativeFunction.withInt(37, 0x0C) + ByteArray(5))
    }

    @Test
    fun `native initializer with content is a length mismatch at the initializer section`() {
        assertRejected(BinaryFormatError.LENGTH_MISMATCH, 40, nativeInitializer.withInt(11, 0x1F).withInt(41, 1) + 0)
    }

    // ---- 未知の区画・負の個数・不正な UTF-8・末尾の余分なバイト（6.5） ----

    @Test
    fun `unknown section kinds are rejected at the section start`() {
        assertRejected(BinaryFormatError.UNKNOWN_SECTION, 10, nativeFunction.with(10, 0x02))
        // 関数の位置の初期化子の種類、初期化子の位置の関数の種類
        assertRejected(BinaryFormatError.UNKNOWN_SECTION, 36, nativeFunction.with(36, 0x12))
        assertRejected(BinaryFormatError.UNKNOWN_SECTION, 40, nativeInitializer.with(40, 0x10))
    }

    @Test
    fun `negative counts and lengths are rejected at the field`() {
        assertRejected(BinaryFormatError.NEGATIVE_LENGTH, 6, nativeFunction.withInt(6, -1))
        assertRejected(BinaryFormatError.NEGATIVE_LENGTH, 11, nativeFunction.withInt(11, -1))
        assertRejected(BinaryFormatError.NEGATIVE_LENGTH, 15, nativeFunction.withInt(15, -1))
        assertRejected(BinaryFormatError.NEGATIVE_LENGTH, 85, normalFunction.withInt(85, -1))
        assertRejected(BinaryFormatError.NEGATIVE_LENGTH, 36, nativeInitializer.withInt(36, -1))
    }

    @Test
    fun `invalid utf-8 is rejected at the length field of the string`() {
        assertRejected(BinaryFormatError.INVALID_STRING, 15, nativeFunction.with(19, 0xFF))
        assertRejected(BinaryFormatError.INVALID_STRING, 41, nativeFunction.with(45, 0xC0))
    }

    @Test
    fun `bytes after the last class are trailing data`() {
        assertRejected(BinaryFormatError.TRAILING_DATA, 52, nativeFunction + 0)
    }

    // ---- 初期化子の重複（9.8） ----

    @Test
    fun `two initializers are a duplicate initializer at the count field`() {
        assertRejected(BinaryFormatError.DUPLICATE_INITIALIZER, 36, nativeInitializer.withInt(36, 2))
    }

    // ---- 名前の重複・未知の親（6.6） ----

    @Test
    fun `a class name repeated in the bytes is a duplicate class at the second class section`() {
        // 各クラスは 30 バイト: 10 と 40 にクラス区画
        val bytes = RecordEncoder.encode(listOf(empty("A"), empty("A")))
        assertRejected(BinaryFormatError.DUPLICATE_CLASS, 40, bytes)
    }

    @Test
    fun `a class name already registered in the VM is a duplicate class`() {
        val bytes = written { createClass("Existing") }
        assertRejected(BinaryFormatError.DUPLICATE_CLASS, 10, bytes)
    }

    @Test
    fun `an unknown parent is rejected at the class section`() {
        assertRejected(BinaryFormatError.UNKNOWN_PARENT, 10, RecordEncoder.encode(listOf(empty("B", parent = "Missing"))))
        // 親が後に定義されていても未知の親になる（B のクラス区画は 40）
        val laterParent = RecordEncoder.encode(listOf(empty("A"), empty("B", parent = "C"), empty("C")))
        assertRejected(BinaryFormatError.UNKNOWN_PARENT, 40, laterParent)
    }

    // ---- 処理の無いネイティブ（5.2, 5.3, 9.7） ----

    @Test
    fun `a native function without a process is rejected at its function section`() {
        val error = assertRejected(BinaryFormatError.UNBOUND_NATIVE, 36, nativeFunction)
        assertTrue("A" in error.detail && "f()" in error.detail, error.detail)
        // 別のシグネチャの処理しかない対応付け
        val other = NativeBinder.fromMap(mapOf(("A" to "f(I)") to process))
        assertRejected(BinaryFormatError.UNBOUND_NATIVE, 36, nativeFunction, binder = other)
    }

    @Test
    fun `a native class initializer without a process is rejected at its initializer section`() {
        val error = assertRejected(BinaryFormatError.UNBOUND_NATIVE, 40, nativeInitializer)
        assertTrue(NativeBinder.CLASS_INITIALIZER in error.detail, error.detail)
        val functionOnly = NativeBinder.fromMap(mapOf(("A" to "f()") to process))
        assertRejected(BinaryFormatError.UNBOUND_NATIVE, 40, nativeInitializer, binder = functionOnly)
    }

    // ---- クラスモデルによる登録の拒否（6.7） ----

    @Test
    fun `an invalid signature is rejected with the definition error as the cause`() {
        // A は 10、B は 40 から。B の関数区画は 40 + 5 + 5 + 4 + 4 + 4 + 4 = 66
        val bytes = RecordEncoder.encode(listOf(empty("A"), ClassRecord("B", null, 0, 0, listOf(emptyNormal("bad(")))))
        val vm = targetVm()

        assertRejectedDefinition(DefinitionError.INVALID_SIGNATURE, 66, vm, bytes)
        assertEquals(listOf("Existing", "A", "B"), vm.classes.map { it.name })
    }

    @Test
    fun `a signature repeated in one class is rejected with the definition error as the cause`() {
        // 関数区画は 36 と 48（それぞれ 12 バイト）
        val bytes = RecordEncoder.encode(
            listOf(ClassRecord("A", null, 0, 0, listOf(NativeFunctionRecord("f()"), NativeFunctionRecord("f()")))),
        )
        val vm = targetVm()

        assertRejectedDefinition(DefinitionError.DUPLICATE_FUNCTION, 48, vm, bytes, natives)
        assertEquals(listOf("Existing", "A"), vm.classes.map { it.name })
    }

    @Test
    fun `a normal class initializer with a negative size is rejected with the definition error as the cause`() {
        val initializer = emptyNormal(NativeBinder.CLASS_INITIALIZER, sizes = intArrayOf(0, -1, 0, 0, 0, 0, 0, 0))
        val bytes = RecordEncoder.encode(listOf(ClassRecord("A", null, 0, 0, emptyList(), initializer)))
        val vm = targetVm()

        assertRejectedDefinition(DefinitionError.NEGATIVE_SIZE, 40, vm, bytes)
        assertEquals(listOf("Existing", "A"), vm.classes.map { it.name })
        assertEquals(null, vm.findClass("A")?.initializer)
    }

    @Test
    fun `a class with a negative member size is rejected at the class section`() {
        val bytes = RecordEncoder.encode(listOf(ClassRecord("A", null, -1, 0, emptyList())))
        val vm = targetVm()

        assertRejectedDefinition(DefinitionError.NEGATIVE_SIZE, 10, vm, bytes)
        assertEquals(listOf("Existing"), vm.classes.map { it.name })
    }

    // ---- ストリーム版 ----

    @Test
    fun `the stream version rejects malformed bytes like the byte array version`() {
        val vm = targetVm()
        val before = vm.classes.toList()

        val error = assertFailsWith<McvmBinaryFormatException> {
            McvmBinaryReader.read(vm, ByteArrayInputStream(nativeFunction.withInt(37, 8)), natives)
        }

        assertEquals(BinaryFormatError.LENGTH_MISMATCH, error.error)
        assertEquals(36, error.offset)
        assertEquals(before, vm.classes)
        assertFalse(vm.isConfirmed)
    }

    /**
     * [bytes] を公開入口から読み込むと [expected] の誤りが位置 [offset] で通知され、
     * 読み込み前後で VM の登録済みクラスが同じで VM が未確定のままであることを確かめる。
     */
    private fun assertRejected(
        expected: BinaryFormatError,
        offset: Int,
        bytes: ByteArray,
        message: String = "",
        binder: NativeBinder = NativeBinder.NONE,
    ): McvmBinaryFormatException {
        val vm = targetVm()
        val before = vm.classes.toList()

        val error = assertFailsWith<McvmBinaryFormatException>(message) { McvmBinaryReader.read(vm, bytes, binder) }

        assertEquals(expected, error.error, "$message: ${error.message}")
        assertEquals(offset, error.offset, "$message: ${error.message}")
        assertEquals(before, vm.classes, message)
        assertFalse(vm.isConfirmed, message)
        return error
    }

    /** 登録拒否で、原因に元の定義エラー [expected] が入り、VM が未確定のままであることを確かめる。 */
    private fun assertRejectedDefinition(
        expected: DefinitionError,
        offset: Int,
        vm: BinaryTestModel,
        bytes: ByteArray,
        binder: NativeBinder = NativeBinder.NONE,
    ) {
        val error = assertFailsWith<McvmBinaryFormatException> { McvmBinaryReader.read(vm, bytes, binder) }

        assertEquals(BinaryFormatError.DEFINITION_REJECTED, error.error, error.message)
        assertEquals(offset, error.offset, error.message)
        assertEquals(expected, assertIs<McvmDefinitionException>(error.cause).error)
        assertFalse(vm.isConfirmed)
    }

    private fun empty(name: String, parent: String? = null) = ClassRecord(name, parent, 0, 0, emptyList())

    private fun emptyNormal(signature: String, sizes: IntArray = IntArray(8)) = NormalFunctionRecord(
        signature, sizes, ByteArray(0), emptyList(), emptyList(), emptyList(), LongArray(0), IntArray(0), emptyList(), IntArray(0),
    )

    private fun ByteArray.with(index: Int, value: Int): ByteArray = copyOf().also { it[index] = value.toByte() }

    private fun ByteArray.withInt(index: Int, value: Int): ByteArray = copyOf().also {
        for (i in 0 until 4) it[index + i] = (value ushr (24 - 8 * i)).toByte()
    }
}
