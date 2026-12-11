// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 実行ループと活性化の骨格（要件 2.1, 2.2, 2.3, 11.10, 11.13, 17.1, 17.3, 17.5）。
 */
class ExecutionLoopTest {
    private val kit = BytecodeTestKit()
    private val vm = kit.vm

    @Test
    fun `function with only ret returns to kotlin`() {
        kit.function { append(I.RET) }
        kit.run()
        assertEquals(0, vm.frameDepth)
        assertFalse(vm.isExecuting)
        assertEquals(1, vm.instructionCount)
        kit.assertDepths()
    }

    @Test
    fun `ret leaves arguments for the callee to consume and keeps values below`() {
        kit.function("test(I;T)") { append(I.RET) }
        kit.run("test(I;T)") { int(7, 1); string("a") }
        assertEquals(0, vm.frameDepth)
        assertEquals(listOf(7, 1), kit.popInts())
        assertEquals(listOf<String?>("a"), kit.popStrings())
    }

    @Test
    fun `reaching end of code without ret is invalid code`() {
        val fn = kit.function { }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "end of code")
        assertSame(fn, e.originFunction)
        assertEquals(0, e.originPc)
        assertEquals(0, vm.frameDepth)
    }

    @Test
    fun `undefined opcodes are invalid code at the instruction start`() {
        for (op in 0xF0..0xFF) {
            val kit = BytecodeTestKit()
            val fn = kit.function { append(op) }
            val e = kit.runFailing()
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "unknown opcode 0x%02X".format(op))
            assertSame(fn, e.originFunction)
            assertEquals(0, e.originPc)
            assertTrue("pc=0" in (e.message ?: ""), e.message)
        }
    }

    @Test
    fun `instruction after ret position is not executed`() {
        kit.function { append(I.RET, 0xF0) }
        kit.run()
        assertEquals(1, vm.instructionCount)
    }

    @Test
    fun `uncaught exception restores frames and stacks without arguments`() {
        kit.function("test(I;L;T;^test.Test)") { append(0xFF) }
        kit.confirm()
        val below = vm.builtins.base.newInstance()
        vm.pushInt(100)
        vm.pushObject(below)
        val before = kit.depths()
        val e = kit.runFailing("test(I;L;T;^test.Test)") { int(1); long(2L); string("s"); obj(null) }
        kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE)
        assertEquals(0, vm.frameDepth)
        assertFalse(vm.isExecuting)
        assertEquals(before, kit.depths())
        assertEquals(listOf(100), kit.popInts())
        assertEquals(listOf(below), kit.popObjects())
    }

    @Test
    fun `vm can run again after an uncaught exception`() {
        kit.function("bad()") { append(0xF0) }
        kit.function("good(I)") { append(I.RET) }
        val first = kit.runFailing("bad()")
        val second = kit.runFailing("bad()")
        kit.assertBuiltin(second, BuiltinExceptionKind.INVALID_CODE)
        assertEquals(first.exceptionClassName, second.exceptionClassName)
        kit.run("good(I)") { int(3) }
        assertEquals(listOf(3), kit.popInts())
        assertEquals(0, vm.frameDepth)
        assertFalse(vm.isExecuting)
    }

    @Test
    fun `native entry that pushes extra values is cleaned up to the baseline`() {
        kit.native("test(I)") { model ->
            model.pushInt(9)
            model.pushString("x")
            model.pushObject(null)
            error("boom")
        }
        vm.confirm()
        vm.pushInt(50)
        val e = kit.runFailing("test(I)") { int(1) }
        kit.assertBuiltin(e, BuiltinExceptionKind.NATIVE_ERROR, "boom")
        assertEquals(listOf(50), kit.popInts())
        kit.assertDepths()
    }

    @Test
    fun `stacks already below the baseline stay where they are`() {
        kit.native("test(I)") { model ->
            model.popInt()
            model.popInt()
            error("consumed too much")
        }
        vm.confirm()
        vm.pushInt(50)
        kit.runFailing("test(I)") { int(1) }
        kit.assertDepths()
    }

    @Test
    fun `native entry runs without creating a frame`() {
        var depthInside = -1
        kit.native("test(I)I") { model ->
            depthInside = model.frameDepth
            model.pushInt(model.popInt() * 2)
        }
        kit.run("test(I)I") { int(21) }
        assertEquals(0, depthInside)
        assertEquals(listOf(42), kit.popInts())
    }

    @Test
    fun `runtime exception message names the class message and origin`() {
        val fn = kit.function { append(0xE9) }
        val e = kit.runFailing()
        val className = vm.builtins[BuiltinExceptionKind.INVALID_CODE].name
        assertEquals(
            McvmRuntimeException.formatMessage(className, e.exceptionMessage, fn, 0),
            e.message,
        )
        assertNull(e.cause)
    }
}
