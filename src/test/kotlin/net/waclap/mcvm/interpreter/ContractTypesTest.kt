// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmConfig
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.NativeFunction

/**
 * 下流（vm-minecraft-integration・呼び出し元の Kotlin コード）と共有する契約の型のテスト（要件 13.1, 16.3, 17.2）。
 */
class ContractTypesTest {
    private class ProbeModel : McvmModel(McvmConfig()) {
        override fun execute(function: McvmFunction, receiverCount: Int) {
            when (function) {
                is NativeFunction -> function.process.execute(this)
                is FrameImage -> Unit
            }
        }
    }

    private class Probe : McvmObject()

    @Test
    fun `command executor is a fun interface taking a string and returning an int`() {
        val received = ArrayList<String>()
        val executor = McvmCommandExecutor { command ->
            received += command
            command.length
        }
        assertEquals(5, executor.execute("say a"))
        assertEquals(listOf("say a"), received)
    }

    @Test
    fun `command exception carries message and cause and is a runtime exception`() {
        val cause = IllegalArgumentException("syntax")
        val e = McvmCommandException("unknown command: foo", cause)
        assertEquals("unknown command: foo", e.message)
        assertSame(cause, e.cause)
        assertIs<RuntimeException>(e)
        assertNull(McvmCommandException("no cause").cause)
    }

    @Test
    fun `command exception made by users records a stack trace`() {
        val e = McvmCommandException("failed")
        assertTrue(e.stackTrace.isNotEmpty())
        assertFalse(e.isLightweight)
        assertSame(e, e.withStackTrace())
    }

    @Test
    fun `lightweight command exception keeps message and cause without a stack trace`() {
        val cause = IllegalArgumentException("syntax")
        val e = McvmCommandException.lightweight("unknown command: foo", cause)
        assertEquals("unknown command: foo", e.message)
        assertSame(cause, e.cause)
        assertTrue(e.stackTrace.isEmpty())
        assertTrue(e.isLightweight)
    }

    @Test
    fun `withStackTrace recreates a lightweight exception with the same message and cause`() {
        val cause = IllegalArgumentException("syntax")
        val light = McvmCommandException.lightweight("unknown command: foo", cause)
        val full = light.withStackTrace()
        assertEquals("unknown command: foo", full.message)
        assertSame(cause, full.cause)
        assertTrue(full.stackTrace.isNotEmpty())
        assertFalse(full.isLightweight)
    }

    @Test
    fun `command exceptions are of the failed kind unless the internal factory says otherwise`() {
        assertEquals(CommandFailureKind.FAILED, McvmCommandException("failed").kind)
        assertEquals(CommandFailureKind.FAILED, McvmCommandException("failed", RuntimeException("cause")).kind)
        assertEquals(CommandFailureKind.FAILED, McvmCommandException.lightweight("failed").kind)
    }

    @Test
    fun `lightweight command exception keeps the given kind`() {
        val cause = IllegalStateException("cause")
        for (kind in CommandFailureKind.entries) {
            val e = McvmCommandException.lightweight("failed", cause, kind)
            assertEquals(kind, e.kind)
            assertEquals("failed", e.message)
            assertSame(cause, e.cause)
            assertTrue(e.isLightweight)
        }
    }

    @Test
    fun `withStackTrace resets the kind to failed`() {
        val cause = IllegalStateException("cause")
        for (kind in CommandFailureKind.entries) {
            val full = McvmCommandException.lightweight("failed", cause, kind).withStackTrace()
            assertEquals(CommandFailureKind.FAILED, full.kind)
            assertEquals("failed", full.message)
            assertSame(cause, full.cause)
            assertFalse(full.isLightweight)
        }
    }

    @Test
    fun `vm commands use the installed vm path until the executor is set again`() {
        val vm = Mcvm.create()
        val executor = McvmCommandExecutor { 1 }
        vm.installCommandExecutor(executor) { _, _ -> 2 }
        assertSame(executor, vm.commandExecutor)
        assertEquals(2, vm.executeCommandTranslated("say a"))

        vm.commandExecutor = executor
        assertNull(vm.commandFromVm)
        assertEquals(1, vm.executeCommandTranslated("say a"))
    }

    @Test
    fun `command executor can report failure with command exception`() {
        val executor = McvmCommandExecutor { throw McvmCommandException("failed: $it") }
        val e = assertFailsWith<McvmCommandException> { executor.execute("kill @e") }
        assertEquals("failed: kill @e", e.message)
    }

    @Test
    fun `tick clock is a fun interface returning a long`() {
        var tick = 41L
        val clock = McvmTickClock { ++tick }
        assertEquals(42L, clock.currentTick())
        assertEquals(43L, clock.currentTick())
        val big = McvmTickClock { Long.MAX_VALUE }
        assertEquals(Long.MAX_VALUE, big.currentTick())
    }

    @Test
    fun `runtime exception holds all properties and cause`() {
        val vm = ProbeModel()
        val cls = vm.createClass("pkg.Main")
        val fn = cls.createNormalFun("f(I)I")
        val obj = Probe()
        val cause = IllegalStateException("root")
        val e = McvmRuntimeException("msg", obj, "pkg.Err", "boom", fn, 7, cause)
        assertEquals("msg", e.message)
        assertSame(obj, e.exception)
        assertEquals("pkg.Err", e.exceptionClassName)
        assertEquals("boom", e.exceptionMessage)
        assertSame(fn, e.originFunction)
        assertEquals(7, e.originPc)
        assertSame(cause, e.cause)
        assertIs<RuntimeException>(e)
    }

    @Test
    fun `runtime exception cause defaults to null and unknown origin is allowed`() {
        val e = McvmRuntimeException("definition error", null, null, null, null, -1)
        assertNull(e.exception)
        assertNull(e.exceptionClassName)
        assertNull(e.exceptionMessage)
        assertNull(e.originFunction)
        assertEquals(-1, e.originPc)
        assertNull(e.cause)
    }

    @Test
    fun `formatted message contains class name message and origin position`() {
        val vm = ProbeModel()
        val cls = vm.createClass("pkg.Main")
        val fn = cls.createNormalFun("f(I;L)I")
        val text = McvmRuntimeException.formatMessage("pkg.Err", "boom", fn, 12)
        assertEquals("pkg.Err: boom (at pkg.Main.f(I;L)I pc=12)", text)
        val e = McvmRuntimeException(text, Probe(), "pkg.Err", "boom", fn, 12)
        val message = e.message ?: error("message is null")
        assertTrue("pkg.Err" in message)
        assertTrue("boom" in message)
        assertTrue("pkg.Main.f(I;L)I" in message)
        assertTrue("pc=12" in message)
    }

    @Test
    fun `formatted message omits missing message and unknown origin`() {
        assertEquals("pkg.Err", McvmRuntimeException.formatMessage("pkg.Err", null, null, -1))
        assertEquals("pkg.Err: boom", McvmRuntimeException.formatMessage("pkg.Err", "boom", null, -1))
    }

    @Test
    fun `instruction limit exception is a runtime exception distinguishable by type and holds the limit`() {
        val thrown: RuntimeException = McvmInstructionLimitException(8192)
        assertTrue(thrown is McvmRuntimeException)
        assertTrue(thrown is McvmInstructionLimitException)
        val limit = assertIs<McvmInstructionLimitException>(thrown)
        assertEquals(8192, limit.limit)
        assertEquals("instruction limit exceeded: 8192", limit.message)
        assertNull(limit.exception)
        assertNull(limit.exceptionClassName)
        assertNull(limit.exceptionMessage)
        assertNull(limit.originFunction)
        assertEquals(-1, limit.originPc)
        assertNull(limit.cause)
    }

    @Test
    fun `ordinary runtime exception is not an instruction limit exception`() {
        val e: McvmRuntimeException = McvmRuntimeException("x", null, null, null, null, -1)
        assertFalse(e is McvmInstructionLimitException)
    }
}
