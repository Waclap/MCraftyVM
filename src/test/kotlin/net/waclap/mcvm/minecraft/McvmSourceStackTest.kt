// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.CommandFailureKind
import net.waclap.mcvm.interpreter.McvmCommandException
import net.waclap.mcvm.interpreter.McvmInstructionLimitException
import net.waclap.mcvm.interpreter.McvmRuntimeException

/**
 * 文脈スタックとコマンド実行器のコアの規則（要件 1.1–1.6, 2.6, 3.3–3.5, 5.5, 7.1）。
 *
 * 文字列を文脈とする偽の実行契約を使い、Minecraft を起動せずに実行する。
 */
class McvmSourceStackTest {
    /** 実行契約に渡された文脈とコマンドを記録し、[action] の結果を返す偽の実行契約。 */
    private class RecordingRunner(
        private val action: (String, String) -> Int = { _, _ -> 1 },
    ) : McvmSourceRunner<String> {
        val calls = mutableListOf<Pair<String, String>>()

        override fun run(source: String, command: String): Int {
            calls += source to command
            return action(source, command)
        }
    }

    /** 実行契約が [error] を投げるスタックを作り、文脈を 1 つ積んで返す。 */
    private fun stackThrowing(error: Throwable): McvmSourceStack<String> =
        McvmSourceStack<String>({ _, _ -> throw error }).apply { push("player") }

    // --- 積む・取り除く・参照 ---

    /** 空のスタックは数が 0 で、現在の文脈は無い（要件 1.4）。 */
    @Test
    fun `an empty stack has size zero and no current source`() {
        val stack = McvmSourceStack(RecordingRunner())

        assertEquals(0, stack.size)
        assertNull(stack.peek())
    }

    /** 積んだ文脈が一番上になり、取り除くと後に積んだものから順に返る（要件 1.1, 1.2, 1.4）。 */
    @Test
    fun `push and pop follow last-in first-out order`() {
        val stack = McvmSourceStack(RecordingRunner())

        stack.push("a")
        stack.push("b")
        assertEquals(2, stack.size)
        assertEquals("b", stack.peek())

        assertEquals("b", stack.pop())
        assertEquals(1, stack.size)
        assertEquals("a", stack.peek())

        assertEquals("a", stack.pop())
        assertEquals(0, stack.size)
        assertNull(stack.peek())
    }

    /** 複数積まれているときは最後に積んだ文脈で実行し、取り除くと下の文脈に戻る（要件 1.2, 1.3）。 */
    @Test
    fun `execute uses the topmost source and falls back after pop`() {
        val runner = RecordingRunner()
        val stack = McvmSourceStack(runner)

        stack.push("outer")
        stack.push("inner")
        stack.execute("say 1")
        stack.pop()
        stack.execute("say 2")

        assertEquals(listOf("inner" to "say 1", "outer" to "say 2"), runner.calls)
    }

    /** 実行契約の結果をそのまま返し、文脈スタックは変更しない。 */
    @Test
    fun `execute returns the runner result and leaves the stack unchanged`() {
        val stack = McvmSourceStack(RecordingRunner { _, _ -> 42 })
        stack.push("player")

        assertEquals(42, stack.execute("time query gametime"))
        assertEquals(1, stack.size)
        assertEquals("player", stack.peek())
    }

    /** 空で取り除くと対応の崩れを示す IllegalStateException になり、状態は変わらない（要件 1.5）。 */
    @Test
    fun `pop on an empty stack fails without changing state`() {
        val stack = McvmSourceStack(RecordingRunner())

        val error = assertFailsWith<IllegalStateException> { stack.pop() }

        assertEquals("popSource called without a matching pushSource", error.message)
        assertEquals(0, stack.size)
        assertNull(stack.peek())
        stack.push("a")
        assertEquals("a", stack.pop())
    }

    // --- withSource ---

    /** withSource は処理の間だけ文脈を積み、処理の結果を返す（要件 1.6）。 */
    @Test
    fun `withSource pushes during the block and returns its result`() {
        val runner = RecordingRunner()
        val stack = McvmSourceStack(runner)
        stack.push("outer")

        val result = stack.withSource("inner") {
            assertEquals(2, stack.size)
            stack.execute("say hi")
        }

        assertEquals(1, result)
        assertEquals(1, stack.size)
        assertEquals("outer", stack.peek())
        assertEquals(listOf("inner" to "say hi"), runner.calls)
    }

    /** withSource は処理が例外で終わっても文脈を取り除く（要件 1.6）。 */
    @Test
    fun `withSource pops even when the block throws`() {
        val stack = McvmSourceStack(RecordingRunner())

        assertFailsWith<IllegalArgumentException> {
            stack.withSource("inner") { throw IllegalArgumentException("boom") }
        }

        assertEquals(0, stack.size)
        assertNull(stack.peek())
    }

    // --- 文脈なし・正規化 ---

    /** 文脈が無いと実行契約を呼ばず、コマンド文字列入りのコマンド失敗になる（要件 3.3）。 */
    @Test
    fun `execute without a source fails with the command in the message`() {
        val runner = RecordingRunner()
        val stack = McvmSourceStack(runner)

        val error = assertFailsWith<McvmCommandException> { stack.execute("say hi") }

        assertEquals("no command source: say hi", error.message)
        assertEquals(emptyList(), runner.calls)
    }

    /** 先頭の `/` を 1 つだけ取り除いてから実行する（要件 2.6）。 */
    @Test
    fun `execute strips exactly one leading slash`() {
        val runner = RecordingRunner()
        val stack = McvmSourceStack(runner)
        stack.push("player")

        stack.execute("/say a")
        stack.execute("//x")
        stack.execute("say b")
        stack.execute("say /c")

        assertEquals(
            listOf("player" to "say a", "player" to "/x", "player" to "say b", "player" to "say /c"),
            runner.calls,
        )
    }

    // --- 例外の分類 ---

    /** 実行契約が投げたコマンド失敗はそのまま届く（要件 3.5 の対象外）。 */
    @Test
    fun `command exceptions pass through unchanged`() {
        val original = McvmCommandException("Unknown or incomplete command")

        val thrown = assertFailsWith<McvmCommandException> { stackThrowing(original).execute("foo") }

        assertSame(original, thrown)
    }

    /** 直接の execute が送出するコマンド失敗は、実行契約が軽量な例外を投げても常にスタックトレースを持つ。 */
    @Test
    fun `execute always throws command exceptions with a stack trace`() {
        val cause = IOException("disk error")
        val original = McvmCommandException.lightweight("No entity was found", cause)

        val thrown = assertFailsWith<McvmCommandException> { stackThrowing(original).execute("kill @e") }
        assertEquals("No entity was found", thrown.message)
        assertSame(cause, thrown.cause)
        assertTrue(thrown.stackTrace.isNotEmpty())

        val noSource = assertFailsWith<McvmCommandException> { McvmSourceStack(RecordingRunner()).execute("say hi") }
        assertEquals("no command source: say hi", noSource.message)
        assertTrue(noSource.stackTrace.isNotEmpty())

        val wrapped = assertFailsWith<McvmCommandException> { stackThrowing(IOException("x")).execute("save-all") }
        assertTrue(wrapped.stackTrace.isNotEmpty())
    }

    /** VM の命令からの実行は、同じ規則・同じメッセージで、スタックトレースを記録しない例外を送出する。 */
    @Test
    fun `executeFromVm reports failures without a stack trace`() {
        val noSource = assertFailsWith<McvmCommandException> {
            McvmSourceStack(RecordingRunner()).executeFromVm("say hi", fixed = false)
        }
        assertEquals("no command source: say hi", noSource.message)
        assertTrue(noSource.stackTrace.isEmpty())

        val cause = IOException("disk error")
        val wrapped = assertFailsWith<McvmCommandException> { stackThrowing(cause).executeFromVm("/save-all", fixed = false) }
        assertEquals("command failed: disk error: save-all", wrapped.message)
        assertSame(cause, wrapped.cause)
        assertTrue(wrapped.stackTrace.isEmpty())
    }

    /** VM の外へ出る例外は変換せずにそのまま届く（要件 3.4）。 */
    @Test
    fun `vm runtime exceptions pass through unchanged`() {
        val original = McvmRuntimeException("mcvm.lang.Exception: boom", null, null, null, null, -1)

        val thrown = assertFailsWith<McvmRuntimeException> { stackThrowing(original).execute("function a:b") }

        assertSame(original, thrown)
    }

    /** 命令数上限による打ち切りも変換せずにそのまま届く（要件 3.4, 5.5）。 */
    @Test
    fun `instruction limit exceptions pass through unchanged`() {
        val original = McvmInstructionLimitException(1000)

        val thrown = assertFailsWith<McvmRuntimeException> { stackThrowing(original).execute("function a:b") }

        assertSame(original, thrown)
    }

    /** 実行契約が投げた IllegalStateException は原因を保持したコマンド失敗に包まれる（要件 3.5）。 */
    @Test
    fun `illegal state exceptions are wrapped with the cause`() {
        val original = IllegalStateException("vm is not confirmed")

        val thrown = assertFailsWith<McvmCommandException> { stackThrowing(original).execute("/function a:b") }

        assertEquals("command failed: vm is not confirmed: function a:b", thrown.message)
        assertSame(original, thrown.cause)
    }

    /** Java の検査例外も原因を保持したコマンド失敗に包まれる（要件 3.5）。 */
    @Test
    fun `checked exceptions are wrapped with the cause`() {
        val original = IOException("disk error")

        val thrown = assertFailsWith<McvmCommandException> { stackThrowing(original).execute("save-all") }

        assertEquals("command failed: disk error: save-all", thrown.message)
        assertSame(original, thrown.cause)
    }

    /** メッセージの無い例外はクラス名をメッセージの代わりに使う（要件 3.5）。 */
    @Test
    fun `exceptions without a message use the class name`() {
        val original = IOException()

        val thrown = assertFailsWith<McvmCommandException> { stackThrowing(original).execute("save-all") }

        assertEquals("command failed: java.io.IOException: save-all", thrown.message)
        assertSame(original, thrown.cause)
    }

    /** JVM の Error は捕捉せずにそのまま届く。 */
    @Test
    fun `errors are not caught`() {
        val original = StackOverflowError("deep")

        val thrown = assertFailsWith<StackOverflowError> { stackThrowing(original).execute("say hi") }

        assertSame(original, thrown)
    }

    // --- 入れ子の上限 ---

    /** 既定の入れ子の上限は 32。 */
    @Test
    fun `the default nesting limit is 32`() {
        assertEquals(32, McvmSourceStack.MAX_COMMAND_NESTING)
    }

    /**
     * 実行契約の中から [execute][McvmSourceStack.execute] を再帰的に呼ぶスタックを作る。
     *
     * 実行契約は呼ばれるたびに [RecursiveFixture.runnerCalls] を増やし、その値が [RecursiveFixture.depth] 未満なら
     * 同じコマンドを再び実行して 1 を足した値を、そうでなければ 1 を返す。
     *
     * @param maxNesting 入れ子の上限。null なら既定のコンストラクター引数を使う。
     */
    private class RecursiveFixture(maxNesting: Int? = null) {
        var depth = 0
        var runnerCalls = 0
        private val runner = McvmSourceRunner<String> { _, command ->
            runnerCalls++
            if (runnerCalls < depth) recurse(command) + 1 else 1
        }
        val stack: McvmSourceStack<String> =
            if (maxNesting == null) McvmSourceStack(runner) else McvmSourceStack(runner, maxNesting)

        private fun recurse(command: String): Int = stack.execute(command)

        /** [depth] 段の再帰で実行し、結果を返す。 */
        fun executeNested(depth: Int): Int {
            this.depth = depth
            runnerCalls = 0
            return stack.execute("function a:loop")
        }
    }

    /** 上限 3 のスタックで 3 段までは成功する（要件 5.5）。 */
    @Test
    fun `nesting up to the limit succeeds`() {
        val fixture = RecursiveFixture(maxNesting = 3)
        fixture.stack.push("player")

        assertEquals(3, fixture.executeNested(3))
        assertEquals(3, fixture.runnerCalls)
    }

    /** 上限を超える 4 段目は実行契約を呼ばずにコマンド失敗になり、その後も深さが戻っている（要件 5.5）。 */
    @Test
    fun `nesting beyond the limit fails without calling the runner and restores the depth`() {
        val fixture = RecursiveFixture(maxNesting = 3)
        fixture.stack.push("player")

        val error = assertFailsWith<McvmCommandException> { fixture.executeNested(4) }

        assertEquals("command nesting too deep (3): function a:loop", error.message)
        assertEquals(3, fixture.runnerCalls)
        assertEquals(1, fixture.stack.size)

        // 例外で抜けた後も深さが 0 に戻っているので、再び上限まで入れ子にできる
        assertEquals(3, fixture.executeNested(3))
        assertEquals(1, fixture.executeNested(1))
    }

    /** 実行契約が例外を投げても深さは戻る（要件 5.5）。 */
    @Test
    fun `nesting depth is restored after a runner exception`() {
        var fail = true
        val stack = McvmSourceStack<String>(
            { _, _ -> if (fail) throw McvmInstructionLimitException(10) else 1 },
            1,
        )
        stack.push("player")

        repeat(3) { assertFailsWith<McvmInstructionLimitException> { stack.execute("say hi") } }
        fail = false

        assertEquals(1, stack.execute("say hi"))
    }

    /** 既定の上限では 32 段まで成功し、33 段目で失敗する（要件 5.5）。 */
    @Test
    fun `the default stack allows 32 levels and rejects the 33rd`() {
        val fixture = RecursiveFixture()
        fixture.stack.push("player")

        assertEquals(32, fixture.executeNested(32))
        val error = assertFailsWith<McvmCommandException> { fixture.executeNested(33) }
        assertEquals("command nesting too deep (32): function a:loop", error.message)
    }

    // --- 固定の文字列の実行（vm-command-parse-cache 要件 2.2, 2.3） ---

    /**
     * 固定コマンド用の実行 [runFixed][McvmSourceStack.runFixed] を上書きし、呼び出しを記録する偽の文脈スタック。
     *
     * @param runner 従来の実行契約。
     * @param maxNesting 入れ子の上限。
     * @param fixedAction 固定コマンド用の実行の結果を決める処理。
     */
    private class FixedRecordingStack(
        runner: McvmSourceRunner<String>,
        maxNesting: Int = McvmSourceStack.MAX_COMMAND_NESTING,
        private val fixedAction: (String, String) -> Int = { _, _ -> 2 },
    ) : McvmSourceStack<String>(runner, maxNesting) {
        val fixedCalls = mutableListOf<Pair<String, String>>()

        override fun runFixed(source: String, command: String): Int {
            fixedCalls += source to command
            return fixedAction(source, command)
        }
    }

    /** 固定の文字列は、一番上の文脈と `/` を取り除いたコマンドで runFixed に渡り、従来の実行契約は呼ばれない（要件 2.2）。 */
    @Test
    fun `executeFromVm with fixed calls runFixed with the normalized command and top source`() {
        val runner = RecordingRunner()
        val stack = FixedRecordingStack(runner)
        stack.push("outer")
        stack.push("top")

        assertEquals(2, stack.executeFromVm("/say a", fixed = true))
        assertEquals(2, stack.executeFromVm("say b", fixed = true))

        assertEquals(listOf("top" to "say a", "top" to "say b"), stack.fixedCalls)
        assertEquals(emptyList(), runner.calls)
        assertEquals(2, stack.size)
    }

    /** 固定でない文字列と公開の execute は、従来の実行契約だけを呼ぶ（要件 2.2）。 */
    @Test
    fun `non-fixed executeFromVm and public execute call only the runner`() {
        val runner = RecordingRunner()
        val stack = FixedRecordingStack(runner)
        stack.push("player")

        assertEquals(1, stack.executeFromVm("/say a", fixed = false))
        assertEquals(1, stack.execute("/say b"))

        assertEquals(listOf("player" to "say a", "player" to "say b"), runner.calls)
        assertEquals(emptyList(), stack.fixedCalls)
    }

    /** 上書きしない runFixed は従来の実行契約を呼ぶ（要件 2.3）。 */
    @Test
    fun `the default runFixed delegates to the runner`() {
        val runner = RecordingRunner { _, _ -> 9 }
        val stack = McvmSourceStack(runner)
        stack.push("player")

        assertEquals(9, stack.executeFromVm("/say a", fixed = true))
        assertEquals(9, stack.runFixed("player", "say b"))

        assertEquals(listOf("player" to "say a", "player" to "say b"), runner.calls)
    }

    /** 固定の文字列でも、文脈が無ければ runFixed を呼ばずに同じコマンド失敗になる（要件 2.2）。 */
    @Test
    fun `fixed execution without a source fails without calling runFixed`() {
        val stack = FixedRecordingStack(RecordingRunner())

        val error = assertFailsWith<McvmCommandException> { stack.executeFromVm("/say hi", fixed = true) }

        assertEquals("no command source: /say hi", error.message)
        assertEquals(emptyList(), stack.fixedCalls)
    }

    /** 固定の文字列でも、runFixed の例外は従来の実行契約と同じ規則で分類される（要件 2.2）。 */
    @Test
    fun `fixed execution classifies exceptions like the runner`() {
        val cause = IOException("disk error")
        val wrapping = FixedRecordingStack(RecordingRunner(), fixedAction = { _, _ -> throw cause })
        wrapping.push("player")
        val wrapped = assertFailsWith<McvmCommandException> { wrapping.executeFromVm("/save-all", fixed = true) }
        assertEquals("command failed: disk error: save-all", wrapped.message)
        assertSame(cause, wrapped.cause)

        val original = McvmCommandException("Unknown or incomplete command")
        val passing = FixedRecordingStack(RecordingRunner(), fixedAction = { _, _ -> throw original })
        passing.push("player")
        assertSame(original, assertFailsWith<McvmCommandException> { passing.executeFromVm("foo", fixed = true) })

        val limit = McvmInstructionLimitException(10)
        val limited = FixedRecordingStack(RecordingRunner(), fixedAction = { _, _ -> throw limit })
        limited.push("player")
        assertSame(limit, assertFailsWith<McvmRuntimeException> { limited.executeFromVm("foo", fixed = true) })
    }

    /** 固定の文字列でも入れ子の上限は同じに働き、例外で抜けた後も深さが戻る（要件 2.2）。 */
    @Test
    fun `fixed execution enforces the nesting limit`() {
        lateinit var stack: FixedRecordingStack
        var depth = 0
        stack = FixedRecordingStack(RecordingRunner(), maxNesting = 2, fixedAction = { _, command ->
            depth++
            stack.executeFromVm(command, fixed = true) + 1
        })
        stack.push("player")

        val error = assertFailsWith<McvmCommandException> { stack.executeFromVm("function a:loop", fixed = true) }

        assertEquals("command nesting too deep (2): function a:loop", error.message)
        assertEquals(2, depth)
        assertEquals(1, stack.size)
        // 深さが 0 に戻っているので、従来の実行もできる
        assertEquals(1, stack.executeFromVm("say hi", fixed = false))
    }

    // --- 失敗の内部の区別 ---

    /** [executeFromVm][McvmSourceStack.executeFromVm] が送出したコマンド失敗を返す。 */
    private fun McvmSourceStack<String>.failureFromVm(command: String, fixed: Boolean): McvmCommandException =
        assertFailsWith<McvmCommandException> { executeFromVm(command, fixed) }

    /** 文脈が無いときの失敗は、固定かどうかによらず「実行前に拒否」になる。 */
    @Test
    fun `a missing source is reported as rejected`() {
        for (fixed in listOf(false, true)) {
            val error = McvmSourceStack(RecordingRunner()).failureFromVm("/say hi", fixed)

            assertEquals("no command source: /say hi", error.message)
            assertEquals(CommandFailureKind.REJECTED, error.kind)
        }
    }

    /** 入れ子の超過は、固定かどうかによらず「実行前に拒否」になる。 */
    @Test
    fun `exceeding the nesting limit is reported as rejected`() {
        for (fixed in listOf(false, true)) {
            val runner = RecordingRunner()
            val stack = McvmSourceStack(runner, maxNesting = 0).apply { push("player") }

            val error = stack.failureFromVm("/say hi", fixed)

            assertEquals("command nesting too deep (0): say hi", error.message)
            assertEquals(CommandFailureKind.REJECTED, error.kind)
            assertEquals(emptyList(), runner.calls)
        }
    }

    /** 処理から出た例外を包んだ失敗は「包んだもの」になり、元の例外を原因に持つ。 */
    @Test
    fun `a wrapped exception is reported as wrapped with the original cause`() {
        for (fixed in listOf(false, true)) {
            val original = IOException("disk error")

            val error = stackThrowing(original).failureFromVm("save-all", fixed)

            assertEquals("command failed: disk error: save-all", error.message)
            assertEquals(CommandFailureKind.WRAPPED, error.kind)
            assertSame(original, error.cause)
        }
    }

    /** 実行契約が付けた区別は変えず、同じ例外のまま届ける。 */
    @Test
    fun `the kind given by the runner is kept`() {
        for (fixed in listOf(false, true)) {
            for (kind in CommandFailureKind.entries) {
                val original = McvmCommandException.lightweight("failure", IOException("x"), kind)

                val error = stackThrowing(original).failureFromVm("foo", fixed)

                assertSame(original, error)
                assertEquals(kind, error.kind)
            }
        }
    }

    /** 公開の execute が送出する失敗では、区別が既定値に戻り、メッセージと原因は残る。 */
    @Test
    fun `public execute resets the kind to failed`() {
        val noSource = assertFailsWith<McvmCommandException> { McvmSourceStack(RecordingRunner()).execute("say hi") }
        assertEquals("no command source: say hi", noSource.message)
        assertEquals(CommandFailureKind.FAILED, noSource.kind)

        val tooDeep = assertFailsWith<McvmCommandException> {
            McvmSourceStack(RecordingRunner(), maxNesting = 0).apply { push("player") }.execute("say hi")
        }
        assertEquals("command nesting too deep (0): say hi", tooDeep.message)
        assertEquals(CommandFailureKind.FAILED, tooDeep.kind)

        val original = IOException("disk error")
        val wrapped = assertFailsWith<McvmCommandException> { stackThrowing(original).execute("save-all") }
        assertEquals("command failed: disk error: save-all", wrapped.message)
        assertSame(original, wrapped.cause)
        assertEquals(CommandFailureKind.FAILED, wrapped.kind)

        val rejected = McvmCommandException.lightweight("unknown command: foo", kind = CommandFailureKind.REJECTED)
        val parseFailure = assertFailsWith<McvmCommandException> { stackThrowing(rejected).execute("foo") }
        assertEquals("unknown command: foo", parseFailure.message)
        assertEquals(CommandFailureKind.FAILED, parseFailure.kind)
    }

    /** コマンドの処理が公開の execute から受け取った拒否は、外側のコマンドにとっては既定値の失敗のまま届く。 */
    @Test
    fun `a rejection from a nested public execute reaches the outer command as failed`() {
        lateinit var stack: McvmSourceStack<String>
        stack = McvmSourceStack({ _, command -> stack.execute(command) }, maxNesting = 1)
        stack.push("player")

        val error = stack.failureFromVm("function a:loop", fixed = false)

        assertEquals("command nesting too deep (1): function a:loop", error.message)
        assertEquals(CommandFailureKind.FAILED, error.kind)
    }

    /** 修飾の展開の失敗には区別を付けず、既定値のままにする。 */
    @Test
    fun `expansion failures keep the default kind`() {
        val noSource = assertFailsWith<McvmCommandException> {
            McvmSourceStack(RecordingRunner()).expandFromVm("as @a", fixed = false)
        }
        assertEquals("no command source: as @a", noSource.message)
        assertEquals(CommandFailureKind.FAILED, noSource.kind)

        val original = IOException("disk error")
        val expanding = object : McvmSourceStack<String>(RecordingRunner()) {
            override fun expandSource(source: String, modifiers: String, fixed: Boolean): List<String> = throw original
        }
        expanding.push("player")
        val wrapped = assertFailsWith<McvmCommandException> { expanding.expandFromVm("as @a", fixed = false) }
        assertEquals("command failed: disk error: as @a", wrapped.message)
        assertSame(original, wrapped.cause)
        assertEquals(CommandFailureKind.FAILED, wrapped.kind)
    }
}
