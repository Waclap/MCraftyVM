// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 8 種の複製と破棄（要件 9.1, 9.2）と、空・満杯のスタック（要件 2.6, 2.7）。
 */
class StackInstructionTest {
    private val kit = BytecodeTestKit()
    private val vm = kit.vm

    private val dups = listOf(I.DUP_I, I.DUP_L, I.DUP_T, I.DUP_O, I.DUP_IA, I.DUP_LA, I.DUP_TA, I.DUP_OA)
    private val drops = listOf(I.DROP_I, I.DROP_L, I.DROP_T, I.DROP_O, I.DROP_IA, I.DROP_LA, I.DROP_TA, I.DROP_OA)

    @Test
    fun `dup duplicates the top of each stack`() {
        kit.function(SIGNATURE) {
            for (op in dups) append(op)
            append(I.RET)
        }
        kit.confirm()
        val args = Values(kit)
        kit.run(SIGNATURE) { args.push(this) }
        kit.assertDepths(2, 3, 2, 2, 2, 2, 2, 2)
        assertEquals(listOf(3, 3), kit.popInts())
        assertEquals(listOf(1L, 4L, 4L), kit.popLongs())
        assertEquals(listOf<String?>("s", "s"), kit.popStrings())
        repeat(2) { assertSame(args.obj, vm.popObject()) }
        repeat(2) { assertSame(args.ia, vm.popIntArray()) }
        repeat(2) { assertSame(args.la, vm.popLongArray()) }
        repeat(2) { assertSame(args.ta, vm.popStringArray()) }
        repeat(2) { assertSame(args.oa, vm.popObjectArray()) }
    }

    @Test
    fun `dup duplicates null references`() {
        kit.function {
            append(I.NULL_T, I.DUP_T, I.NULL_OA, I.DUP_OA, I.RET)
        }
        kit.run()
        assertEquals(listOf<String?>(null, null), kit.popStrings())
        kit.assertDepths(objectArray = 2)
    }

    @Test
    fun `drop removes the top of each stack`() {
        kit.function(SIGNATURE) {
            for (op in drops) append(op)
            append(I.RET)
        }
        kit.confirm()
        val args = Values(kit)
        kit.run(SIGNATURE) { args.push(this) }
        kit.assertDepths(long = 1)
        assertEquals(listOf(1L), kit.popLongs())
    }

    @Test
    fun `drop keeps the values below`() {
        kit.function {
            append(I.PUSH_1, 1, I.PUSH_1, 2, I.PUSH_1, 3, I.DROP_I, I.DUP_I, I.RET)
        }
        kit.run()
        assertEquals(listOf(1, 2, 2), kit.popInts())
    }

    @Test
    fun `dup and drop on an empty stack are invalid code`() {
        for ((i, op) in (dups + drops).withIndex()) {
            val kit = BytecodeTestKit()
            val fn = kit.function { append(op, I.RET) }
            val e = kit.runFailing()
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "STACK_UNDERFLOW", StackType.entries[i % 8].name)
            assertSame(fn, e.originFunction, McvmInstructionSet.nameOf(op))
            assertEquals(0, e.originPc)
            kit.assertDepths()
        }
    }

    @Test
    fun `dup on a full stack is stack overflow`() {
        for ((i, op) in dups.withIndex()) {
            val kit = BytecodeTestKit(
                Mcvm.create(
                    intStackSize = 1, longStackSize = 1, stringStackSize = 1, objectStackSize = 1,
                    intArrayStackSize = 1, longArrayStackSize = 1, stringArrayStackSize = 1, objectArrayStackSize = 1,
                ),
            )
            val fn = kit.function("test(I;L;T;^test.Test;[I;[L;[T;[^test.Test)") { append(op, I.RET) }
            val e = kit.runFailing("test(I;L;T;^test.Test;[I;[L;[T;[^test.Test)") {
                int(1); long(2L); string("s"); obj(null); intArray(null); longArray(null); stringArray(null)
                objectArray(null)
            }
            kit.assertBuiltin(e, BuiltinExceptionKind.STACK_OVERFLOW, StackType.entries[i].name)
            assertSame(fn, e.originFunction, McvmInstructionSet.nameOf(op))
            assertEquals(0, e.originPc)
            kit.assertDepths()
        }
    }

    /** 8 種のスタックに積む引数（Long は 2 個）。 */
    private class Values(kit: BytecodeTestKit) {
        val obj: McvmObject = kit.testClass.newInstance()
        val ia = intArrayOf(1)
        val la = longArrayOf(2L)
        val ta = arrayOf<String?>("t")
        val oa = arrayOf<McvmObject?>(obj)

        fun push(args: BytecodeTestKit.Args) = with(args) {
            int(3); long(1L, 4L); string("s"); obj(obj); intArray(ia); longArray(la); stringArray(ta)
            objectArray(oa)
        }
    }

    private companion object {
        const val SIGNATURE = "test(I;L;L;T;^test.Test;[I;[L;[T;[^test.Test)"
    }
}
