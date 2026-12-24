// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmMemoryException
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.MemoryFault
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.DefinitionError
import net.waclap.mcvm.model.McvmDefinitionException
import net.waclap.mcvm.model.McvmModelException
import net.waclap.mcvm.model.McvmPhaseException
import net.waclap.mcvm.model.ModelFault
import net.waclap.mcvm.model.NativeFunction
import net.waclap.mcvm.model.mcvmClass

/**
 * 内部異常・外部例外から例外オブジェクトへの変換（要件 15.3, 15.4, 15.5, 18.12）。
 */
class FaultTranslatorTest {
    private val vm = Mcvm.create()
    private val target = vm.createClass("a.B")
    private val method = target.createNativeFun("fun(I)")

    init {
        method.setProcess { }
    }

    private fun kindOf(obj: McvmObject): BuiltinExceptionKind? =
        BuiltinExceptionKind.entries.firstOrNull { vm.builtins[it] === obj.mcvmClass }

    private fun assertTranslated(t: Throwable, kind: BuiltinExceptionKind, vararg parts: String) {
        val obj = vm.toVmException(t)
        assertEquals(kind, kindOf(obj), "kind for $t")
        val message = assertNotNull(vm.builtins.messageOf(obj))
        for (part in parts) assertTrue(part in message, "'$part' not in '$message'")
    }

    private fun memory(fault: MemoryFault, type: StackType? = StackType.OBJECT, index: Int = 5, limit: Int = 3) =
        McvmMemoryException(fault, type, index, limit)

    @Test
    fun `memory faults map to stack overflow`() {
        vm.confirm()
        for (fault in listOf(
            MemoryFault.STACK_OVERFLOW,
            MemoryFault.AREA_EXHAUSTED,
            MemoryFault.FRAME_DEPTH_EXCEEDED,
            MemoryFault.STACK_MARK_OVERFLOW,
        )) {
            assertTranslated(memory(fault), BuiltinExceptionKind.STACK_OVERFLOW, "stack overflow", fault.name, "OBJECT", "5", "3")
        }
    }

    @Test
    fun `memory faults map to invalid code`() {
        vm.confirm()
        for (fault in listOf(
            MemoryFault.STACK_UNDERFLOW,
            MemoryFault.LOCAL_INDEX_OUT_OF_RANGE,
            MemoryFault.NO_FRAME,
            MemoryFault.INVALID_STACK_MARK,
            MemoryFault.MALFORMED_ARRAY,
        )) {
            assertTranslated(memory(fault), BuiltinExceptionKind.INVALID_CODE, fault.name, "OBJECT", "5", "3")
        }
    }

    @Test
    fun `array index and negative size memory faults`() {
        vm.confirm()
        assertTranslated(
            memory(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, null, 5, 3),
            BuiltinExceptionKind.INDEX_OUT_OF_BOUNDS,
            "index 5 out of bounds for length 3",
        )
        assertTranslated(
            memory(MemoryFault.NEGATIVE_ARRAY_SIZE, null, -4, -1),
            BuiltinExceptionKind.NEGATIVE_ARRAY_SIZE,
            "-4",
        )
    }

    @Test
    fun `model faults map by kind`() {
        vm.confirm()
        for (fault in listOf(
            ModelFault.FIELD_INDEX_OUT_OF_RANGE,
            ModelFault.MEMBER_INDEX_OUT_OF_RANGE,
            ModelFault.FIELD_TYPE_MISMATCH,
            ModelFault.MEMBER_TYPE_MISMATCH,
            ModelFault.FOREIGN_OBJECT,
        )) {
            assertTranslated(McvmModelException(fault, target, null, 7), BuiltinExceptionKind.INVALID_CODE, fault.name, "a.B", "7")
        }
        val base = vm.builtins.base
        assertTranslated(
            McvmModelException(ModelFault.CLASS_CAST, target, null, -1, base),
            BuiltinExceptionKind.CLASS_CAST,
            "a.B",
            base.name,
        )
        assertTranslated(
            McvmModelException(ModelFault.METHOD_NOT_FOUND, target, method.signature, -1),
            BuiltinExceptionKind.METHOD_NOT_FOUND,
            "method not found: a.B fun(I)",
        )
    }

    @Test
    fun `definition errors and other runtime exceptions become native errors`() {
        vm.confirm()
        assertTranslated(
            McvmDefinitionException(DefinitionError.DUPLICATE_CLASS, "a.B"),
            BuiltinExceptionKind.NATIVE_ERROR,
            "McvmDefinitionException",
            "a.B",
        )
        assertTranslated(IllegalStateException("boom"), BuiltinExceptionKind.NATIVE_ERROR, "IllegalStateException", "boom")
        assertTranslated(McvmCommandException("bad"), BuiltinExceptionKind.NATIVE_ERROR, "bad")
    }

    @Test
    fun `nested runtime exception is unwrapped to its original object`() {
        vm.confirm()
        val original = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "/ by zero")
        val nested = McvmRuntimeException("x", original, "c", "/ by zero", null, -1, vm = vm)
        assertSame(original, vm.toVmException(nested))
        assertSame(original, vm.toVmException(VmThrow(original)))
    }

    @Test
    fun `nested runtime exception without an object becomes a native error`() {
        vm.confirm()
        val nested = McvmRuntimeException("definition failed", null, null, null, null, -1, vm = vm)
        assertTranslated(nested, BuiltinExceptionKind.NATIVE_ERROR, "definition failed")
    }

    @Test
    fun `instruction limit and errors are not translated`() {
        vm.confirm()
        val limit = McvmInstructionLimitException(10, vm)
        assertSame(limit, assertFailsWith<McvmInstructionLimitException> { vm.toVmException(limit) })
        val error = StackOverflowError()
        assertSame(error, assertFailsWith<StackOverflowError> { vm.toVmException(error) })
    }

    @Test
    fun `vm throw has no stack trace`() {
        vm.confirm()
        val t = VmThrow(vm.builtins.create(BuiltinExceptionKind.BASE, "m"))
        assertEquals(0, t.stackTrace.size)
        assertNull(t.cause)
    }

    @Test
    fun `origin is recorded when a new object is created and kept for a vm throw`() {
        val caller = target.createNativeFun("caller()")
        caller.setProcess { }
        vm.confirm()
        vm.toVmException(IllegalStateException("x"), caller, 12)
        assertSame(caller, vm.originFunction)
        assertEquals(12, vm.originPc)

        val original = vm.builtins.create(BuiltinExceptionKind.BASE, "m")
        vm.toVmException(VmThrow(original), method, 99)
        assertSame(caller, vm.originFunction)
        assertEquals(12, vm.originPc)
    }

    @Test
    fun `nested runtime exception restores its own origin or falls back to the call instruction`() {
        val caller = target.createNativeFun("caller()")
        caller.setProcess { }
        vm.confirm()
        val original = vm.builtins.create(BuiltinExceptionKind.BASE, "m")

        // 発生位置を持つ例外: その位置に戻す（要件 17.2）
        vm.toVmException(IllegalStateException("later"), method, 1)
        assertSame(original, vm.toVmException(McvmRuntimeException("x", original, null, null, caller, 12, vm = vm), method, 99))
        assertSame(caller, vm.originFunction)
        assertEquals(12, vm.originPc)

        // 発生位置を持たない例外（入口での活性化の前の失敗）: 呼び出し命令の位置にする（要件 17.4）
        assertSame(original, vm.toVmException(McvmRuntimeException("x", original, null, null, null, -1, vm = vm), method, 99))
        assertSame(method, vm.originFunction)
        assertEquals(99, vm.originPc)
    }

    @Test
    fun `native unexpected exception becomes native error vm throw`() {
        val failing = target.createNativeFun("fail()")
        failing.setProcess { throw IllegalArgumentException("bad argument") }
        vm.confirm()
        val thrown = assertFailsWith<VmThrow> { vm.callNativeTranslated(failing) }
        assertEquals(BuiltinExceptionKind.NATIVE_ERROR, kindOf(thrown.exception))
        assertTrue("bad argument" in assertNotNull(vm.builtins.messageOf(thrown.exception)))
    }

    @Test
    fun `native memory fault is translated by the table`() {
        val underflow = target.createNativeFun("under()")
        underflow.setProcess { it.popInt() }
        vm.confirm()
        val thrown = assertFailsWith<VmThrow> { vm.callNativeTranslated(underflow) }
        assertEquals(BuiltinExceptionKind.INVALID_CODE, kindOf(thrown.exception))
    }

    @Test
    fun `native success leaves results on the stack`() {
        val ok = target.createNativeFun("ok()I")
        ok.setProcess { it.pushInt(42) }
        vm.confirm()
        vm.callNativeTranslated(ok)
        assertEquals(42, vm.popInt())
    }

    @Test
    fun `native nested runtime exception is unwrapped`() {
        val nestedFn = target.createNativeFun("nested()")
        val noObjectFn = target.createNativeFun("noObject()")
        var original: McvmObject? = null
        nestedFn.setProcess { throw McvmRuntimeException("x", original, null, null, null, -1, vm = vm) }
        noObjectFn.setProcess { throw McvmRuntimeException("inner failure", null, null, null, null, -1, vm = vm) }
        vm.confirm()
        original = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "/ by zero")
        assertSame(original, assertFailsWith<VmThrow> { vm.callNativeTranslated(nestedFn) }.exception)
        val none = assertFailsWith<VmThrow> { vm.callNativeTranslated(noObjectFn) }
        assertEquals(BuiltinExceptionKind.NATIVE_ERROR, kindOf(none.exception))
        assertTrue("inner failure" in assertNotNull(vm.builtins.messageOf(none.exception)))
    }

    @Test
    fun `native limit and errors propagate`() {
        val limited = target.createNativeFun("lim()")
        limited.setProcess { throw McvmInstructionLimitException(5, vm) }
        val erroring = target.createNativeFun("err()")
        erroring.setProcess { throw OutOfMemoryError("oom") }
        vm.confirm()
        assertFailsWith<McvmInstructionLimitException> { vm.callNativeTranslated(limited) }
        assertFailsWith<OutOfMemoryError> { vm.callNativeTranslated(erroring) }
    }

    @Test
    fun `builtin constructor with null receiver becomes native error`() {
        vm.confirm()
        val ctor = vm.builtins.base.functions.filterIsInstance<NativeFunction>().first { it.signature.text == "(T)" }
        vm.pushObject(null)
        vm.pushString("m")
        val thrown = assertFailsWith<VmThrow> { vm.callNativeTranslated(ctor) }
        assertEquals(BuiltinExceptionKind.NATIVE_ERROR, kindOf(thrown.exception))
    }

    @Test
    fun `native registering a class after confirm becomes native error and classes stay unchanged`() {
        val register = target.createNativeFun("register()")
        register.setProcess { it.createClass("late.Class") }
        vm.confirm()
        val before = vm.classes.toList()
        val thrown = assertFailsWith<VmThrow> { vm.callNativeTranslated(register) }
        assertEquals(BuiltinExceptionKind.NATIVE_ERROR, kindOf(thrown.exception))
        assertTrue("IllegalStateException" in assertNotNull(vm.builtins.messageOf(thrown.exception)))
        assertEquals(before, vm.classes.toList())
        assertNull(vm.findClass("late.Class"))
    }

    @Test
    fun `command executor results and failures`() {
        vm.confirm()
        val missing = assertFailsWith<VmThrow> { vm.executeCommandTranslated("say hi") }
        assertEquals(BuiltinExceptionKind.COMMAND, kindOf(missing.exception))
        assertTrue("say hi" in assertNotNull(vm.builtins.messageOf(missing.exception)))

        vm.commandExecutor = McvmCommandExecutor { it.length }
        assertEquals(6, vm.executeCommandTranslated("say hi"))

        vm.commandExecutor = McvmCommandExecutor { throw McvmCommandException("syntax error") }
        val failed = assertFailsWith<VmThrow> { vm.executeCommandTranslated("bad") }
        assertEquals(BuiltinExceptionKind.COMMAND, kindOf(failed.exception))
        assertTrue("syntax error" in assertNotNull(vm.builtins.messageOf(failed.exception)))

        vm.commandExecutor = McvmCommandExecutor { throw IllegalArgumentException("oops") }
        val other = assertFailsWith<VmThrow> { vm.executeCommandTranslated("bad") }
        assertEquals(BuiltinExceptionKind.COMMAND, kindOf(other.exception))
        assertTrue("oops" in assertNotNull(vm.builtins.messageOf(other.exception)))
    }

    @Test
    fun `runtime exceptions of another vm are neither unwrapped nor propagated as an abort`() {
        val other = Mcvm.create()
        var thrownByNative: Throwable = IllegalStateException("not set")
        val nativeFn = target.createNativeFun("foreign()").apply { setProcess { throw thrownByNative } }
        vm.confirm()
        val foreignObject = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "/ by zero")
        // 別の VM（と、VM 以外が作った vm = null）の例外は元のオブジェクトに戻さず、打ち切りとしても扱わない（要件 17.7）
        for (owner in listOf(other, null)) {
            val nested = McvmRuntimeException("other failed", foreignObject, null, null, null, -1, vm = owner)
            val limit = McvmInstructionLimitException(7, owner)

            val translated = vm.toVmException(nested)
            assertNotSame(foreignObject, translated, "$owner")
            assertEquals(BuiltinExceptionKind.NATIVE_ERROR, kindOf(translated))
            assertTrue("other failed" in assertNotNull(vm.builtins.messageOf(translated)))
            assertEquals(BuiltinExceptionKind.NATIVE_ERROR, kindOf(vm.toVmException(limit)))

            thrownByNative = limit
            val viaNative = assertFailsWith<VmThrow>("$owner") { vm.callNativeTranslated(nativeFn) }
            assertEquals(BuiltinExceptionKind.NATIVE_ERROR, kindOf(viaNative.exception))
            assertTrue("instruction limit exceeded: 7" in assertNotNull(vm.builtins.messageOf(viaNative.exception)))

            for (thrown in listOf(nested, limit)) {
                vm.commandExecutor = McvmCommandExecutor { throw thrown }
                val viaCommand = assertFailsWith<VmThrow>("$owner") { vm.executeCommandTranslated("c") }
                assertEquals(BuiltinExceptionKind.COMMAND, kindOf(viaCommand.exception))
                val message = assertNotNull(vm.builtins.messageOf(viaCommand.exception))
                assertTrue("command failed: c" in message && thrown.message.orEmpty() in message, message)
            }
        }
    }

    @Test
    fun `command executor nested runtime exception is unwrapped`() {
        vm.confirm()
        val original = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "/ by zero")
        vm.commandExecutor = McvmCommandExecutor { throw McvmRuntimeException("x", original, null, null, null, -1, vm = vm) }
        assertSame(original, assertFailsWith<VmThrow> { vm.executeCommandTranslated("c") }.exception)

        vm.commandExecutor = McvmCommandExecutor { throw McvmRuntimeException("x", null, null, null, null, -1, vm = vm) }
        val none = assertFailsWith<VmThrow> { vm.executeCommandTranslated("c") }
        assertEquals(BuiltinExceptionKind.NATIVE_ERROR, kindOf(none.exception))

        vm.commandExecutor = McvmCommandExecutor { throw McvmInstructionLimitException(3, vm) }
        assertFailsWith<McvmInstructionLimitException> { vm.executeCommandTranslated("c") }
    }

    @Test
    fun `command executor registering a class after confirm becomes command and classes stay unchanged`() {
        vm.confirm()
        val before = vm.classes.toList()
        vm.commandExecutor = McvmCommandExecutor { vm.createClass("late.Class"); 0 }
        val thrown = assertFailsWith<VmThrow> { vm.executeCommandTranslated("c") }
        assertEquals(BuiltinExceptionKind.COMMAND, kindOf(thrown.exception))
        assertEquals(before, vm.classes.toList())
        assertNull(vm.findClass("late.Class"))
    }

    // ---- フェーズに合わない操作（公開する型名は IllegalStateException のまま） ----

    @Test
    fun `entries before confirm are phase violations with the same message`() {
        val entries = listOf<Pair<String, () -> Unit>>(
            "MCrafty VM is not confirmed yet: invokeMethod(fun(I))" to { vm.invokeMethod(vm.signature("fun(I)")) },
            "MCrafty VM is not confirmed yet: run(say hi)" to { vm.run("say hi") },
        )
        for ((message, entry) in entries) {
            val error = assertFailsWith<IllegalStateException>(message) { entry() }
            assertIs<McvmPhaseException>(error)
            assertEquals(message, error.message)
        }
    }

    @Test
    fun `phase violations keep the public type name in translated messages`() {
        val violation = "java.lang.IllegalStateException: MCrafty VM is already confirmed: createClass(late.Class) is not allowed"
        val register = target.createNativeFun("register()")
        register.setProcess { it.createClass("late.Class") }
        vm.confirm()

        val native = assertFailsWith<VmThrow> { vm.callNativeTranslated(register) }
        assertEquals("native function failed: $violation", vm.builtins.messageOf(native.exception))

        vm.commandExecutor = McvmCommandExecutor { vm.createClass("late.Class"); 0 }
        val command = assertFailsWith<VmThrow> { vm.executeCommandTranslated("c") }
        assertEquals("command failed: c: $violation", vm.builtins.messageOf(command.exception))
    }
}
