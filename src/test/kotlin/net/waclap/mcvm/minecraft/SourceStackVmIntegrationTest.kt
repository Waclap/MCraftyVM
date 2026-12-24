// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertIsNot
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.BuiltinExceptionKind
import net.waclap.mcvm.interpreter.BytecodeTestKit
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmCommandException
import net.waclap.mcvm.interpreter.McvmInstructionLimitException
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * VM と文脈スタックを組み合わせた統合テスト（要件 1.10, 2.9, 3.3–3.6, 5.3–5.6）。
 * 修飾の展開と反復の命令（vm-source-instructions）も、展開を上書きした文脈スタックで確認する。
 *
 * 文字列を文脈とする偽の実行契約を持つ [McvmSourceStack] を VM の実行器に設定し、Minecraft を起動せずに
 * コマンド実行命令・Kotlin の `run`・再入・確定前の呼び出し・別の VM の呼び出しを確認する。
 * 各テストはクラスの登録の後に VM を確定してから実行する（確定前の呼び出しを確かめるテストを除く）。
 */
class SourceStackVmIntegrationTest {
    /** 実行契約に渡された文脈とコマンド（`"文脈:コマンド"` の形で実行順）。 */
    private val calls = ArrayList<String>()

    /**
     * 渡された文脈とコマンドを [calls] に記録してから [action] の結果を返す文脈スタックを作る。
     *
     * @param action 文脈とコマンドから結果を決める処理。既定は常に 1。
     */
    private fun recordingStack(action: (String, String) -> Int = { _, _ -> 1 }): RecordingSourceStack =
        RecordingSourceStack { source, command ->
            calls += "$source:$command"
            action(source, command)
        }

    /** 文字列を文脈とする偽の文脈スタック（設置規則の型の判定に使える具体的なクラス）。 */
    private class RecordingSourceStack(runner: McvmSourceRunner<String>) : McvmSourceStack<String>(runner)

    /** [stack] を実行器に設定した組み立てキットを作る。 */
    private fun kitWith(stack: McvmSourceStack<String>, vm: Mcvm = Mcvm.create()): BytecodeTestKit =
        BytecodeTestKit(vm).also { it.vm.commandExecutor = stack }

    /** 捕捉された例外オブジェクトを Object スタックから取り出し、コマンド失敗の組み込み例外であることを確かめてメッセージを返す。 */
    private fun BytecodeTestKit.caughtCommandFailure(): String {
        val caught = assertNotNull(popObjects().single(), "caught exception")
        assertSame(vm.builtins[BuiltinExceptionKind.COMMAND], caught.mcvmClass)
        assertEquals("mcvm.lang.CommandException", caught.mcvmClass.name)
        return assertNotNull(vm.builtins.messageOf(caught), "message")
    }

    /** [e] が、この VM から出たコマンド失敗の組み込み例外で、メッセージに [parts] を含むことを確かめる。 */
    private fun BytecodeTestKit.assertCommandFailure(e: McvmRuntimeException, vararg parts: String) {
        assertIsNot<McvmInstructionLimitException>(e)
        assertSame(vm, e.vm)
        assertEquals("mcvm.lang.CommandException", e.exceptionClassName)
        val message = assertNotNull(e.exceptionMessage)
        for (part in parts) assertTrue(part in message, "'$part' not in '$message'")
    }

    // ---- 命令と Kotlin の run の実行規則（要件 2.9） ----

    /** `eval` / `evald` は一番上の文脈で実行され、結果が Int スタックに積まれる（要件 2.9）。 */
    @Test
    fun `eval と evald は最上位の文脈で実行され結果が Int スタックに積まれる`() {
        val results = mapOf("time query gametime" to 42, "data get b" to -3)
        val stack = recordingStack { _, command -> results.getValue(command) }
        val kit = kitWith(stack)
        kit.function("evals(T)") {
            append(I.EVAL)
            evald("data get b")
            append(I.RET)
        }
        kit.confirm()
        stack.push("outer")
        stack.push("top")

        kit.run("evals(T)") { string("time query gametime") }

        assertEquals(listOf("top:time query gametime", "top:data get b"), calls)
        assertEquals(listOf(42, -3), kit.popInts())
        kit.assertDepths()
        assertEquals(2, stack.size)
    }

    /** `run` / `rund` / `runall` はこの順に一番上の文脈で実行され、結果を積まない（要件 2.9）。 */
    @Test
    fun `run と rund と runall はこの順に実行され結果を積まない`() {
        val stack = recordingStack { _, _ -> 7 }
        val kit = kitWith(stack)
        kit.function("runs(T)") {
            append(I.RUN)
            rund("say b")
            runall("say c", "/say d")
            append(I.RET)
        }
        kit.confirm()
        stack.push("player")

        kit.run("runs(T)") { string("/say a") }

        assertEquals(listOf("player:say a", "player:say b", "player:say c", "player:say d"), calls)
        kit.assertDepths()
    }

    /** Kotlin の `run` も一番上の文脈で同じ規則（先頭の `/` を 1 つ取り除く）で実行し、結果を返す（要件 2.9）。 */
    @Test
    fun `Kotlin の run は命令と同じ規則で実行し結果を返す`() {
        val stack = recordingStack { _, command -> command.length }
        val kit = kitWith(stack)
        kit.confirm()
        stack.push("outer")
        stack.push("top")

        assertEquals(5, kit.vm.run("/say e"))
        assertEquals(5, kit.vm.run("say e"))

        assertEquals(listOf("top:say e", "top:say e"), calls)
        kit.assertDepths()
        assertEquals(0, kit.vm.instructionCount, "Kotlin の run は命令を数えない")
    }

    // ---- 失敗の通知（要件 3.3, 3.6） ----

    /** 文脈が無いときの `eval` は、例外テーブルでコマンド失敗の組み込み例外として捕捉できる（要件 3.3, 3.6）。 */
    @Test
    fun `文脈が無いときの eval は例外テーブルでコマンド失敗として捕捉できる`() {
        val stack = recordingStack()
        val kit = kitWith(stack)
        kit.function("evalCaught()") {
            catchingAll {
                text("say x")
                append(I.EVAL)
            }
        }
        kit.confirm()

        kit.run("evalCaught()")

        assertTrue("no command source: say x" in kit.caughtCommandFailure())
        assertEquals(emptyList(), calls, "実行契約は呼ばれない")
        kit.assertDepths()

        // Kotlin の run でも同じコマンド失敗になる
        val e = assertFailsWith<McvmRuntimeException> { kit.vm.run("say y") }
        kit.assertCommandFailure(e, "no command source: say y")
        assertEquals(emptyList(), calls)
    }

    /** 実行契約が失敗すると `runall` の残りのコマンドは実行されず、失敗は捕捉できる（要件 3.6）。 */
    @Test
    fun `実行契約が失敗すると runall の残りは実行されない`() {
        val stack = recordingStack { _, command ->
            if (command == "fail") throw IllegalArgumentException("unknown command")
            1
        }
        val kit = kitWith(stack)
        kit.function { catchingAll { runall("say a", "fail", "say c") } }
        kit.confirm()
        stack.push("player")

        kit.run()

        assertEquals(listOf("player:say a", "player:fail"), calls)
        val message = kit.caughtCommandFailure()
        assertTrue("fail" in message && "unknown command" in message, message)
        kit.assertDepths()
    }

    // ---- 呼び出しと文脈の対応（要件 5.3, 5.4） ----

    /** 例外で終わった呼び出しの後に文脈を取り除くと深さが戻り、次の呼び出しが成功する（要件 5.3）。 */
    @Test
    fun `例外で終わった呼び出しの後に文脈を取り除くと深さが戻り次の呼び出しが成功する`() {
        val stack = recordingStack { _, command ->
            if (command == "fail") throw IllegalArgumentException("unknown command")
            3
        }
        val kit = kitWith(stack)
        kit.function("failing()") {
            rund("fail")
            append(I.RET)
        }
        kit.function("ok()") {
            evald("say ok")
            append(I.RET)
        }
        kit.confirm()

        stack.push("first")
        val e = assertFailsWith<McvmRuntimeException> { kit.run("failing()") }
        kit.assertCommandFailure(e, "fail", "unknown command")
        assertEquals(1, stack.size, "例外で終わっても文脈スタックは変わらない")
        assertEquals("first", stack.pop())
        assertEquals(0, stack.size)
        assertEquals(0, kit.vm.frameDepth)

        stack.push("second")
        kit.run("ok()")
        assertEquals(listOf(3), kit.popInts())
        assertEquals("second", stack.pop())
        assertEquals(listOf("first:fail", "second:say ok"), calls)
        assertEquals(0, stack.size)
        kit.assertDepths()
    }

    /** ネイティブ関数の中で別の文脈を積んで実行し、取り除いた後は外側の文脈で実行が続く（要件 5.4）。 */
    @Test
    fun `ネイティブ関数の中で積んだ文脈で実行し取り除いた後は外側の文脈で続く`() {
        val stack = recordingStack()
        val kit = kitWith(stack)
        kit.native("nested()") {
            stack.push("inner")
            kit.vm.run("say inner")
            assertEquals("inner", stack.pop())
        }
        kit.function {
            rund("say before")
            callTest("nested()")
            rund("say outer")
            append(I.RET)
        }
        kit.confirm()
        stack.push("outer")

        kit.run()

        assertEquals(listOf("outer:say before", "inner:say inner", "outer:say outer"), calls)
        assertEquals(1, stack.size)
        assertEquals("outer", stack.peek())
        kit.assertDepths()
    }

    // ---- 再入での打ち切り（要件 3.4, 5.5） ----

    /** 実行契約の中で同じ VM を呼んで起きた命令数上限の例外は、変換されずに呼び出し元へ届く（要件 3.4, 5.5）。 */
    @Test
    fun `実行契約の中の再入で起きた命令数上限の例外は変換されずに届く`() {
        lateinit var kit: BytecodeTestKit
        val stack = recordingStack { _, _ ->
            kit.testClass("loop()")
            0
        }
        kit = kitWith(stack, Mcvm.create(maxInstruction = 50))
        kit.function("loop()") { jumpToSelf() }
        kit.function { catchingAll { rund("reenter") } }
        kit.confirm()
        stack.push("player")

        val e = assertFailsWith<McvmInstructionLimitException> { kit.run() }
        assertSame(kit.vm, e.vm)
        assertEquals(50, e.limit)
        assertEquals(50, kit.vm.instructionCount)
        kit.assertDepths() // ハンドラーは動かない
        assertEquals(0, kit.vm.frameDepth)
        assertEquals(1, stack.size)

        // Kotlin の run から再入した場合も打ち切りのまま届く
        val fromRun = assertFailsWith<McvmInstructionLimitException> { kit.vm.run("reenter") }
        assertSame(kit.vm, fromRun.vm)
        assertEquals(listOf("player:reenter", "player:reenter"), calls)
    }

    // ---- 確定前の呼び出し（要件 1.10, 5.6, 3.5） ----

    /**
     * 確定前の VM に文脈を設定してエントリーポイントと `run` を呼ぶと素の [IllegalStateException] が届き、
     * 実行契約は呼ばれず、必ず解除する操作を抜けると深さが 0 に戻る。確定後は同じ呼び出しが成功する（要件 1.10, 5.6）。
     */
    @Test
    fun `確定前の VM の呼び出しは素の IllegalStateException になり確定後は成功する`() {
        val vm = Mcvm.create()
        val kit = BytecodeTestKit(vm)
        kit.function {
            evald("say entry")
            append(I.RET)
        }
        // 確定前でも文脈スタックを設置できる（1.10）
        val stack = vm.installSourceStack { recordingStack { _, _ -> 9 } }

        val fromEntry = assertFailsWith<IllegalStateException> {
            stack.withSource("player") { vm.invokeStatic("test.Test", BytecodeTestKit.TEST) }
        }
        assertIsNot<McvmRuntimeException>(fromEntry)
        assertEquals(0, stack.size)

        val fromRun = assertFailsWith<IllegalStateException> {
            stack.withSource("player") { vm.run("say run") }
        }
        assertIsNot<McvmRuntimeException>(fromRun)
        assertEquals(0, stack.size)
        assertEquals(emptyList(), calls, "実行契約は呼ばれない")
        kit.assertDepths()

        vm.confirm()
        stack.withSource("player") { vm.invokeStatic("test.Test", BytecodeTestKit.TEST) }
        assertEquals(listOf(9), kit.popInts())
        assertEquals(9, stack.withSource("player") { vm.run("say run") })
        assertEquals(listOf("player:say entry", "player:say run"), calls)
        assertEquals(0, stack.size)
    }

    /**
     * 設置した文脈スタックでは、VM の命令はスタックトレースを記録しない経路で実行し、失敗のメッセージは変わらない。
     * 同じ文脈スタックを Kotlin から直接呼ぶと、スタックトレースを持つ例外が届く。
     */
    @Test
    fun `設置した文脈スタックの失敗は命令でも直接の呼び出しでも同じメッセージになる`() {
        val vm = Mcvm.create()
        val kit = BytecodeTestKit(vm)
        val stack = vm.installSourceStack {
            recordingStack { _, _ -> throw McvmCommandException.lightweight("No entity was found") }
        }
        kit.function("evalCaught()") {
            catchingAll {
                text("kill @e")
                append(I.EVAL)
            }
        }
        kit.confirm()

        stack.withSource("player") { kit.run("evalCaught()") }
        assertTrue("No entity was found" in kit.caughtCommandFailure())
        kit.assertDepths()

        val direct = assertFailsWith<McvmCommandException> { stack.withSource("player") { stack.execute("kill @e") } }
        assertEquals("No entity was found", direct.message)
        assertTrue(direct.stackTrace.isNotEmpty())
        assertEquals(listOf("player:kill @e", "player:kill @e"), calls)
    }

    /** 実行契約の中で確定前の別の VM を呼ぶと、原因を保持したコマンド失敗として例外テーブルで捕捉できる（要件 3.5）。 */
    @Test
    fun `実行契約の中で確定前の別の VM を呼ぶと原因を保持したコマンド失敗になる`() {
        val other = BytecodeTestKit(Mcvm.create())
        other.function { append(I.RET) } // 確定しない
        val stack = recordingStack { _, _ ->
            other.vm.invokeStatic("test.Test", BytecodeTestKit.TEST)
            0
        }
        val kit = kitWith(stack)
        kit.function { catchingAll { rund("call other") } }
        kit.confirm()
        stack.push("player")

        kit.run()

        val message = kit.caughtCommandFailure()
        assertTrue("call other" in message && "not confirmed" in message, message)
        kit.assertDepths()

        // 実行器としての失敗は、確定前のエラーを原因として保持する
        val failure = assertFailsWith<McvmCommandException> { stack.execute("call other") }
        assertIs<IllegalStateException>(failure.cause)
        assertEquals(1, stack.size)
    }

    // ---- 別の確定済みの VM の失敗（要件 3.4, 3.5） ----

    /**
     * 実行契約から別の VM（B）を呼び、B の失敗を [failure] に記録してから送出し直す文脈スタックで、
     * 元の VM（A）が `rund` の失敗を捕捉することを確かめる。A では B のメッセージを含むコマンド失敗になり、A の命令数は変わらない。
     */
    private fun assertForeignFailureIsCaught(other: BytecodeTestKit, entry: String, vararg parts: String) {
        var failure: McvmRuntimeException? = null
        val stack = recordingStack { _, _ ->
            try {
                other.vm.invokeStatic("test.Test", entry)
            } catch (e: McvmRuntimeException) {
                failure = e
                throw e
            }
            0
        }
        val kit = kitWith(stack)
        kit.function { catchingAll { rund("call other") } }
        kit.confirm()
        stack.push("player")

        kit.run()

        val otherFailure = assertNotNull(failure, "B の呼び出しが失敗していない")
        assertSame(other.vm, otherFailure.vm)
        val message = kit.caughtCommandFailure()
        assertTrue("call other" in message, message)
        assertTrue(assertNotNull(otherFailure.message) in message, message)
        for (part in parts) assertTrue(part in message, "'$part' not in '$message'")
        assertEquals(3, kit.vm.instructionCount, "try・rund・ハンドラーの ret だけを数え、B の命令は数えない")
        assertEquals(0, kit.vm.frameDepth)
        kit.assertDepths()
        assertEquals(1, stack.size)
    }

    /** 確定済みの別の VM が未捕捉の例外で終わると、元の VM ではそのメッセージを含むコマンド失敗として捕捉できる（要件 3.5）。 */
    @Test
    fun `確定済みの別の VM の未捕捉の例外は元の VM でコマンド失敗として捕捉できる`() {
        val other = BytecodeTestKit(Mcvm.create())
        other.native("boom()") { throw IllegalArgumentException("boom in other") }
        other.function("fails()") {
            callTest("boom()")
            append(I.RET)
        }
        other.confirm()

        assertForeignFailureIsCaught(other, "fails()", "boom in other")
        assertEquals(1, other.vm.instructionCount, "B は fun の 1 命令で失敗する")
    }

    /** 確定済みの別の VM が命令数上限で打ち切られても、元の VM では打ち切りではなくコマンド失敗として捕捉できる（要件 3.4, 3.5）。 */
    @Test
    fun `確定済みの別の VM の打ち切りは元の VM でコマンド失敗として捕捉できる`() {
        val other = BytecodeTestKit(Mcvm.create(maxInstruction = 10))
        other.function("loop()") { jumpToSelf() }
        other.confirm()

        assertForeignFailureIsCaught(other, "loop()", "instruction limit exceeded: 10")
        assertEquals(10, other.vm.instructionCount)
    }

    // ---- 固定の文字列の実行への接続（vm-command-parse-cache 要件 1.1, 2.2） ----

    /** 固定コマンド用の実行を上書きし、`"fixed:文脈:コマンド"` を [calls] に記録する文脈スタック。 */
    private inner class FixedRecordingSourceStack : McvmSourceStack<String>({ source, command ->
        calls += "run:$source:$command"
        1
    }) {
        override fun runFixed(source: String, command: String): Int {
            calls += "fixed:$source:$command"
            return 2
        }
    }

    /** 設置した VM では、`rund` / `evald` / `runall` は固定コマンド用の実行を、`run` と Kotlin の `run` は従来の実行契約を通る。 */
    @Test
    fun `設置した VM で固定の文字列だけが固定コマンド用の実行を通る`() {
        val vm = Mcvm.create()
        val stack = vm.installSourceStack { FixedRecordingSourceStack() }
        val kit = BytecodeTestKit(vm)
        kit.function("mixed(T)") {
            append(I.RUN)
            rund("/say b")
            evald("data get c")
            runall("say d", "/say e")
            append(I.RET)
        }
        kit.confirm()
        stack.push("player")

        kit.run("mixed(T)") { string("/say a") }
        assertEquals(1, vm.run("/say f"))

        assertEquals(
            listOf(
                "run:player:say a",
                "fixed:player:say b",
                "fixed:player:data get c",
                "fixed:player:say d",
                "fixed:player:say e",
                "run:player:say f",
            ),
            calls,
        )
        assertEquals(listOf(2), kit.popInts())
        kit.assertDepths()
    }

    // ---- 修飾の展開と反復（vm-source-instructions 要件 1.1, 1.2, 3.3, 3.5, 3.6） ----

    /**
     * 修飾の展開を上書きし、`"src_with:文脈:修飾"` または `"src_withd:文脈:修飾"` を [calls] に記録する文脈スタック。
     *
     * `as @a` は `alice` と `bob`、`at @s` は現在の文脈に `@1` と `@2` を付けた 2 件、`as @e` は 0 件に展開し、
     * それ以外は失敗にする。コマンドは [recordingStack] と同じく [calls] に記録する。
     */
    private inner class ExpandingSourceStack(action: (String, String) -> Int) : McvmSourceStack<String>({ source, command ->
        calls += "$source:$command"
        action(source, command)
    }) {
        override fun expandSource(source: String, modifiers: String, fixed: Boolean): List<String> {
            calls += "${if (fixed) "src_withd" else "src_with"}:$source:$modifiers"
            return when (modifiers) {
                "as @a" -> listOf("alice", "bob")
                "at @s" -> listOf("$source@1", "$source@2")
                "as @e" -> emptyList()
                else -> throw IllegalArgumentException("unknown modifier")
            }
        }
    }

    /** [ExpandingSourceStack] を設置し、`server` を 1 つ積んだ VM の組み立てキットと文脈スタックを作る。 */
    private fun expandingKit(
        vm: Mcvm = Mcvm.create(),
        action: (String, String) -> Int = { _, _ -> 1 },
    ): Pair<BytecodeTestKit, McvmSourceStack<String>> {
        val stack = vm.installSourceStack { ExpandingSourceStack(action) }
        stack.push("server")
        return BytecodeTestKit(vm) to stack
    }

    /** `server` だけが積まれた状態に戻っていることを確かめる。 */
    private fun McvmSourceStack<String>.assertOnlyServer() {
        assertEquals(1, size)
        assertEquals("server", peek())
    }

    /** `src_with` は String スタックの、`src_withd` は文字列プールの修飾を 1 回だけ展開し、各文脈で本体を実行する。 */
    @Test
    fun `src_with と src_withd で展開した各文脈で本体のコマンドが実行される`() {
        val (kit, stack) = expandingKit()
        kit.function("dynamic(T)") {
            append(I.SRC_WITH)
            rund("say origin")
            iterate { rund("say hi") }
            rund("say end")
            append(I.RET)
        }
        kit.function("fixed()") {
            forEachSource("as @a") { rund("say hi") }
            rund("say end")
            append(I.RET)
        }
        kit.confirm()

        kit.run("dynamic(T)") { string("as @a") }
        assertEquals(
            listOf("src_with:server:as @a", "server:say origin", "alice:say hi", "bob:say hi", "server:say end"),
            calls,
        )
        stack.assertOnlyServer()

        calls.clear()
        kit.run("fixed()")
        assertEquals(listOf("src_withd:server:as @a", "alice:say hi", "bob:say hi", "server:say end"), calls)
        stack.assertOnlyServer()
        kit.assertDepths()
    }

    /** 0 件の展開は失敗ではなく、本体を 1 回も実行せずに終わる。 */
    @Test
    fun `0 件に展開した反復は本体を実行せずに終わる`() {
        val (kit, stack) = expandingKit()
        kit.function {
            forEachSource("as @e") { rund("say hi") }
            rund("say end")
            append(I.RET)
        }

        kit.run()

        assertEquals(listOf("src_withd:server:as @e", "server:say end"), calls)
        stack.assertOnlyServer()
    }

    /** 内側の反復は外側の現在の文脈から展開され、終わると外側の文脈と位置に戻る。 */
    @Test
    fun `入れ子の反復は外側の現在の文脈から展開し終わると外側に戻る`() {
        val (kit, stack) = expandingKit()
        kit.function {
            forEachSource("as @a") {
                forEachSource("at @s") { rund("say in") }
                rund("say out")
            }
            append(I.RET)
        }

        kit.run()

        assertEquals(
            listOf(
                "src_withd:server:as @a",
                "src_withd:alice:at @s", "alice@1:say in", "alice@2:say in", "alice:say out",
                "src_withd:bob:at @s", "bob@1:say in", "bob@2:say in", "bob:say out",
            ),
            calls,
        )
        stack.assertOnlyServer()
    }

    /** `src_pop` の後に分岐すると、残りの文脈を飛ばして内側の反復だけを抜ける。 */
    @Test
    fun `src_pop で内側の反復だけを途中で抜ける`() {
        val (kit, stack) = expandingKit()
        kit.function {
            forEachSource("as @a") {
                val exit = createAnchor()
                forEachSource("at @s") {
                    rund("say in")
                    append(I.SRC_POP, I.JMP)
                    appendIndex(exit)
                }
                placeAnchor(exit)
                rund("say out")
            }
            append(I.RET)
        }

        kit.run()

        assertEquals(
            listOf("alice@1:say in", "alice:say out", "bob@1:say in", "bob:say out"),
            calls.filterNot { it.startsWith("src_") },
        )
        stack.assertOnlyServer()
    }

    /** 展開の失敗は例外テーブルでコマンド失敗として捕捉でき、文脈スタックは変わらない。 */
    @Test
    fun `展開の失敗はコマンド失敗として捕捉でき文脈は変わらない`() {
        val (kit, stack) = expandingKit()
        kit.function { catchingAll { sourceWithd("bogus") } }

        kit.run()

        val message = kit.caughtCommandFailure()
        assertTrue("unknown modifier" in message && "bogus" in message, message)
        stack.assertOnlyServer()
    }

    // ---- 例外と打ち切りの後の深さ（vm-source-instructions 要件 4.4, 5.2, 5.4） ----

    /** `fail` というコマンドだけを失敗させる処理。 */
    private val failOnRequest: (String, String) -> Int = { _, command ->
        if (command == "fail") throw IllegalArgumentException("requested") else 1
    }

    /** 反復の本体の中の `try` で捕捉すると、同じ文脈のまま続き、次の反復へ進む。 */
    @Test
    fun `反復の中の try で捕捉すると次の文脈へ進める`() {
        val (kit, stack) = expandingKit(action = failOnRequest)
        kit.native("push()") { stack.push("plain") }
        kit.function {
            forEachSource("as @a") {
                catchingAndContinue {
                    callTest("push()")
                    sourceWithd("at @s")
                    rund("fail")
                }
                rund("say after")
            }
            append(I.RET)
        }

        kit.run()

        assertEquals(
            listOf("plain:fail", "alice:say after", "plain:fail", "bob:say after"),
            calls.filterNot { it.startsWith("src_") },
        )
        stack.assertOnlyServer()
    }

    /** 反復の外側の `try` で捕捉すると、反復要素も `push` の要素も取り除かれ、元の文脈で続く。 */
    @Test
    fun `反復の外の try で捕捉すると元の文脈に戻る`() {
        val (kit, stack) = expandingKit(action = failOnRequest)
        kit.native("push()") { stack.push("plain") }
        kit.function {
            catchingAndContinue {
                forEachSource("as @a") {
                    callTest("push()")
                    rund("fail")
                }
            }
            rund("say after")
            append(I.RET)
        }

        kit.run()

        assertEquals(listOf("src_withd:server:as @a", "plain:fail", "server:say after"), calls)
        stack.assertOnlyServer()
    }

    /** 捕捉されない例外と命令数の上限による打ち切りでは、入口の深さに戻ってから例外が届く。 */
    @Test
    fun `捕捉されない例外と打ち切りの後は入口の深さに戻る`() {
        val (kit, stack) = expandingKit(Mcvm.create(maxInstruction = 50), failOnRequest)
        kit.native("push()") { stack.push("plain") }
        kit.function("failing()") {
            forEachSource("as @a") {
                callTest("push()")
                sourceWithd("at @s")
                rund("fail")
            }
            append(I.RET)
        }
        kit.function("looping()") {
            forEachSource("as @a") {
                callTest("push()")
                sourceWithd("at @s")
                jumpToSelf()
            }
        }

        kit.assertCommandFailure(kit.runFailing("failing()"), "requested")
        stack.assertOnlyServer()

        assertFailsWith<McvmInstructionLimitException> { kit.run("looping()") }
        stack.assertOnlyServer()
        kit.assertDepths()
    }

    /** 正常に終わる呼び出しでは、残した反復要素だけが取り除かれ、`push` の要素は残る。 */
    @Test
    fun `正常に終わると残した反復要素だけが取り除かれる`() {
        val (kit, stack) = expandingKit()
        kit.native("push()") { stack.push("plain") }
        kit.function {
            sourceWithd("as @a")
            callTest("push()")
            sourceWithd("at @s")
            append(I.RET)
        }

        kit.run()

        assertEquals(2, stack.size)
        assertEquals("plain", stack.pop())
        stack.assertOnlyServer()
    }

    // ---- 反復の途中のネイティブ関数と再入（vm-source-instructions 要件 6.5, 6.6） ----

    /** 反復の途中の `withSource` は処理の間だけ別の文脈を使い、終わると反復の現在の文脈に戻る。 */
    @Test
    fun `反復の途中のネイティブ関数の withSource の後は反復の文脈に戻る`() {
        val (kit, stack) = expandingKit()
        kit.native("nested()") {
            stack.withSource("inner") { kit.vm.run("say inner") }
        }
        kit.function {
            forEachSource("as @a") {
                callTest("nested()")
                rund("say after")
            }
            append(I.RET)
        }

        kit.run()

        assertEquals(
            listOf("inner:say inner", "alice:say after", "inner:say inner", "bob:say after"),
            calls.filterNot { it.startsWith("src_") },
        )
        stack.assertOnlyServer()
    }

    /** ネイティブ関数が積んだ文脈で呼んだ関数が反復要素を残しても、取り除かれて `pop` が対応する文脈を返す。 */
    @Test
    fun `呼んだ関数が残した反復要素は取り除かれ積んだ文脈を取り除ける`() {
        val (kit, stack) = expandingKit()
        kit.function("leave()") {
            sourceWithd("at @s")
            append(I.RET)
        }
        kit.native("nested()") {
            stack.push("pushed")
            kit.vm.invokeStatic("test.Test", "leave()")
            assertEquals("pushed", stack.pop())
            stack.withSource("inner") {
                kit.vm.invokeStatic("test.Test", "leave()")
                assertEquals("inner", stack.peek())
            }
        }
        kit.function {
            forEachSource("as @a") {
                callTest("nested()")
                rund("say after")
            }
            append(I.RET)
        }

        kit.run()

        assertEquals(
            listOf(
                "src_withd:server:as @a",
                "src_withd:pushed:at @s", "src_withd:inner:at @s", "alice:say after",
                "src_withd:pushed:at @s", "src_withd:inner:at @s", "bob:say after",
            ),
            calls,
        )
        stack.assertOnlyServer()
    }

    /** 反復の途中のコマンドから同じ VM に再入しても、外側の反復は変えられず、内側の反復は独立して動く。 */
    @Test
    fun `反復の途中のコマンドからの再入は外側の反復を変えない`() {
        lateinit var kit: BytecodeTestKit
        val (created, stack) = expandingKit { _, command ->
            if (command == "reenter") {
                for ((entry, instruction) in listOf("next()" to "src_next", "pop()" to "src_pop")) {
                    val e = assertFailsWith<McvmRuntimeException> { kit.testClass(entry) }
                    kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, instruction)
                }
                kit.testClass("inner()")
            }
            1
        }
        kit = created
        kit.function("next()") {
            val end = createAnchor()
            append(I.SRC_NEXT)
            appendIndex(end)
            placeAnchor(end)
            append(I.RET)
        }
        kit.function("pop()") { append(I.SRC_POP, I.RET) }
        kit.function("inner()") {
            forEachSource("at @s") { rund("say in") }
            append(I.RET)
        }
        kit.function {
            forEachSource("as @a") {
                rund("reenter")
                rund("say after")
            }
            append(I.RET)
        }

        kit.run()

        assertEquals(
            listOf(
                "alice:reenter", "alice@1:say in", "alice@2:say in", "alice:say after",
                "bob:reenter", "bob@1:say in", "bob@2:say in", "bob:say after",
            ),
            calls.filterNot { it.startsWith("src_") },
        )
        stack.assertOnlyServer()
        kit.assertDepths()
    }

    /** 実行の途中でもう一度設置しても、VM から見た source スタックは同じもののままで、反復が続く。 */
    @Test
    fun `反復の途中で設置し直しても同じ source スタックのまま反復が続く`() {
        val (kit, stack) = expandingKit()
        val installed = assertNotNull(kit.vm.sourceStack)
        kit.native("reinstall()") {
            assertSame(stack, kit.vm.installSourceStack<ExpandingSourceStack> { error("作成しない") })
            assertSame(installed, kit.vm.sourceStack)
        }
        kit.function {
            forEachSource("as @a") {
                callTest("reinstall()")
                rund("say after")
            }
            append(I.RET)
        }

        kit.run()

        assertEquals(listOf("src_withd:server:as @a", "alice:say after", "bob:say after"), calls)
        stack.assertOnlyServer()
    }
}

/** 文字列プールの [value] を `string` で String スタックに積む命令を書き込む。 */
private fun FrameImage.text(value: String) {
    append(I.STRING)
    appendIndex(addStringPool(value))
}

/** 文字列プールのコマンド [command] を `evald` で実行する命令を書き込む（結果を Int スタックに積む）。 */
private fun FrameImage.evald(command: String) {
    append(I.EVALD)
    appendIndex(addStringPool(command))
}

/** 文字列プールのコマンド [command] を `rund` で実行する命令を書き込む（結果は積まない）。 */
private fun FrameImage.rund(command: String) {
    append(I.RUND)
    appendIndex(addStringPool(command))
}

/** コマンド配列 [commands] を `runall` で実行する命令を書き込む。 */
private fun FrameImage.runall(vararg commands: String) {
    append(I.RUNALL)
    appendIndex(addCommandArray(*commands))
}

/** テスト用クラス `test.Test` の関数 [signature] を `fun` で呼ぶ命令を書き込む。 */
private fun FrameImage.callTest(signature: String) {
    append(I.FUN)
    appendIndex(addClassPool("^test.Test"))
    appendIndex(addSignaturePool(signature))
}

/** 自分自身へ分岐する `jmp` を書き込む（無限ループ）。 */
private fun FrameImage.jumpToSelf() {
    val loop = createAnchor()
    placeAnchor(loop)
    append(I.JMP)
    appendIndex(loop)
}

/**
 * [body] をすべての例外を捕捉する try で囲み、正常時もハンドラーも `ret` で戻る関数本体を書き込む。
 * 捕捉した例外オブジェクトは Object スタックに残る。
 */
private fun FrameImage.catchingAll(body: FrameImage.() -> Unit) {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    val entry = addExceptionHandler(start, end, handler)
    append(I.TRY)
    appendIndex(entry)
    placeAnchor(start)
    body()
    placeAnchor(end)
    append(I.RET)
    placeAnchor(handler)
    append(I.RET)
}

/** 文字列プールの修飾 [modifiers] を `src_withd` で展開する命令を書き込む。 */
private fun FrameImage.sourceWithd(modifiers: String) {
    append(I.SRC_WITHD)
    appendIndex(addStringPool(modifiers))
}

/** 一番上の反復要素の各文脈で [body] をくり返す命令を書き込む。 */
private fun FrameImage.iterate(body: FrameImage.() -> Unit) {
    val loop = createAnchor()
    val end = createAnchor()
    placeAnchor(loop)
    append(I.SRC_NEXT)
    appendIndex(end)
    body()
    append(I.JMP)
    appendIndex(loop)
    placeAnchor(end)
}

/** [modifiers] を `src_withd` で展開し、各文脈で [body] をくり返す命令を書き込む。 */
private fun FrameImage.forEachSource(modifiers: String, body: FrameImage.() -> Unit) {
    sourceWithd(modifiers)
    iterate(body)
}

/** [body] をすべての例外を捕捉する try で囲み、捕捉した例外を捨てて、正常時と同じ続きへ進む命令を書き込む。 */
private fun FrameImage.catchingAndContinue(body: FrameImage.() -> Unit) {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    val next = createAnchor()
    append(I.TRY)
    appendIndex(addExceptionHandler(start, end, handler))
    placeAnchor(start)
    body()
    placeAnchor(end)
    append(I.JMP)
    appendIndex(next)
    placeAnchor(handler)
    append(I.DROP_O)
    placeAnchor(next)
}
