// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 定数・プール・ホルダー・変数リスト・null の命令（要件 2.4, 2.7, 3.1–3.9）。
 */
class ConstantHolderInstructionTest {
    private val kit = BytecodeTestKit()
    private val vm = kit.vm

    // ---- 定数（要件 3.1） ----

    @Test
    fun `push_1 push_2 push_4 push constants to the int stack`() {
        kit.function {
            append(I.PUSH_1, 255)
            append(I.PUSH_1, 0)
            append(I.PUSH_2); appendConst2(0xFFFF)
            append(I.PUSH_2); appendConst2(0x1234)
            append(I.PUSH_4); appendConst4(-1)
            append(I.PUSH_4); appendConst4(Int.MIN_VALUE)
            append(I.PUSH_4); appendConst4(Int.MAX_VALUE)
            append(I.RET)
        }
        kit.run()
        kit.assertDepths(int = 7)
        assertEquals(listOf(255, 0, 0xFFFF, 0x1234, -1, Int.MIN_VALUE, Int.MAX_VALUE), kit.popInts())
    }

    @Test
    fun `push_1 on a full int stack is stack overflow`() {
        val kit = BytecodeTestKit(Mcvm.create(intStackSize = 1))
        kit.function("test(I)") { append(I.PUSH_1, 1, I.RET) }
        val e = kit.runFailing("test(I)") { int(9) }
        kit.assertBuiltin(e, BuiltinExceptionKind.STACK_OVERFLOW, "INT")
        assertEquals(0, e.originPc)
    }

    // ---- Long / 文字列プール（要件 3.2, 3.3, 2.4） ----

    @Test
    fun `long and long_ex push long pool values`() {
        kit.function {
            addLongPools(10L, Long.MIN_VALUE, Long.MAX_VALUE)
            append(I.LONG); appendIndex(1)
            append(I.LONG); appendIndex(0)
            append(I.LONG_EX); appendConst4(2)
            append(I.LONG_EX); appendConst4(0)
            append(I.RET)
        }
        kit.run()
        kit.assertDepths(long = 4)
        assertEquals(listOf(Long.MIN_VALUE, 10L, Long.MAX_VALUE, 10L), kit.popLongs())
    }

    @Test
    fun `long reads a two byte pool index`() {
        kit.function {
            for (i in 0..0x80) addLongPool(i * 3L)
            append(I.LONG); appendIndex(0x80)
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(0x80 * 3L), kit.popLongs())
    }

    @Test
    fun `string and str_ex push string pool values`() {
        kit.function {
            addStringPools("a", "あいう", "")
            append(I.STRING); appendIndex(1)
            append(I.STR_EX); appendConst4(0)
            append(I.STRING); appendIndex(2)
            append(I.STR_EX); appendConst4(1)
            append(I.RET)
        }
        kit.run()
        kit.assertDepths(string = 4)
        assertEquals(listOf<String?>("あいう", "a", "", "あいう"), kit.popStrings())
    }

    @Test
    fun `out of range pool indexes are invalid code`() {
        val cases = listOf(
            poolCase("long pool") { addLongPools(1L, 2L); append(I.PUSH_1, 0, I.LONG); appendIndex(2) },
            poolCase("long pool") { append(I.PUSH_1, 0, I.LONG); appendIndex(0) },
            poolCase("long pool") { addLongPool(1L); append(I.PUSH_1, 0, I.LONG_EX); appendConst4(1) },
            poolCase("long pool") { addLongPool(1L); append(I.PUSH_1, 0, I.LONG_EX); appendConst4(-1) },
            poolCase("long pool") { addLongPool(1L); append(I.PUSH_1, 0, I.LONG_EX); appendConst4(Int.MIN_VALUE) },
            poolCase("string pool") { addStringPools("a", "b"); append(I.PUSH_1, 0, I.STRING); appendIndex(2) },
            poolCase("string pool") { append(I.PUSH_1, 0, I.STRING); appendIndex(0x7FFF) },
            poolCase("string pool") { addStringPool("a"); append(I.PUSH_1, 0, I.STR_EX); appendConst4(1) },
            poolCase("string pool") { addStringPool("a"); append(I.PUSH_1, 0, I.STR_EX); appendConst4(-1) },
        )
        for ((pool, build) in cases) {
            val kit = BytecodeTestKit()
            val fn = kit.function { build(); append(I.RET) }
            val e = kit.runFailing()
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, pool)
            assertSame(fn, e.originFunction)
            assertEquals(2, e.originPc) // push_1 の後の命令の位置
            kit.assertDepths()
        }
    }

    private fun poolCase(pool: String, build: FrameImage.() -> Unit): Pair<String, FrameImage.() -> Unit> =
        pool to build

    @Test
    fun `long on a full long stack is stack overflow`() {
        val kit = BytecodeTestKit(Mcvm.create(longStackSize = 1))
        kit.function("test(L)") {
            addLongPool(3L)
            append(I.LONG); appendIndex(0)
            append(I.RET)
        }
        val e = kit.runFailing("test(L)") { long(1L) }
        kit.assertBuiltin(e, BuiltinExceptionKind.STACK_OVERFLOW, "LONG")
    }

    // ---- ホルダー（要件 3.4, 3.5） ----

    @Test
    fun `pop and push of long and string holders round trip and push the index`() {
        // push_* は Var[$0] 番のホルダーを読むので、pop_* が積んだ番号を変数に保存してから使う
        kit.function("test(L;T)", varSize = 3, longHolderSize = 3, stringHolderSize = 2) {
            append(I.POP_T); appendIndex(1)
            append(I.DUP_I)
            append(I.STORE); appendIndex(1) // Var[1] = 1
            append(I.POP_L); appendIndex(2)
            append(I.DUP_I)
            append(I.STORE); appendIndex(0) // Var[0] = 2
            append(I.PUSH_L); appendIndex(0)
            append(I.PUSH_L); appendIndex(0)
            append(I.PUSH_T); appendIndex(1)
            append(I.PUSH_T); appendIndex(2) // Var[2] = 0 なので tH[0]（null）
            append(I.RET)
        }
        kit.run("test(L;T)") { long(42L); string("s") }
        assertEquals(listOf(1, 2), kit.popInts())
        assertEquals(listOf(42L, 42L), kit.popLongs())
        assertEquals(listOf("s", null), kit.popStrings())
        kit.assertDepths()
    }

    @Test
    fun `pop and push of object and array holders keep the same references`() {
        kit.function(
            "test(^test.Test;[I;[L;[T;[^test.Test)",
            varSize = 3, objectHolderSize = 1, intArrayHolderSize = 2, longArrayHolderSize = 1,
            stringArrayHolderSize = 1, objectArrayHolderSize = 3,
        ) {
            // Var[n] = n にして、push_* の $0 にホルダー番号と同じ変数番号を使えるようにする（Var[0] は既定の 0）
            append(I.POP_OA); appendIndex(2)
            append(I.DUP_I)
            append(I.STORE); appendIndex(2)
            append(I.POP_TA); appendIndex(0)
            append(I.POP_LA); appendIndex(0)
            append(I.POP_IA); appendIndex(1)
            append(I.DUP_I)
            append(I.STORE); appendIndex(1)
            append(I.POP_O); appendIndex(0)
            append(I.PUSH_O); appendIndex(0)
            append(I.PUSH_IA); appendIndex(1)
            append(I.PUSH_LA); appendIndex(0)
            append(I.PUSH_TA); appendIndex(0)
            append(I.PUSH_OA); appendIndex(2)
            append(I.PUSH_OA); appendIndex(0)
            append(I.RET)
        }
        kit.confirm()
        val obj = kit.testClass.newInstance()
        val ia = intArrayOf(1)
        val la = longArrayOf(2L)
        val ta = arrayOf<String?>("x")
        val oa = arrayOf<McvmObject?>(null)
        kit.run("test(^test.Test;[I;[L;[T;[^test.Test)") { obj(obj); intArray(ia); longArray(la); stringArray(ta); objectArray(oa) }
        assertEquals(listOf(2, 0, 0, 1, 0), kit.popInts())
        kit.assertDepths(obj = 1, intArray = 1, longArray = 1, stringArray = 1, objectArray = 2)
        assertSame(obj, vm.popObject())
        assertSame(ia, vm.popIntArray())
        assertSame(la, vm.popLongArray())
        assertSame(ta, vm.popStringArray())
        assertNull(vm.popObjectArray())
        assertSame(oa, vm.popObjectArray())
        kit.assertDepths()
    }

    @Test
    fun `push reads the holder whose index is stored in the variable list`() {
        kit.function("test(L)", varSize = 2, longHolderSize = 3) {
            append(I.POP_L); appendIndex(2)
            append(I.STORE); appendIndex(1) // Var[1] = 2
            append(I.PUSH_L); appendIndex(1) // lH[Var[1]] = lH[2]
            append(I.PUSH_L); appendIndex(0) // lH[Var[0]] = lH[0]
            append(I.RET)
        }
        kit.run("test(L)") { long(42L) }
        assertEquals(listOf(42L, 0L), kit.popLongs())
        kit.assertDepths()
    }

    @Test
    fun `holder index at or beyond the size is invalid code`() {
        val ops = listOf(I.POP_L, I.POP_T, I.POP_O, I.POP_IA, I.POP_LA, I.POP_TA, I.POP_OA)
        for (op in ops) {
            for ((size, index) in listOf(0 to 0, 2 to 2, 2 to 0x80)) {
                val kit = BytecodeTestKit()
                val fn = kit.function(
                    "test(L;T;^test.Test;[I;[L;[T;[^test.Test)",
                    longHolderSize = size, stringHolderSize = size, objectHolderSize = size,
                    intArrayHolderSize = size, longArrayHolderSize = size, stringArrayHolderSize = size,
                    objectArrayHolderSize = size,
                ) {
                    append(I.PUSH_1, 0)
                    append(op); appendIndex(index)
                    append(I.RET)
                }
                val e = kit.runFailing("test(L;T;^test.Test;[I;[L;[T;[^test.Test)") {
                    long(1L); string("s"); obj(null); intArray(null); longArray(null); stringArray(null)
                    objectArray(null)
                }
                kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "LOCAL_INDEX_OUT_OF_RANGE", "index=$index")
                assertSame(fn, e.originFunction, McvmInstructionSet.nameOf(op))
                assertEquals(2, e.originPc)
                kit.assertDepths()
            }
        }
    }

    @Test
    fun `push with a variable value outside the holder is invalid code`() {
        val targets = listOf(
            I.PUSH_L to "LONG", I.PUSH_T to "STRING", I.PUSH_O to "OBJECT", I.PUSH_IA to "INT_ARRAY",
            I.PUSH_LA to "LONG_ARRAY", I.PUSH_TA to "STRING_ARRAY", I.PUSH_OA to "OBJECT_ARRAY",
        )
        for ((op, target) in targets) {
            for ((size, holderIndex) in listOf(0 to 0, 2 to 2, 2 to 0x80, 2 to -1)) {
                val kit = BytecodeTestKit()
                var pushPc = -1
                val fn = kit.function(
                    varSize = 1,
                    longHolderSize = size, stringHolderSize = size, objectHolderSize = size,
                    intArrayHolderSize = size, longArrayHolderSize = size, stringArrayHolderSize = size,
                    objectArrayHolderSize = size,
                ) {
                    append(I.PUSH_4); appendConst4(holderIndex)
                    append(I.STORE); appendIndex(0) // Var[0] = holderIndex
                    pushPc = codeSize
                    append(op); appendIndex(0)
                    append(I.RET)
                }
                val e = kit.runFailing()
                val name = McvmInstructionSet.nameOf(op)
                kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "LOCAL_INDEX_OUT_OF_RANGE", "target=$target", "index=$holderIndex")
                assertSame(fn, e.originFunction, name)
                assertEquals(pushPc, e.originPc, name)
                kit.assertDepths()
            }
        }
    }

    @Test
    fun `push with an operand beyond the variable list is invalid code`() {
        val ops = listOf(I.PUSH_L, I.PUSH_T, I.PUSH_O, I.PUSH_IA, I.PUSH_LA, I.PUSH_TA, I.PUSH_OA)
        for (op in ops) {
            for ((size, index) in listOf(0 to 0, 2 to 2, 2 to 0x80)) {
                val kit = BytecodeTestKit()
                kit.function(
                    varSize = size,
                    longHolderSize = 1, stringHolderSize = 1, objectHolderSize = 1, intArrayHolderSize = 1,
                    longArrayHolderSize = 1, stringArrayHolderSize = 1, objectArrayHolderSize = 1,
                ) {
                    append(op); appendIndex(index)
                    append(I.RET)
                }
                val e = kit.runFailing()
                kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "LOCAL_INDEX_OUT_OF_RANGE", "target=INT", "index=$index")
                assertEquals(0, e.originPc, McvmInstructionSet.nameOf(op))
                kit.assertDepths()
            }
        }
    }

    @Test
    fun `pop from an empty stack into a holder is invalid code`() {
        val ops = listOf(I.POP_L, I.POP_T, I.POP_O, I.POP_IA, I.POP_LA, I.POP_TA, I.POP_OA)
        for (op in ops) {
            val kit = BytecodeTestKit()
            kit.function(
                longHolderSize = 1, stringHolderSize = 1, objectHolderSize = 1, intArrayHolderSize = 1,
                longArrayHolderSize = 1, stringArrayHolderSize = 1, objectArrayHolderSize = 1,
            ) {
                append(op); appendIndex(0)
                append(I.RET)
            }
            val e = kit.runFailing()
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "STACK_UNDERFLOW")
        }
    }

    @Test
    fun `pop_l pushing its index on a full int stack is stack overflow`() {
        val kit = BytecodeTestKit(Mcvm.create(intStackSize = 1))
        kit.function("test(I;L)", longHolderSize = 1) {
            append(I.POP_L); appendIndex(0)
            append(I.RET)
        }
        val e = kit.runFailing("test(I;L)") { int(1); long(5L) }
        kit.assertBuiltin(e, BuiltinExceptionKind.STACK_OVERFLOW, "INT")
    }

    @Test
    fun `holders are relative to the current frame`() {
        // 呼び出し元のフレーム（入口の外）は無いので、2 回の実行でホルダーが毎回 0 / null から始まることを確認する
        kit.function(varSize = 1, longHolderSize = 1, stringHolderSize = 1) {
            append(I.PUSH_L); appendIndex(0)
            append(I.PUSH_T); appendIndex(0)
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(0L), kit.popLongs())
        assertEquals(listOf<String?>(null), kit.popStrings())
    }

    // ---- 変数リスト（要件 3.6, 3.7, 3.9） ----

    @Test
    fun `store and load use the variable list`() {
        kit.function("test(I;I)", varSize = 3) {
            append(I.STORE); appendIndex(2)
            append(I.STORE); appendIndex(0)
            append(I.LOAD); appendIndex(2)
            append(I.LOAD); appendIndex(1)
            append(I.LOAD); appendIndex(0)
            append(I.LOAD); appendIndex(2)
            append(I.RET)
        }
        kit.run("test(I;I)") { int(-7, 99) }
        assertEquals(listOf(99, 0, -7, 99), kit.popInts())
        kit.assertDepths()
    }

    @Test
    fun `store and load beyond the variable list are invalid code`() {
        for (op in listOf(I.STORE, I.LOAD)) {
            for ((size, index) in listOf(0 to 0, 3 to 3, 3 to 0x7FFF)) {
                val kit = BytecodeTestKit()
                kit.function("test(I)", varSize = size) {
                    append(op); appendIndex(index)
                    append(I.RET)
                }
                val e = kit.runFailing("test(I)") { int(4) }
                kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "LOCAL_INDEX_OUT_OF_RANGE", "index=$index")
                assertEquals(0, e.originPc)
            }
        }
    }

    @Test
    fun `store from an empty int stack is invalid code`() {
        kit.function(varSize = 1) {
            append(I.STORE); appendIndex(0)
            append(I.RET)
        }
        kit.assertBuiltin(kit.runFailing(), BuiltinExceptionKind.INVALID_CODE, "STACK_UNDERFLOW")
    }

    @Test
    fun `load on a full int stack is stack overflow`() {
        val kit = BytecodeTestKit(Mcvm.create(intStackSize = 1))
        kit.function(varSize = 1) {
            append(I.PUSH_1, 1)
            append(I.LOAD); appendIndex(0)
            append(I.RET)
        }
        kit.assertBuiltin(kit.runFailing(), BuiltinExceptionKind.STACK_OVERFLOW, "INT")
    }

    // ---- null（要件 3.8） ----

    @Test
    fun `null instructions push null to each reference stack`() {
        kit.function {
            append(I.NULL_T, I.NULL_O, I.NULL_IA, I.NULL_LA, I.NULL_TA, I.NULL_OA, I.NULL_OA)
            append(I.RET)
        }
        kit.run()
        kit.assertDepths(string = 1, obj = 1, intArray = 1, longArray = 1, stringArray = 1, objectArray = 2)
        assertNull(vm.popString())
        assertNull(vm.popObject())
        assertNull(vm.popIntArray())
        assertNull(vm.popLongArray())
        assertNull(vm.popStringArray())
        assertNull(vm.popObjectArray())
        assertNull(vm.popObjectArray())
    }

    @Test
    fun `null instructions on a full stack are stack overflow`() {
        val cases = listOf(
            I.NULL_T to StackType.STRING, I.NULL_O to StackType.OBJECT, I.NULL_IA to StackType.INT_ARRAY,
            I.NULL_LA to StackType.LONG_ARRAY, I.NULL_TA to StackType.STRING_ARRAY,
            I.NULL_OA to StackType.OBJECT_ARRAY,
        )
        for ((op, type) in cases) {
            val vm = Mcvm.create(
                stringStackSize = 1, objectStackSize = 1, intArrayStackSize = 1, longArrayStackSize = 1,
                stringArrayStackSize = 1, objectArrayStackSize = 1,
            )
            val kit = BytecodeTestKit(vm)
            kit.function { append(op, op, I.RET) }
            val e = kit.runFailing()
            kit.assertBuiltin(e, BuiltinExceptionKind.STACK_OVERFLOW, type.name)
            assertEquals(1, e.originPc)
        }
    }
}
