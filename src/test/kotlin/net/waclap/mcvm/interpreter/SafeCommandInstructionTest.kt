// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmConfig
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmPhaseException
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 失敗を保護するコマンド命令（`srun` / `seval` / `srund` / `sevald` / `srunall`）のテスト。
 *
 * 保護するかどうかの判定と状態の復元の詳細は [CommandProtectionTest] で確かめる。ここでは、命令としての動作と、
 * 対応する既存の命令（先頭の `s` を除いた命令）との一致を確かめる。
 */
class SafeCommandInstructionTest {

    /** 保護版の命令 [op] と、対応する既存の命令 [plain]。 */
    private enum class SafeCommand(val op: Int, val plain: Int) {
        RUN(I.SRUN, I.RUN),
        EVAL(I.SEVAL, I.EVAL),
        RUND(I.SRUND, I.RUND),
        EVALD(I.SEVALD, I.EVALD),
        RUNALL(I.SRUNALL, I.RUNALL);

        /** コマンドを String スタックから取り出す命令なら true。 */
        val dynamic get() = this == RUN || this == EVAL

        /** 結果を Int スタックに積む命令なら true。 */
        val pushes get() = this == EVAL || this == EVALD

        /** この命令で実行するコマンド。`srunall` だけが複数を実行する。 */
        val commands get() = if (this == RUNALL) listOf("c1", "c2", "c3") else listOf("c1")
    }

    /** [pair] のコマンドを命令 [op] で実行するコードを書き込む。 */
    private fun FrameImage.command(pair: SafeCommand, op: Int) {
        when {
            pair.dynamic -> {
                append(I.STRING); appendIndex(addStringPool("c1"))
                append(op)
            }
            pair == SafeCommand.RUNALL -> {
                addCommandArray("unused")
                append(op); appendIndex(addCommandArray(*pair.commands.toTypedArray()))
            }
            else -> {
                addStringPool("unused")
                append(op); appendIndex(addStringPool("c1"))
            }
        }
    }

    /** [pair] のコマンドを命令 [op] で実行して戻る関数を持つ、確定済みのキット。 */
    private fun commandKit(pair: SafeCommand, op: Int = pair.op): BytecodeTestKit = BytecodeTestKit().apply {
        function { command(pair, op); append(I.RET) }
        confirm()
    }

    /** 1 命令だけを、オペランドの準備 [before] の後に実行する関数を持つ、確定済みのキット。実行器は設定しない。 */
    private fun rawKit(op: Int, index: Int? = null, before: FrameImage.() -> Unit = {}): BytecodeTestKit =
        BytecodeTestKit().apply {
            function {
                before()
                append(op)
                index?.let { appendIndex(it) }
                append(I.RET)
            }
            confirm()
        }

    /** 2 つのキットの失敗が、同じクラス・メッセージ・発生位置の例外になることを確かめ、保護版の例外を返す。 */
    private fun assertSameFailure(plain: BytecodeTestKit, safe: BytecodeTestKit): McvmRuntimeException {
        val expected = plain.runFailing()
        val actual = safe.runFailing()
        assertEquals(expected.exceptionClassName, actual.exceptionClassName)
        assertEquals(expected.exceptionMessage, actual.exceptionMessage)
        assertEquals(expected.originPc, actual.originPc)
        safe.assertDepths()
        return actual
    }

    // --- 成功 ---

    @Test
    fun `successful commands behave like the existing instructions`() {
        for (pair in SafeCommand.entries) {
            val results = listOf(pair.plain, pair.op).map { op ->
                val kit = commandKit(pair, op)
                val executor = RecordingCommandExecutor(42, 43, 44)
                kit.vm.commandExecutor = executor
                kit.run()
                val ints = kit.popInts()
                kit.assertDepths()
                Triple(executor.commands.toList(), ints, kit.vm.instructionCount)
            }
            assertEquals(pair.commands, results[1].first, "$pair")
            assertEquals(if (pair.pushes) listOf(42) else emptyList(), results[1].second, "$pair")
            assertEquals(results[0], results[1], "$pair")
        }
    }

    @Test
    fun `srunall with an empty command array executes nothing`() {
        val kit = rawKit(I.SRUNALL, 0) { addCommandArray() }
        val executor = RecordingCommandExecutor()
        kit.vm.commandExecutor = executor
        kit.run()
        assertTrue(executor.commands.isEmpty())
        kit.assertDepths()
    }

    @Test
    fun `fixed commands and popped commands are distinguished on the route`() {
        for (pair in SafeCommand.entries) {
            val kit = commandKit(pair)
            val calls = ArrayList<Pair<String, Boolean>>()
            kit.vm.installCommandExecutor({ error("the route must be used") }, { command, fixed ->
                calls += command to fixed
                7
            })
            kit.run()
            assertEquals(pair.commands.map { it to !pair.dynamic }, calls, "$pair")
            assertEquals(if (pair.pushes) listOf(7) else emptyList(), kit.popInts(), "$pair")
        }
    }

    // --- 保護する失敗 ---

    @Test
    fun `protected failures continue with the next instruction`() {
        for (pair in SafeCommand.entries) {
            val kit = BytecodeTestKit()
            kit.function {
                append(I.PUSH_1, 8)
                command(pair, pair.op)
                append(I.PUSH_1, 9, I.RET)
            }
            val executed = ArrayList<String>()
            kit.vm.commandExecutor = McvmCommandExecutor {
                executed += it
                throw McvmCommandException("no target")
            }
            kit.run()
            assertEquals(pair.commands, executed, "$pair")
            assertEquals(if (pair.pushes) listOf(8, 0, 9) else listOf(8, 9), kit.popInts(), "$pair")
            kit.assertDepths()
            assertNull(kit.vm.originFunction, "$pair")
        }
    }

    @Test
    fun `a custom executor failure is protected whatever its cause is`() {
        val failures = listOf(
            McvmCommandException("unknown command"),
            McvmCommandException("wrapped", McvmPhaseException("late registration")),
            McvmCommandException("wrapped", StackOverflowError()),
        )
        for (pair in SafeCommand.entries) for (failure in failures) {
            val kit = commandKit(pair)
            kit.vm.commandExecutor = McvmCommandExecutor { throw failure }
            kit.run()
            assertEquals(if (pair.pushes) listOf(0) else emptyList(), kit.popInts(), "$pair: $failure")
            kit.assertDepths()
        }
    }

    @Test
    fun `each instruction counts as one whether the commands fail or not`() {
        for (pair in SafeCommand.entries) for (fails in listOf(false, true)) {
            val kit = commandKit(pair)
            kit.vm.commandExecutor = McvmCommandExecutor { if (fails) throw McvmCommandException("failed") else 1 }
            kit.run()
            // 保護版の命令と ret。取り出す命令では、文字列を積む命令も数える
            assertEquals(if (pair.dynamic) 3 else 2, kit.vm.instructionCount, "$pair, fails=$fails")
        }
    }

    @Test
    fun `srunall keeps what the successful commands left`() {
        val kit = commandKit(SafeCommand.RUNALL)
        kit.vm.commandExecutor = McvmCommandExecutor {
            kit.vm.pushInt(it.removePrefix("c").toInt())
            if (it == "c2") throw McvmCommandException("failed")
            0
        }
        kit.run()
        assertEquals(listOf(1, 3), kit.popInts())
    }

    // --- 保護しない失敗 ---

    @Test
    fun `unprotected failures are the same as the existing instructions`() {
        val failures = listOf(
            McvmCommandException.lightweight("unknown command", kind = CommandFailureKind.REJECTED),
            McvmPhaseException("late registration"),
        )
        for (pair in SafeCommand.entries) for (failure in failures) {
            val kits = listOf(pair.plain, pair.op).map { op ->
                commandKit(pair, op).apply { vm.installCommandExecutor({ 0 }, { _, _ -> throw failure }) }
            }
            val e = assertSameFailure(kits[0], kits[1])
            kits[1].assertBuiltin(e, BuiltinExceptionKind.COMMAND, "c1", failure.message.orEmpty())
        }
    }

    @Test
    fun `a missing executor is the same failure as the existing instructions`() {
        for (pair in SafeCommand.entries) {
            val safe = commandKit(pair)
            val e = assertSameFailure(commandKit(pair, pair.plain), safe)
            safe.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "no command executor")
        }
    }

    @Test
    fun `a null command is the same failure as the existing instructions`() {
        for (pair in SafeCommand.entries.filter { it.dynamic }) {
            val executor = RecordingCommandExecutor()
            val kits = listOf(pair.plain, pair.op).map { op ->
                rawKit(op) { append(I.NULL_T) }.apply { vm.commandExecutor = executor }
            }
            val e = assertSameFailure(kits[0], kits[1])
            kits[1].assertBuiltin(e, BuiltinExceptionKind.NULL_POINTER)
            assertTrue(executor.commands.isEmpty())
        }
    }

    @Test
    fun `an index out of range is the same failure as the existing instructions`() {
        for (pair in SafeCommand.entries.filterNot { it.dynamic }) {
            val executor = RecordingCommandExecutor()
            val kits = listOf(pair.plain, pair.op).map { op ->
                rawKit(op, 1) { addStringPool("only"); addCommandArray("only") }.apply { vm.commandExecutor = executor }
            }
            val e = assertSameFailure(kits[0], kits[1])
            kits[1].assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "index 1 out of range for size 1")
            assertTrue(executor.commands.isEmpty())
        }
    }

    @Test
    fun `srunall stops at an unprotected failure`() {
        val kit = commandKit(SafeCommand.RUNALL)
        val failures = listOf(
            McvmCommandException.lightweight("unknown command", kind = CommandFailureKind.REJECTED),
            McvmInstructionLimitException(10, kit.vm),
            StackOverflowError(),
        )
        for (failure in failures) {
            val executed = ArrayList<String>()
            kit.vm.installCommandExecutor({ 0 }, { command, _ ->
                executed += command
                if (command == "c2") throw failure else 0
            })
            val thrown = assertFailsWith<Throwable> { kit.run() }
            if (failure is McvmCommandException) {
                assertEquals(kit.vm.builtins[BuiltinExceptionKind.COMMAND].name, (thrown as? McvmRuntimeException)?.exceptionClassName)
            } else {
                assertSame(failure, thrown)
            }
            assertEquals(listOf("c1", "c2"), executed, "$failure")
            kit.assertDepths()
        }
    }

    @Test
    fun `pushing the result of a protected failure onto a full stack overflows like eval`() {
        for (pair in SafeCommand.entries.filter { it.pushes }) {
            val kit = BytecodeTestKit(Mcvm(McvmConfig(intStackSize = 1)))
            kit.function {
                append(I.PUSH_1, 1)
                command(pair, pair.op)
                append(I.RET)
            }
            kit.vm.commandExecutor = McvmCommandExecutor { throw McvmCommandException("failed") }
            kit.assertBuiltin(kit.runFailing(), BuiltinExceptionKind.STACK_OVERFLOW)
        }
    }

    // --- 例外テーブルでの捕捉 ---

    /** [body] を `try` の範囲で実行し、捕捉した例外を Object スタックに残して戻る関数を、[kit] で実行して例外を確かめる。 */
    private fun assertCaught(kind: BuiltinExceptionKind, kit: BytecodeTestKit = BytecodeTestKit(), body: FrameImage.() -> Unit) {
        kit.function {
            val start = createAnchor()
            val end = createAnchor()
            val handler = createAnchor()
            val entry = addExceptionHandler(start, end, handler)
            append(I.TRY); appendIndex(entry)
            placeAnchor(start)
            body()
            placeAnchor(end)
            append(I.RET)
            placeAnchor(handler)
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(kind.className), kit.popObjects().map { it?.mcvmClass?.name })
        kit.assertDepths()
    }

    @Test
    fun `failures of the safe instructions are caught by the exception table`() {
        for (pair in SafeCommand.entries) {
            assertCaught(BuiltinExceptionKind.COMMAND) { command(pair, pair.op) } // 実行器なし
            val rejecting = BytecodeTestKit().apply {
                vm.installCommandExecutor({ 0 }, { _, _ ->
                    throw McvmCommandException.lightweight("unknown command", kind = CommandFailureKind.REJECTED)
                })
            }
            assertCaught(BuiltinExceptionKind.COMMAND, rejecting) { command(pair, pair.op) }
            if (pair.dynamic) {
                assertCaught(BuiltinExceptionKind.NULL_POINTER) { append(I.NULL_T, pair.op) }
            } else {
                assertCaught(BuiltinExceptionKind.INVALID_CODE) { append(pair.op); appendIndex(5) }
            }
        }
    }
}
