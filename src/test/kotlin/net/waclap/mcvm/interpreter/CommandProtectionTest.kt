// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmConfig
import net.waclap.mcvm.memory.McvmMemoryException
import net.waclap.mcvm.memory.MemoryFault
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmPhaseException
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * コマンドの失敗を保護するかどうかの判定と、保護したときの状態の復元のテスト。
 *
 * [inFrame] で、通常関数から呼ばれたネイティブ関数の中（呼び出し元のフレームがある状態）で [executeCommandProtected] を呼ぶ。
 */
class CommandProtectionTest {

    private val kit = BytecodeTestKit()
    private val vm get() = kit.vm

    /** 別の VM。 */
    private val foreign = Mcvm.create().apply { confirm() }

    /** [inFrame] の中で実行する処理。 */
    private var body: () -> Unit = {}

    /** [body] を呼ぶ通常関数。変数リストとホルダーを 1 つずつ持つ。 */
    private val caller: FrameImage = kit.function(varSize = 1, longHolderSize = 1, stringHolderSize = 1) {
        call(BODY)
        append(I.RET)
    }

    /** コマンドの処理が残すフレームの関数定義。 */
    private val leftover: FrameImage =
        kit.function("leftover()", varSize = 2, longHolderSize = 2, stringHolderSize = 2) { append(I.RET) }

    init {
        kit.native(BODY) { body() }
        kit.function("boom()") { append(I.NULL_O, I.THROW) }
        kit.function("caught()") {
            val start = createAnchor()
            val end = createAnchor()
            val entry = addExceptionHandler(start, end, end)
            append(I.TRY)
            appendIndex(entry)
            placeAnchor(start)
            append(I.NULL_O, I.THROW)
            placeAnchor(end)
            append(I.DROP_O, I.RET)
        }
        kit.confirm()
    }

    // --- 判定の表 ---

    @Test
    fun `jvm errors and carried vm exceptions are not protected`() {
        assertProtection(false, StackOverflowError(), AssertionError("x"), VmThrow(exceptionOf(vm)))
    }

    @Test
    fun `runtime exceptions are protected only when they come from another vm`() {
        assertProtection(false, runtimeException(vm), McvmInstructionLimitException(10, vm))
        assertProtection(true, runtimeException(foreign), McvmInstructionLimitException(10, foreign))
        // VM 以外が作ったものは、別の VM の例外と同じく扱う
        assertProtection(true, runtimeException(null), McvmInstructionLimitException(10))
    }

    @Test
    fun `native throws are protected only when they come from another vm`() {
        assertProtection(false, NativeThrow(vm, exceptionOf(vm)))
        assertProtection(true, NativeThrow(foreign, exceptionOf(foreign)))
    }

    @Test
    fun `phase violations are not protected but other illegal states are`() {
        assertProtection(false, McvmPhaseException("not confirmed"))
        assertProtection(true, IllegalStateException("misuse"))
    }

    @Test
    fun `rejected commands are not protected but failed ones are`() {
        assertProtection(false, commandException(CommandFailureKind.REJECTED))
        assertProtection(true, commandException(CommandFailureKind.FAILED), McvmCommandException("custom"))
    }

    @Test
    fun `the cause of a failed or rejected command does not affect the decision`() {
        assertProtection(true, commandException(CommandFailureKind.FAILED, McvmPhaseException("x")))
        assertProtection(false, commandException(CommandFailureKind.REJECTED, RuntimeException("x")))
    }

    @Test
    fun `a wrapped failure is judged by its cause`() {
        val unprotected = listOf(
            StackOverflowError(),
            VmThrow(exceptionOf(vm)),
            runtimeException(vm),
            McvmInstructionLimitException(10, vm),
            NativeThrow(vm, exceptionOf(vm)),
            McvmPhaseException("x"),
            commandException(CommandFailureKind.REJECTED),
        )
        val protected = listOf(
            runtimeException(foreign),
            McvmInstructionLimitException(10, foreign),
            NativeThrow(foreign, exceptionOf(foreign)),
            commandException(CommandFailureKind.FAILED),
            IllegalStateException("x"),
        )
        for (cause in unprotected) assertProtection(false, wrapped(cause), wrapped(wrapped(cause)))
        for (cause in protected) assertProtection(true, wrapped(cause), wrapped(wrapped(cause)))
    }

    @Test
    fun `a wrapped failure without a cause is protected`() {
        assertProtection(true, wrapped(null))
    }

    @Test
    fun `other exceptions are protected`() {
        assertProtection(
            true,
            RuntimeException("x"),
            Exception("checked"),
            McvmMemoryException(MemoryFault.STACK_UNDERFLOW, StackType.INT, 0, 0),
        )
    }

    // --- 実行と失敗 ---

    @Test
    fun `a successful command returns the result and leaves what it changed`() = inFrame {
        onCommand {
            vm.pushInt(5)
            42
        }
        assertEquals(42, protect())
        assertEquals(listOf(5), kit.popInts())
    }

    @Test
    fun `the command and the fixed flag are passed to the route`() = inFrame {
        val seen = ArrayList<Pair<String, Boolean>>()
        val route = VmCommandRoute { command, fixed ->
            seen += command to fixed
            1
        }
        vm.installCommandExecutor({ error("the route must be used") }, route)
        vm.executeCommandProtected("a", caller, PC, fixed = true)
        vm.executeCommandProtected("b", caller, PC, fixed = false)
        assertEquals(listOf("a" to true, "b" to false), seen)
    }

    @Test
    fun `protected failures return zero through the route and a custom executor`() = inFrame {
        val failures = listOf(
            McvmCommandException("failed"),
            IllegalArgumentException("mod bug"),
            Exception("checked"),
            runtimeException(foreign),
            McvmInstructionLimitException(10, foreign),
            NativeThrow(foreign, exceptionOf(foreign)),
        )
        for (failure in failures) {
            vm.commandExecutor = McvmCommandExecutor { throw failure }
            assertEquals(0, protect(), "executor: $failure")
            vm.installCommandExecutor({ error("the route must be used") }, { _, _ -> throw failure })
            assertEquals(0, protect(), "route: $failure")
        }
    }

    @Test
    fun `a missing executor fails like the existing instructions`() = inFrame {
        vm.commandExecutor = null
        assertSameFailure()
    }

    @Test
    fun `unprotected failures are translated like the existing instructions`() = inFrame {
        val failures = listOf(
            commandException(CommandFailureKind.REJECTED),
            wrapped(McvmPhaseException("late registration")),
            McvmPhaseException("late registration"),
        )
        for (failure in failures) {
            vm.installCommandExecutor({ 0 }, { _, _ -> throw failure })
            assertSameFailure()
        }
    }

    @Test
    fun `nothing is restored for an unprotected failure`() = inFrame {
        onCommand {
            vm.pushInt(1)
            throw McvmPhaseException("late registration")
        }
        assertFailsWith<VmThrow> { protect() }
        assertEquals(listOf(1), kit.popInts())
    }

    @Test
    fun `an uncaught exception of a nested call keeps its object and origin`() = inFrame {
        var nested: McvmRuntimeException? = null
        onCommand {
            nested = assertFailsWith<McvmRuntimeException> { vm.invokeStatic("test.Test", "boom()") }
            throw nested
        }
        val thrown = assertFailsWith<VmThrow> { protect() }
        assertSame(nested?.exception, thrown.exception)
        assertSame(nested?.originFunction, vm.originFunction)
        assertEquals(nested?.originPc, vm.originPc)
    }

    @Test
    fun `an exception thrown by the native api keeps its object`() = inFrame {
        val exception = exceptionOf(vm)
        onCommand { throw NativeThrow(vm, exception) }
        assertSame(exception, assertFailsWith<VmThrow> { protect() }.exception)
        assertSame(caller, vm.originFunction)
        assertEquals(PC, vm.originPc)
    }

    @Test
    fun `an abort of this vm and jvm errors propagate unchanged`() = inFrame {
        for (failure in listOf(McvmInstructionLimitException(10, vm), StackOverflowError(), OutOfMemoryError("x"))) {
            onCommand { throw failure }
            assertSame(failure, assertFailsWith<Throwable> { protect() })
        }
    }

    // --- 復元 ---

    @Test
    fun `values left on every stack are removed`() = inFrame {
        pushAll(1)
        onCommand {
            repeat(3) { pushAll(9) }
            fail()
        }
        assertEquals(0, protect())
        assertEquals(List(8) { 1 }, vm.depths())
        assertStackTops(1)
    }

    @Test
    fun `values taken from every stack are replaced with zero or null`() = inFrame {
        repeat(3) { pushAll(it + 1) }
        onCommand {
            repeat(2) { StackType.entries.forEach(vm::drop) }
            fail()
        }
        assertEquals(0, protect())
        assertEquals(List(8) { 3 }, vm.depths())
        repeat(2) { assertPaddingOnTop() }
        assertStackTops(1)
    }

    @Test
    fun `padding clears values written over the taken ones`() = inFrame {
        repeat(2) { pushAll(it + 1) }
        onCommand {
            repeat(2) { StackType.entries.forEach(vm::drop) }
            pushAll(9)
            fail()
        }
        assertEquals(0, protect())
        assertPaddingOnTop()
        assertEquals(List(8) { 1 }, vm.depths())
    }

    @Test
    fun `full stacks can be padded back`() {
        val small = BytecodeTestKit(Mcvm(McvmConfig(intStackSize = 2)))
        val function = small.function { append(I.RET) }
        small.confirm()
        small.vm.commandExecutor = McvmCommandExecutor {
            small.vm.popInt()
            fail()
        }
        repeat(2) { small.vm.pushInt(7) }
        assertEquals(0, small.vm.executeCommandProtected("cmd", function, PC, fixed = false))
        assertEquals(listOf(7, 0), small.popInts())
    }

    @Test
    fun `frames left by the command are discarded and the locals are kept`() = inFrame {
        val frame = vm.currentFrame
        val depth = vm.frameDepth
        vm.vars[0] = 11
        vm.longHolder[0] = 12L
        vm.stringHolder[0] = "kept"
        onCommand {
            repeat(2) {
                vm.createFrame(leftover)
                vm.vars[0] = 99
                vm.longHolder[0] = 99L
                vm.stringHolder[0] = "left"
                vm.markStacks()
                vm.pushInt(3)
            }
            fail()
        }
        assertEquals(0, protect())
        assertSame(frame, vm.currentFrame)
        assertEquals(depth, vm.frameDepth)
        assertEquals(listOf<Any?>(11, 12L, "kept"), listOf(vm.vars[0], vm.longHolder[0], vm.stringHolder[0]))
        assertEquals(List(8) { 0 }, vm.depths())
    }

    @Test
    fun `the origin recorded before the command is restored`() = inFrame {
        vm.originFunction = leftover
        vm.originPc = 77
        onCommand {
            vm.invokeStatic("test.Test", "caught()")
            assertNotSame(leftover, vm.originFunction)
            fail()
        }
        assertEquals(0, protect())
        assertSame(leftover, vm.originFunction)
        assertEquals(77, vm.originPc)
    }

    @Test
    fun `an unset origin stays unset`() = inFrame {
        onCommand {
            vm.invokeStatic("test.Test", "caught()")
            fail()
        }
        assertEquals(0, protect())
        assertNull(vm.originFunction)
        assertEquals(-1, vm.originPc)
    }

    @Test
    fun `sources left by the command are removed`() {
        val sources = FakeVmSourceStack().apply { push("server") }
        vm.installCommandExecutor({ 0 }, { _, _ ->
            sources.push("left")
            sources.expansions["as @a"] = listOf("a")
            sources.expand("as @a", fixed = false)
            fail()
        }, sources)
        inFrame {
            sources.push("current")
            assertEquals(0, protect())
            assertEquals(2, sources.depth)
            assertEquals("current", sources.currentSource)
        }
    }

    @Test
    fun `sources taken by the command are not recreated`() {
        val sources = FakeVmSourceStack().apply { push("server"); push("taken") }
        vm.installCommandExecutor({ 0 }, { _, _ ->
            sources.rewind(1)
            fail()
        }, sources)
        inFrame {
            assertEquals(0, protect())
            assertEquals("server", sources.currentSource)
        }
    }

    @Test
    fun `a source stack installed by the command is rewound to its depth at installation`() {
        val old = FakeVmSourceStack().apply { push("old") }
        val new = FakeVmSourceStack().apply { repeat(3) { push("new$it") } }
        vm.installCommandExecutor({ 0 }, { _, _ ->
            old.push("left on old")
            vm.installCommandExecutor({ 0 }, { _, _ -> 0 }, new)
            new.push("left on new")
            fail()
        }, old)
        inFrame {
            assertEquals(0, protect())
            assertSame(new, vm.sourceStack)
            assertEquals("old", old.currentSource)
            assertEquals(3, new.depth)
            assertEquals("new2", new.currentSource)
        }
    }

    @Test
    fun `replacing the executor without a source stack still restores the old one`() {
        val old = FakeVmSourceStack().apply { push("old") }
        vm.installCommandExecutor({ 0 }, { _, _ ->
            old.push("left on old")
            vm.commandExecutor = McvmCommandExecutor { 5 }
            fail()
        }, old)
        inFrame {
            assertEquals(0, protect())
            assertNull(vm.sourceStack)
            assertEquals("old", old.currentSource)
            assertEquals(5, protect())
        }
    }

    // --- 補助 ---

    /** 通常関数から呼ばれたネイティブ関数の中で [block] を実行する。 */
    private fun inFrame(block: () -> Unit) {
        var ran = false
        body = {
            block()
            ran = true
        }
        kit.run()
        assertTrue(ran)
    }

    /** 独自の実行器として [process] を設定する。 */
    private fun onCommand(process: () -> Int) {
        vm.commandExecutor = McvmCommandExecutor { process() }
    }

    private fun protect(): Int = vm.executeCommandProtected("cmd", caller, PC, fixed = false)

    /** 保護される失敗を起こす。 */
    private fun fail(): Nothing = throw McvmCommandException("failed")

    /** 保護版が、既存の命令と同じ種類・メッセージ・発生位置の例外を送出することを確認する。 */
    private fun assertSameFailure() {
        val expected = failureOf { vm.executeCommandTranslated("cmd", caller, PC, fixed = false) }
        vm.originFunction = null
        vm.originPc = -1
        val actual = failureOf { protect() }
        kit.assertBuiltin(expected, BuiltinExceptionKind.COMMAND, "cmd")
        kit.assertBuiltin(actual, BuiltinExceptionKind.COMMAND, "cmd")
        assertEquals(expected.message, actual.message)
        assertSame(caller, actual.originFunction)
        assertEquals(PC, actual.originPc)
    }

    private fun failureOf(execute: () -> Unit): McvmRuntimeException =
        vm.toRuntimeException(assertFailsWith<VmThrow> { execute() }.exception)

    private fun assertProtection(expected: Boolean, vararg failures: Throwable) {
        for (failure in failures) assertEquals(expected, vm.isProtectedFailure(failure), "$failure (cause: ${failure.cause})")
    }

    private fun exceptionOf(vm: Mcvm) = vm.builtins.create(BuiltinExceptionKind.NATIVE_ERROR, "x")

    private fun runtimeException(vm: Mcvm?) = McvmRuntimeException("x", null, null, null, null, -1, vm = vm)

    private fun commandException(kind: CommandFailureKind, cause: Throwable? = null) =
        McvmCommandException.lightweight("command failure", cause, kind)

    private fun wrapped(cause: Throwable?) = commandException(CommandFailureKind.WRAPPED, cause)

    /** 8 種のスタックに、[value] を表す値を 1 つずつ積む。 */
    private fun pushAll(value: Int) {
        vm.pushInt(value)
        vm.pushLong(value.toLong())
        vm.pushString("$value")
        vm.pushObject(exceptionOf(vm))
        vm.pushIntArray(IntArray(value))
        vm.pushLongArray(LongArray(value))
        vm.pushStringArray(arrayOfNulls(value))
        vm.pushObjectArray(arrayOfNulls(value))
    }

    /** 8 種のスタックから 1 つずつ取り出し、[pushAll] に [value] を渡して積んだものであることを確認する。 */
    private fun assertStackTops(value: Int) {
        assertEquals(value, vm.popInt())
        assertEquals(value.toLong(), vm.popLong())
        assertEquals("$value", vm.popString())
        assertTrue(vm.popObject() != null)
        assertEquals(value, vm.popIntArray()?.size)
        assertEquals(value, vm.popLongArray()?.size)
        assertEquals(value, vm.popStringArray()?.size)
        assertEquals(value, vm.popObjectArray()?.size)
    }

    /** 8 種のスタックから 1 つずつ取り出し、0 または null であることを確認する。 */
    private fun assertPaddingOnTop() {
        assertEquals(0, vm.popInt())
        assertEquals(0L, vm.popLong())
        assertNull(vm.popString())
        assertNull(vm.popObject())
        assertNull(vm.popIntArray())
        assertNull(vm.popLongArray())
        assertNull(vm.popStringArray())
        assertNull(vm.popObjectArray())
    }

    /** テスト用のクラスの [signature] を呼ぶ命令を書き込む。 */
    private fun FrameImage.call(signature: String) {
        append(I.FUN)
        appendIndex(addClassPool("^test.Test"))
        appendIndex(addSignaturePool(signature))
    }

    private companion object {
        const val BODY = "body()"

        /** 命令の位置として渡す値。 */
        const val PC = 123
    }
}
