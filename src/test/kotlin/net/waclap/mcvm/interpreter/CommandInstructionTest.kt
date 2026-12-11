// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/** コマンド実行命令と Kotlin からのコマンド実行（要件 13.2–13.9, 18.8, 18.12）のテスト。 */
class CommandInstructionTest {

    private val kit = BytecodeTestKit()
    private val vm get() = kit.vm

    /** `run` / `eval` を 1 命令 + `ret` の関数として登録する。 */
    private fun stackCommand(op: Int, signature: String = "${McvmInstructionSet.nameOf(op)}(T)"): FrameImage =
        kit.function(signature) { append(op, I.RET) }

    /** `rund` / `evald` / `runall` を `$0` = [index] の 1 命令 + `ret` の関数として登録する。 */
    private fun indexedCommand(op: Int, index: Int, signature: String = TEST, pools: FrameImage.() -> Unit): FrameImage =
        kit.function(signature) {
            pools()
            append(op)
            appendIndex(index)
            append(I.RET)
        }

    // --- 実行される文字列・順序・戻り値（要件 13.3–13.5） ---

    @Test
    fun `run executes the popped string and discards the result`() {
        stackCommand(I.RUN)
        val executor = RecordingCommandExecutor(42)
        vm.commandExecutor = executor
        kit.run("run(T)") { string("say hi") }
        assertEquals(listOf("say hi"), executor.commands)
        kit.assertDepths()
    }

    @Test
    fun `eval executes the popped string and pushes the result`() {
        stackCommand(I.EVAL)
        val executor = RecordingCommandExecutor(42)
        vm.commandExecutor = executor
        kit.run("eval(T)") { string("time query gametime") }
        assertEquals(listOf("time query gametime"), executor.commands)
        kit.assertDepths(int = 1)
        assertEquals(listOf(42), kit.popInts())
    }

    @Test
    fun `rund executes the string pool entry and discards the result`() {
        indexedCommand(I.RUND, 1) { addStringPools("a", "say pool") }
        val executor = RecordingCommandExecutor(7)
        vm.commandExecutor = executor
        kit.run()
        assertEquals(listOf("say pool"), executor.commands)
        kit.assertDepths()
    }

    @Test
    fun `evald executes the string pool entry and pushes the result`() {
        indexedCommand(I.EVALD, 0) { addStringPools("data get x", "b") }
        val executor = RecordingCommandExecutor(-3)
        vm.commandExecutor = executor
        kit.run()
        assertEquals(listOf("data get x"), executor.commands)
        assertEquals(listOf(-3), kit.popInts())
        kit.assertDepths()
    }

    @Test
    fun `eval results are pushed in execution order`() {
        kit.function("evals()") {
            addStringPools("first", "second")
            append(I.EVALD); appendIndex(0)
            append(I.EVALD); appendIndex(1)
            append(I.RET)
        }
        val executor = RecordingCommandExecutor(10, 20)
        vm.commandExecutor = executor
        kit.run("evals()")
        assertEquals(listOf("first", "second"), executor.commands)
        assertEquals(listOf(10, 20), kit.popInts())
    }

    @Test
    fun `runall executes the command array in order as one instruction`() {
        indexedCommand(I.RUNALL, 1) {
            addCommandArray("x")
            addCommandArray("c1", "c2", "c3")
        }
        val executor = RecordingCommandExecutor(1, 2, 3)
        vm.commandExecutor = executor
        kit.run()
        assertEquals(listOf("c1", "c2", "c3"), executor.commands)
        kit.assertDepths()
        assertEquals(2, vm.instructionCount) // runall と ret
    }

    @Test
    fun `runall with an empty command array executes nothing`() {
        indexedCommand(I.RUNALL, 0) { addCommandArray() }
        val executor = RecordingCommandExecutor()
        vm.commandExecutor = executor
        kit.run()
        assertTrue(executor.commands.isEmpty())
        kit.assertDepths()
    }

    // --- 固定の文字列かどうかの受け渡し（vm-command-parse-cache 要件 1.2, 2.1, 2.3） ---

    /** 経路に渡された `(コマンド, 固定かどうか)` を記録する偽の経路。 */
    private class RecordingRoute : VmCommandRoute {
        val calls = ArrayList<Pair<String, Boolean>>()

        override fun execute(command: String, fixed: Boolean): Int {
            calls += command to fixed
            return calls.size
        }
    }

    /** `run` / `eval` / `rund` / `evald` / `runall` の関数を登録して確定する。 */
    private fun registerAllCommandInstructions() {
        stackCommand(I.RUN)
        stackCommand(I.EVAL)
        indexedCommand(I.RUND, 0, "rund()") { addStringPool("say rund") }
        indexedCommand(I.EVALD, 0, "evald()") { addStringPool("data get evald") }
        indexedCommand(I.RUNALL, 0, "runall()") { addCommandArray("all1", "all2") }
        kit.confirm()
    }

    @Test
    fun `rund evald and runall pass fixed true while run eval and kotlin run pass fixed false`() {
        registerAllCommandInstructions()
        val executor = RecordingCommandExecutor()
        val route = RecordingRoute()
        vm.installCommandExecutor(executor, route)

        kit.run("run(T)") { string("say run") }
        kit.run("eval(T)") { string("data get eval") }
        kit.run("rund()")
        kit.run("evald()")
        kit.run("runall()")
        vm.run("say kotlin")

        assertEquals(
            listOf(
                "say run" to false,
                "data get eval" to false,
                "say rund" to true,
                "data get evald" to true,
                "all1" to true,
                "all2" to true,
                "say kotlin" to false,
            ),
            route.calls,
        )
        assertEquals(listOf(2, 4), kit.popInts()) // eval と evald の結果は経路の戻り値
        assertTrue(executor.commands.isEmpty(), "経路があれば公開の実行契約は呼ばない")
    }

    @Test
    fun `without a route only the public executor is called for every instruction`() {
        registerAllCommandInstructions()
        val executor = RecordingCommandExecutor()
        vm.commandExecutor = executor
        assertNull(vm.commandFromVm)

        kit.run("run(T)") { string("say run") }
        kit.run("eval(T)") { string("data get eval") }
        kit.run("rund()")
        kit.run("evald()")
        kit.run("runall()")
        vm.run("say kotlin")

        assertEquals(
            listOf("say run", "data get eval", "say rund", "data get evald", "all1", "all2", "say kotlin"),
            executor.commands,
        )
    }

    @Test
    fun `setting the public executor again releases the route`() {
        registerAllCommandInstructions()
        val route = RecordingRoute()
        vm.installCommandExecutor(RecordingCommandExecutor(), route)
        val executor = RecordingCommandExecutor()
        vm.commandExecutor = executor

        kit.run("rund()")

        assertNull(vm.commandFromVm)
        assertTrue(route.calls.isEmpty())
        assertEquals(listOf("say rund"), executor.commands)
    }

    // --- 実行器の設定・解除（要件 13.2, 13.6） ---

    @Test
    fun `executor can be set and cleared per vm`() {
        stackCommand(I.EVAL)
        val other = BytecodeTestKit()
        other.confirm()
        val executor = RecordingCommandExecutor(5)
        vm.commandExecutor = executor
        assertSame(executor, vm.commandExecutor)
        assertNull(other.vm.commandExecutor)
        kit.run("eval(T)") { string("a") }
        assertEquals(listOf(5), kit.popInts())

        vm.commandExecutor = null
        val e = kit.runFailing("eval(T)") { string("b") }
        kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "no command executor")
        assertEquals(listOf("a"), executor.commands)
    }

    @Test
    fun `every command instruction fails with COMMAND without an executor`() {
        stackCommand(I.RUN)
        stackCommand(I.EVAL)
        indexedCommand(I.RUND, 0, "rund()") { addStringPool("r") }
        indexedCommand(I.EVALD, 0, "evald()") { addStringPool("e") }
        indexedCommand(I.RUNALL, 0, "runall()") { addCommandArray("a", "b") }
        kit.confirm()
        for ((signature, arg) in listOf("run(T)" to "x", "eval(T)" to "y")) {
            val e = kit.runFailing(signature) { string(arg) }
            kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "no command executor", arg)
            kit.assertDepths()
        }
        for (signature in listOf("rund()", "evald()", "runall()")) {
            val e = kit.runFailing(signature)
            kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "no command executor")
            assertEquals(0, e.originPc)
            kit.assertDepths()
        }
    }

    // --- 失敗（要件 13.7, 18.12） ---

    @Test
    fun `executor failure becomes COMMAND with its message`() {
        kit.function {
            append(I.PUSH_1, 9)
            append(I.RUN)
            append(I.RET)
        }
        vm.commandExecutor = McvmCommandExecutor { throw McvmCommandException("unknown command: $it") }
        val e = kit.runFailing { string("bad") }
        kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "unknown command: bad")
        assertEquals(2, e.originPc)
        assertEquals(kit.testClass.name, e.originFunction?.owner?.name)
        kit.assertDepths()
    }

    @Test
    fun `other executor exceptions become COMMAND`() {
        stackCommand(I.EVAL)
        vm.commandExecutor = McvmCommandExecutor { throw IllegalArgumentException("broken") }
        val e = kit.runFailing("eval(T)") { string("x") }
        kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "broken")
    }

    @Test
    fun `runall stops at the first failure and skips the rest`() {
        indexedCommand(I.RUNALL, 0) { addCommandArray("ok1", "fail", "never") }
        val executed = ArrayList<String>()
        vm.commandExecutor = McvmCommandExecutor { command ->
            executed += command
            if (command == "fail") throw McvmCommandException("failed here")
            0
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "failed here")
        assertEquals(listOf("ok1", "fail"), executed)
        kit.assertDepths()
    }

    @Test
    fun `executor registering a class after confirm fails with COMMAND and changes nothing`() {
        stackCommand(I.RUN)
        kit.confirm()
        val classCount = vm.classes.size
        vm.commandExecutor = McvmCommandExecutor {
            vm.createClass("late.Registered", memberSize = 0, fieldSize = 0)
            0
        }
        val e = kit.runFailing("run(T)") { string("register") }
        kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "register")
        assertEquals(classCount, vm.classes.size)
        assertFalse(vm.classes.any { it.name == "late.Registered" })
    }

    // --- null のコマンド（要件 13.8） ---

    @Test
    fun `null command for run and eval is NULL_POINTER without executing`() {
        stackCommand(I.RUN)
        stackCommand(I.EVAL)
        val executor = RecordingCommandExecutor(1)
        vm.commandExecutor = executor
        for (signature in listOf("run(T)", "eval(T)")) {
            val e = kit.runFailing(signature) { string(null) }
            kit.assertBuiltin(e, BuiltinExceptionKind.NULL_POINTER)
            kit.assertDepths()
        }
        assertTrue(executor.commands.isEmpty())
    }

    // --- 範囲外の番号（要件 2.4） ---

    @Test
    fun `out of range pool index is INVALID_CODE without executing`() {
        indexedCommand(I.RUND, 1, "rund()") { addStringPool("only") }
        indexedCommand(I.EVALD, 0, "evald()") {}
        indexedCommand(I.RUNALL, 1, "runall()") { addCommandArray("only") }
        val executor = RecordingCommandExecutor()
        vm.commandExecutor = executor
        kit.confirm()
        for ((signature, pool) in listOf("rund()" to "string pool", "evald()" to "string pool", "runall()" to "command array")) {
            val e = kit.runFailing(signature)
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, pool)
            kit.assertDepths()
        }
        assertTrue(executor.commands.isEmpty())
    }

    // --- 実行器からの再入 ---

    @Test
    fun `executor can reenter the same vm`() {
        kit.function("inner()") { append(I.PUSH_1, 5, I.RET) }
        stackCommand(I.EVAL)
        vm.commandExecutor = McvmCommandExecutor {
            kit.testClass("inner()")
            vm.popInt() + 1
        }
        kit.run("eval(T)") { string("reenter") }
        assertEquals(listOf(6), kit.popInts())
        kit.assertDepths()
    }

    // --- Kotlin からのコマンド実行（要件 13.9, 18.8） ---

    @Test
    fun `kotlin run before confirm is rejected without calling the executor`() {
        val executor = RecordingCommandExecutor(1)
        vm.commandExecutor = executor
        val before = vm.depths()
        // McvmRuntimeException ではなく IllegalStateException（API の誤用）であること
        assertFailsWith<IllegalStateException> { vm.run("say early") }
        assertTrue(executor.commands.isEmpty())
        assertEquals(before, vm.depths())
        assertEquals(0, vm.instructionCount)
        assertFalse(vm.isConfirmed)
    }

    @Test
    fun `kotlin run before confirm is rejected even without an executor`() {
        assertFailsWith<IllegalStateException> { vm.run("say early") }
    }

    @Test
    fun `kotlin run after confirm returns the executor result`() {
        kit.confirm()
        val executor = RecordingCommandExecutor(11, 22)
        vm.commandExecutor = executor
        assertEquals(11, vm.run("first"))
        assertEquals(22, vm.run("second"))
        assertEquals(listOf("first", "second"), executor.commands)
        kit.assertDepths()
        assertFalse(vm.isExecuting)
    }

    @Test
    fun `kotlin run failure becomes McvmRuntimeException`() {
        kit.confirm()
        vm.commandExecutor = McvmCommandExecutor { throw McvmCommandException("no such player") }
        val e = assertFailsWith<McvmRuntimeException> { vm.run("kill nobody") }
        kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "no such player")
        assertNull(e.originFunction)
        assertEquals(-1, e.originPc)
    }

    @Test
    fun `kotlin run without executor becomes McvmRuntimeException`() {
        kit.confirm()
        val e = assertFailsWith<McvmRuntimeException> { vm.run("say") }
        kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "no command executor")
    }

    @Test
    fun `kotlin run inside a native function is translated back to the original exception`() {
        kit.native("nat()") { model ->
            (model as? Mcvm)?.run("fail") ?: error("not Mcvm")
        }
        vm.commandExecutor = McvmCommandExecutor { throw McvmCommandException("inner failure") }
        kit.confirm()
        val e = kit.runFailing("nat()")
        kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "inner failure")
    }

    private companion object {
        const val TEST = BytecodeTestKit.TEST
    }
}
