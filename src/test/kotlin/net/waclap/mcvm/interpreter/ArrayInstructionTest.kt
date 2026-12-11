// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.AllocationMeter
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.PackedBooleanArray
import net.waclap.mcvm.memory.PackedByteArray
import net.waclap.mcvm.memory.PackedCharArray
import net.waclap.mcvm.memory.PackedShortArray
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/** 配列命令（要件 8.1–8.10）のテスト。 */
class ArrayInstructionTest {

    /** 要素型ごとの命令と、シグネチャ上の配列型・値型。 */
    internal enum class Kind(
        val anew: Int, val aget: Int, val aset: Int, val asize: Int,
        val arrayType: String, val valueType: String,
    ) {
        Z(I.ANEW_Z, I.AGET_Z, I.ASET_Z, I.ASIZE_Z, "[Z", "I"),
        C(I.ANEW_C, I.AGET_C, I.ASET_C, I.ASIZE_C, "[C", "I"),
        B(I.ANEW_B, I.AGET_B, I.ASET_B, I.ASIZE_B, "[B", "I"),
        S(I.ANEW_S, I.AGET_S, I.ASET_S, I.ASIZE_S, "[S", "I"),
        INT(I.ANEW_I, I.AGET_I, I.ASET_I, I.ASIZE_I, "[I", "I"),
        LONG(I.ANEW_L, I.AGET_L, I.ASET_L, I.ASIZE_L, "[L", "L"),
        STRING(I.ANEW_T, I.AGET_T, I.ASET_T, I.ASIZE_T, "[T", "T"),
        OBJECT(I.ANEW_O, I.AGET_O, I.ASET_O, I.ASIZE_O, "[^test.Test", "^test.Test"),
        ;

        val isPacked: Boolean get() = this == Z || this == C || this == B || this == S
    }

    /** 32 命令を 1 命令 + `ret` の関数として登録したキット。 */
    private class ArrayKit {
        val kit = BytecodeTestKit()
        val vm: Mcvm get() = kit.vm
        private val functions = HashMap<Int, Pair<String, FrameImage>>()

        init {
            for (kind in Kind.entries) {
                register(kind.anew, "I")
                register(kind.aget, "I", kind.arrayType)
                register(kind.aset, "I", kind.arrayType, kind.valueType)
                register(kind.asize, kind.arrayType)
            }
            kit.confirm()
        }

        private fun register(op: Int, vararg params: String) {
            val signature = "${McvmInstructionSet.nameOf(op)}(${params.joinToString(";")})"
            functions[op] = signature to kit.function(signature) { append(op, I.RET) }
        }

        private fun signatureOf(op: Int): String =
            functions[op]?.first ?: error("not registered: ${McvmInstructionSet.nameOf(op)}")

        fun run(op: Int, args: BytecodeTestKit.Args.() -> Unit) = kit.run(signatureOf(op), args)

        /** [op] が [kind] の組み込み例外で終わり、発生位置が命令の位置で、スタックが空に戻ることを確認する。 */
        fun assertFails(op: Int, kind: BuiltinExceptionKind, vararg parts: String, args: BytecodeTestKit.Args.() -> Unit) {
            val e = kit.runFailing(signatureOf(op), args)
            kit.assertBuiltin(e, kind, *parts)
            assertSame(functions[op]?.second, e.originFunction, McvmInstructionSet.nameOf(op))
            assertEquals(0, e.originPc, McvmInstructionSet.nameOf(op))
            kit.assertDepths()
        }

        /** [kind] の型の配列スタックから 1 つ取り出す（積まれているのが 1 つだけであることも確認する）。 */
        fun popArray(kind: Kind): Any? {
            val type = when (kind) {
                Kind.LONG -> StackType.LONG_ARRAY
                Kind.STRING -> StackType.STRING_ARRAY
                Kind.OBJECT -> StackType.OBJECT_ARRAY
                else -> StackType.INT_ARRAY
            }
            assertEquals(1, vm.stackDepth(type), "depth of $type")
            val result = when (kind) {
                Kind.LONG -> vm.popLongArray()
                Kind.STRING -> vm.popStringArray()
                Kind.OBJECT -> vm.popObjectArray()
                else -> vm.popIntArray()
            }
            kit.assertDepths()
            return result
        }
    }

    private val k = ArrayKit()

    /** [kind] の要素数 [size] の配列を Kotlin 側で作る（パック形式は vm-memory の公開 API で作る）。 */
    private fun newArray(kind: Kind, size: Int): Any = when (kind) {
        Kind.Z -> PackedBooleanArray.create(size).raw
        Kind.C -> PackedCharArray.create(size).raw
        Kind.B -> PackedByteArray.create(size).raw
        Kind.S -> PackedShortArray.create(size).raw
        Kind.INT -> IntArray(size)
        Kind.LONG -> LongArray(size)
        Kind.STRING -> arrayOfNulls<String>(size)
        Kind.OBJECT -> arrayOfNulls<McvmObject>(size)
    }

    /** 配列の内容の写し（比較用）。 */
    private fun snapshot(array: Any): List<Any?> = when (array) {
        is IntArray -> array.toList()
        is LongArray -> array.toList()
        is Array<*> -> array.toList()
        else -> error("unexpected array: $array")
    }

    // ---- 作成（要件 8.1–8.4） ----

    @Test
    fun `anew creates packed arrays with all elements zero`() {
        for (size in intArrayOf(0, 1, 5, 33)) {
            k.run(I.ANEW_Z) { int(size) }
            val z = PackedBooleanArray(k.popArray(Kind.Z) as IntArray)
            assertEquals(size, z.size)
            for (i in 0 until size) assertEquals(false, z[i])

            k.run(I.ANEW_C) { int(size) }
            val c = PackedCharArray(k.popArray(Kind.C) as IntArray)
            assertEquals(size, c.size)
            for (i in 0 until size) assertEquals(0, c[i].code)

            k.run(I.ANEW_B) { int(size) }
            val b = PackedByteArray(k.popArray(Kind.B) as IntArray)
            assertEquals(size, b.size)
            for (i in 0 until size) assertEquals(0, b[i].toInt())

            k.run(I.ANEW_S) { int(size) }
            val s = PackedShortArray(k.popArray(Kind.S) as IntArray)
            assertEquals(size, s.size)
            for (i in 0 until size) assertEquals(0, s[i].toInt())
        }
    }

    @Test
    fun `anew creates plain arrays with zero or null elements`() {
        k.run(I.ANEW_I) { int(4) }
        assertContentEquals(IntArray(4), k.popArray(Kind.INT) as IntArray)
        k.run(I.ANEW_L) { int(3) }
        assertContentEquals(LongArray(3), k.popArray(Kind.LONG) as LongArray)
        k.run(I.ANEW_T) { int(2) }
        assertEquals(listOf<String?>(null, null), (k.popArray(Kind.STRING) as Array<*>).toList())
        k.run(I.ANEW_O) { int(5) }
        assertEquals(List(5) { null }, (k.popArray(Kind.OBJECT) as Array<*>).toList())
        k.run(I.ANEW_I) { int(0) }
        assertEquals(0, (k.popArray(Kind.INT) as IntArray).size)
    }

    @Test
    fun `anew with negative size is negative array size`() {
        for (kind in Kind.entries) {
            k.assertFails(kind.anew, BuiltinExceptionKind.NEGATIVE_ARRAY_SIZE, "-1") { int(-1) }
            k.assertFails(kind.anew, BuiltinExceptionKind.NEGATIVE_ARRAY_SIZE) { int(Int.MIN_VALUE) }
        }
    }

    // ---- 読み書き・サイズ（要件 8.5–8.7） ----

    @Test
    fun `aset pops index then array then value and aget pops index then array`() {
        val instance = k.kit.testClass.newInstance()
        for (kind in Kind.entries) {
            val array = newArray(kind, 3)
            k.run(kind.aset) {
                when (kind) {
                    Kind.LONG -> long(-9L)
                    Kind.STRING -> string("x")
                    Kind.OBJECT -> obj(instance)
                    else -> int(1)
                }
                pushArray(kind, array)
                int(2)
            }
            k.kit.assertDepths()

            k.run(kind.aget) { pushArray(kind, array); int(2) }
            when (kind) {
                Kind.LONG -> assertEquals(listOf(-9L), k.kit.popLongs())
                Kind.STRING -> assertEquals(listOf<String?>("x"), k.kit.popStrings())
                Kind.OBJECT -> assertSame(instance, k.kit.popObjects().single())
                else -> assertEquals(listOf(1), k.kit.popInts(), kind.name)
            }
            k.kit.assertDepths()

            // 他の要素は変わらない
            k.run(kind.aget) { pushArray(kind, array); int(0) }
            when (kind) {
                Kind.LONG -> assertEquals(listOf(0L), k.kit.popLongs())
                Kind.STRING -> assertEquals(listOf<String?>(null), k.kit.popStrings())
                Kind.OBJECT -> assertEquals(listOf<McvmObject?>(null), k.kit.popObjects())
                else -> assertEquals(listOf(0), k.kit.popInts(), kind.name)
            }
            k.kit.assertDepths()

            k.run(kind.asize) { pushArray(kind, array) }
            assertEquals(listOf(3), k.kit.popInts(), kind.name)
            k.kit.assertDepths()
        }
    }

    @Test
    fun `aset on plain arrays writes the exact value`() {
        val ints = IntArray(2)
        k.run(I.ASET_I) { int(Int.MIN_VALUE); intArray(ints); int(1) }
        assertContentEquals(intArrayOf(0, Int.MIN_VALUE), ints)
        val longs = LongArray(2)
        k.run(I.ASET_L) { long(Long.MAX_VALUE); longArray(longs); int(0) }
        assertContentEquals(longArrayOf(Long.MAX_VALUE, 0L), longs)
        val strings = arrayOf<String?>("a", "b")
        k.run(I.ASET_T) { string(null); stringArray(strings); int(0) }
        assertEquals(listOf(null, "b"), strings.toList())
        k.kit.assertDepths()
    }

    @Test
    fun `asize of packed arrays is the logical size`() {
        for (kind in listOf(Kind.Z, Kind.C, Kind.B, Kind.S)) {
            for (size in intArrayOf(0, 1, 31, 32, 33)) {
                val array = newArray(kind, size)
                k.run(kind.asize) { pushArray(kind, array) }
                assertEquals(listOf(size), k.kit.popInts(), "$kind $size")
            }
        }
        k.run(I.ASIZE_T) { stringArray(arrayOfNulls(7)) }
        assertEquals(listOf(7), k.kit.popInts())
        k.kit.assertDepths()
    }

    /** [kind] のパック形式の要素 0 に [value] を書き、読み出した Int を返す。 */
    private fun writeRead(kind: Kind, value: Int): Int {
        val array = newArray(kind, 2)
        k.run(kind.aset) { int(value); pushArray(kind, array); int(0) }
        k.run(kind.aget) { pushArray(kind, array); int(0) }
        val result = k.kit.popInts().single()
        // 隣の要素は変わらない
        k.run(kind.aget) { pushArray(kind, array); int(1) }
        assertEquals(listOf(0), k.kit.popInts(), "neighbor of $kind")
        k.kit.assertDepths()
        return result
    }

    @Test
    fun `boolean stores the lowest bit`() {
        assertEquals(1, writeRead(Kind.Z, 1))
        assertEquals(0, writeRead(Kind.Z, 2))
        assertEquals(1, writeRead(Kind.Z, 3))
        assertEquals(1, writeRead(Kind.Z, -1))
        assertEquals(0, writeRead(Kind.Z, 0))
        val raw = PackedBooleanArray.create(1).raw
        k.run(I.ASET_Z) { int(2); intArray(raw); int(0) }
        assertEquals(false, PackedBooleanArray(raw)[0])
    }

    @Test
    fun `byte is sign extended and stores the low 8 bits`() {
        assertEquals(-1, writeRead(Kind.B, 0xFF))
        assertEquals(-128, writeRead(Kind.B, 0x80))
        assertEquals(127, writeRead(Kind.B, 0x7F))
        assertEquals(-1, writeRead(Kind.B, 0x1FF))
        assertEquals(0x34, writeRead(Kind.B, 0x1234))
        assertEquals(-1, writeRead(Kind.B, -1))
    }

    @Test
    fun `char is unsigned and stores the low 16 bits`() {
        assertEquals(65535, writeRead(Kind.C, 0xFFFF))
        assertEquals(65535, writeRead(Kind.C, -1))
        assertEquals(0x8000, writeRead(Kind.C, 0x8000))
        assertEquals(0x2345, writeRead(Kind.C, 0x12345))
    }

    @Test
    fun `short is sign extended and stores the low 16 bits`() {
        assertEquals(-1, writeRead(Kind.S, 0xFFFF))
        assertEquals(-32768, writeRead(Kind.S, 0x8000))
        assertEquals(32767, writeRead(Kind.S, 0x7FFF))
        assertEquals(0x2345, writeRead(Kind.S, 0x12345))
    }

    @Test
    fun `aget of byte written from kotlin as 0xFF reads -1`() {
        val packed = PackedByteArray.create(1)
        packed[0] = 0xFF.toByte()
        k.run(I.AGET_B) { intArray(packed.raw); int(0) }
        assertEquals(listOf(-1), k.kit.popInts())
        val chars = PackedCharArray.create(1)
        chars[0] = Char(0xFFFF)
        k.run(I.AGET_C) { intArray(chars.raw); int(0) }
        assertEquals(listOf(65535), k.kit.popInts())
        k.kit.assertDepths()
    }

    // ---- 範囲外・null・不正なパック形式（要件 8.8–8.10） ----

    /** [kind] の配列に入れる、0 ではない値を積む。 */
    private fun BytecodeTestKit.Args.value(kind: Kind) {
        when (kind) {
            Kind.LONG -> long(7L)
            Kind.STRING -> string("v")
            Kind.OBJECT -> obj(null)
            else -> int(1)
        }
    }

    @Test
    fun `out of range index is index out of bounds and leaves contents unchanged`() {
        for (kind in Kind.entries) {
            for (index in intArrayOf(-1, 3, Int.MIN_VALUE, Int.MAX_VALUE)) {
                val array = newArray(kind, 3)
                if (kind == Kind.OBJECT) {
                    @Suppress("UNCHECKED_CAST")
                    (array as Array<McvmObject?>)[1] = k.kit.testClass.newInstance()
                }
                val before = snapshot(array)
                k.assertFails(kind.aset, BuiltinExceptionKind.INDEX_OUT_OF_BOUNDS, "$index") {
                    value(kind); pushArray(kind, array); int(index)
                }
                assertEquals(before, snapshot(array), "$kind $index")
                k.assertFails(kind.aget, BuiltinExceptionKind.INDEX_OUT_OF_BOUNDS, "$index") {
                    pushArray(kind, array); int(index)
                }
                assertEquals(before, snapshot(array), "$kind $index")
            }
        }
    }

    @Test
    fun `null array is null pointer`() {
        for (kind in Kind.entries) {
            k.assertFails(kind.aget, BuiltinExceptionKind.NULL_POINTER) { pushArray(kind, null); int(0) }
            k.assertFails(kind.aset, BuiltinExceptionKind.NULL_POINTER) {
                value(kind); pushArray(kind, null); int(0)
            }
            k.assertFails(kind.asize, BuiltinExceptionKind.NULL_POINTER) { pushArray(kind, null) }
        }
    }

    @Test
    fun `malformed packed array is invalid code`() {
        val malformed = listOf(IntArray(0), intArrayOf(-1), intArrayOf(5), intArrayOf(40, 0))
        for (kind in Kind.entries.filter { it.isPacked }) {
            for (raw in malformed) {
                val before = raw.toList()
                k.assertFails(kind.aget, BuiltinExceptionKind.INVALID_CODE, "MALFORMED_ARRAY") { intArray(raw); int(0) }
                k.assertFails(kind.aset, BuiltinExceptionKind.INVALID_CODE, "MALFORMED_ARRAY") {
                    int(1); intArray(raw); int(0)
                }
                assertEquals(before, raw.toList())
                k.assertFails(kind.asize, BuiltinExceptionKind.INVALID_CODE, "MALFORMED_ARRAY") { intArray(raw) }
            }
        }
    }

    // ---- 確保なし（要件 2.8）: anew は配列を作るので対象外 ----

    @Test
    fun `aget aset and asize do not allocate`() {
        val kit = BytecodeTestKit(Mcvm.create(maxInstruction = Int.MAX_VALUE))
        for (kind in Kind.entries) {
            val (dup, drop, dropValue) = when (kind) {
                Kind.LONG -> Triple(I.DUP_LA, I.DROP_LA, I.DROP_L)
                Kind.STRING -> Triple(I.DUP_TA, I.DROP_TA, I.DROP_T)
                Kind.OBJECT -> Triple(I.DUP_OA, I.DROP_OA, I.DROP_O)
                else -> Triple(I.DUP_IA, I.DROP_IA, I.DROP_I)
            }
            kit.function("loop_${kind.name}(I;${kind.arrayType})") {
                val loop = createAnchor()
                val end = createAnchor()
                placeAnchor(loop)
                append(I.DUP_I, I.SETF)
                append(I.JEL); appendIndex(end)
                // 要素 0 を読んで要素 1 に書き、もう一度要素 1 を読んで捨て、サイズを読んで捨てる
                append(dup, I.PUSH_1, 0, kind.aget, dup, I.PUSH_1, 1, kind.aset)
                append(dup, I.PUSH_1, 1, kind.aget, dropValue)
                append(dup, kind.asize, I.DROP_I)
                append(I.PUSH_1, 1, I.ISUB)
                append(I.JMP); appendIndex(loop)
                placeAnchor(end)
                append(I.DROP_I, drop, I.RET)
            }
        }
        kit.confirm()
        val vm = kit.vm
        val obj = kit.testClass.newInstance()
        for (kind in Kind.entries) {
            val array = newArray(kind, 2)
            if (kind == Kind.OBJECT) {
                @Suppress("UNCHECKED_CAST")
                (array as Array<McvmObject?>)[0] = obj
            }
            if (kind == Kind.STRING) {
                @Suppress("UNCHECKED_CAST")
                (array as Array<String?>)[0] = "s"
            }
            val bytes = AllocationMeter.allocatedBytes(iterations = 1, warmup = 20) {
                vm.pushInt(100_000)
                when (kind) {
                    Kind.LONG -> vm.pushLongArray(array as LongArray)
                    Kind.STRING -> @Suppress("UNCHECKED_CAST") vm.pushStringArray(array as Array<String?>)
                    Kind.OBJECT -> @Suppress("UNCHECKED_CAST") vm.pushObjectArray(array as Array<McvmObject?>)
                    else -> vm.pushIntArray(array as IntArray)
                }
                kit.testClass("loop_${kind.name}(I;${kind.arrayType})")
            }
            kit.assertDepths()
            assertTrue(bytes <= 4096, "$kind allocated $bytes bytes")
        }
    }
}

/** 配列を [kind] の型のスタックに積む。 */
private fun BytecodeTestKit.Args.pushArray(kind: ArrayInstructionTest.Kind, array: Any?) {
    when (kind) {
        ArrayInstructionTest.Kind.LONG -> longArray(array as LongArray?)
        ArrayInstructionTest.Kind.STRING -> @Suppress("UNCHECKED_CAST") stringArray(array as Array<String?>?)
        ArrayInstructionTest.Kind.OBJECT -> @Suppress("UNCHECKED_CAST") objectArray(array as Array<McvmObject?>?)
        else -> intArray(array as IntArray?)
    }
}
