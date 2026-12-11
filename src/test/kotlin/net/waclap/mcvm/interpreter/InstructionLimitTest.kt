// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertIsNot
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmMemory
import net.waclap.mcvm.memory.McvmMemoryException
import net.waclap.mcvm.memory.MemoryFault
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 命令数上限と tick による計数のリセット（要件 14.9, 16.1–16.6）。
 *
 * 命令は 1 つずつ数え（`ret` も 1 命令）、最大命令数に達した後の命令は実行せずに打ち切る。
 */
class InstructionLimitTest {
    /** 実行されたネイティブ関数・ハンドラーの記録。 */
    private val log = ArrayList<String>()

    /** 最大命令数 [limit] の VM で組み立てキットを作る。 */
    private fun kitOf(limit: Int) = BytecodeTestKit(Mcvm.create(maxInstruction = limit))

    /** 呼ばれたら [name] を記録するネイティブ関数 [name]`()` を [kit] のテスト用クラスに登録する。 */
    private fun recorder(kit: BytecodeTestKit, name: String) = kit.native("$name()") { log += name }

    /** 何もせずに戻る 3 命令（`push_1`・`drop_i`・`ret`）の関数 `three()` を登録する。 */
    private fun threeInstructions(kit: BytecodeTestKit) = kit.function("three()") { append(I.PUSH_1, 1, I.DROP_I, I.RET) }

    /** 自分自身へ分岐し続ける関数 `loop()` を登録する。 */
    private fun infiniteLoop(kit: BytecodeTestKit) = kit.function("loop()") { jumpToSelf() }

    // ---- 上限の境界（要件 16.2, 16.3） ----

    @Test
    fun `a run of exactly the limit completes and the limit plus one is aborted before the extra instruction`() {
        // push_1・push_1・fun probe・ret の 4 命令。probe の呼び出しは 3 命令目
        fun build(kit: BytecodeTestKit) {
            recorder(kit, "probe")
            kit.function { append(I.PUSH_1, 1, I.PUSH_1, 2); callTest("probe()"); append(I.RET) }
        }

        val exact = kitOf(4).also(::build)
        exact.run()
        assertEquals(listOf("probe"), log)
        assertEquals(4, exact.vm.instructionCount)
        assertEquals(listOf(1, 2), exact.popInts())

        // 上限 3: ret（4 命令目）を実行せずに打ち切る
        log.clear()
        val minusOne = kitOf(3).also(::build)
        val e = assertFailsWith<McvmInstructionLimitException> { minusOne.run() }
        assertEquals(3, e.limit)
        assertEquals(listOf("probe"), log)
        assertEquals(3, minusOne.vm.instructionCount, "the count never exceeds the limit")
        minusOne.assertDepths()
        assertEquals(0, minusOne.vm.frameDepth)

        // 上限 2: probe の呼び出し（3 命令目）は実行されない
        log.clear()
        val minusTwo = kitOf(2).also(::build)
        assertFailsWith<McvmInstructionLimitException> { minusTwo.run() }
        assertEquals(emptyList(), log)
        assertEquals(2, minusTwo.vm.instructionCount)
        minusTwo.assertDepths()
    }

    @Test
    fun `the abort is a runtime exception that identifies the instruction limit`() {
        val kit = kitOf(10)
        infiniteLoop(kit)
        kit.confirm()
        val e = assertFailsWith<McvmRuntimeException> { kit.run("loop()") }
        val limit = assertIs<McvmInstructionLimitException>(e)
        assertEquals(10, limit.limit)
        assertNull(e.exception)
        assertEquals(10, kit.vm.instructionCount)
    }

    // ---- 入れ子の呼び出しの合算（要件 16.1） ----

    @Test
    fun `nested calls through fun, a native function and a command share one count`() {
        val kit = kitOf(1_000)
        val vm = kit.vm
        threeInstructions(kit)
        kit.native("reenter()") { kit.testClass("three()") }
        vm.commandExecutor = McvmCommandExecutor { kit.testClass("three()"); 0 }
        kit.function {
            callTest("three()") // fun + three の 3 命令
            callTest("reenter()") // fun + 入れ子の活性化で 3 命令
            append(I.PUSH_1, 0, I.DROP_I) // 2 命令
            runCommand("c") // rund + 入れ子の活性化で 3 命令（結果は積まない）
            append(I.RET)
        }
        kit.run()
        assertEquals((1 + 3) + (1 + 3) + 2 + (1 + 3) + 1, vm.instructionCount)
    }

    @Test
    fun `an abort in a nested activation discards every frame up to the outermost caller`() {
        val kit = kitOf(50)
        val vm = kit.vm
        infiniteLoop(kit)
        kit.native("reenter()") { kit.testClass("loop()") }
        kit.function("test(I)") {
            append(I.PUSH_1, 7, I.PUSH_1, 8) // 引数より上に値を残す
            callTest("reenter()")
            append(I.RET)
        }
        kit.confirm()
        vm.pushInt(99) // 呼び出し前から積まれている値
        assertFailsWith<McvmInstructionLimitException> { kit.run("test(I)") { int(1) } }
        assertEquals(0, vm.frameDepth)
        assertEquals(0, vm.activationDepth)
        assertEquals(listOf(99), kit.popInts(), "the argument and the pushed values are removed")
        kit.assertDepths()
        assertEquals(50, vm.instructionCount)
    }

    // ---- 例外テーブルで捕捉しない（要件 14.9） ----

    @Test
    fun `no exception table catches the abort even inside a try record`() {
        val kit = kitOf(40)
        val vm = kit.vm
        recorder(kit, "handled")
        kit.native("reenter()") { kit.testClass("inner()") }
        kit.function("inner()") {
            val e = coverEverything()
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            jumpToSelf()
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            callTest("handled()")
            append(I.RET)
        }
        kit.function {
            val e = coverEverything()
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            callTest("reenter()")
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            callTest("handled()")
            append(I.RET)
        }
        threeInstructions(kit)
        kit.confirm()
        assertEquals(0, vm.markCount())
        assertFailsWith<McvmInstructionLimitException> { kit.run() }
        assertEquals(emptyList(), log, "no handler ran")
        assertEquals(0, vm.markCount(), "the try records of every activation are released")
        assertEquals(0, vm.frameDepth)
        kit.assertDepths()

        // 後始末の後も次の呼び出しを受け付ける（要件 17.5）
        kit.run("three()")
        assertEquals(3, vm.instructionCount)
    }

    // ---- ネイティブが握りつぶした場合（要件 16.4） ----

    @Test
    fun `a native function that swallows the abort is aborted again at the next instruction`() {
        val kit = kitOf(30)
        val vm = kit.vm
        infiniteLoop(kit)
        recorder(kit, "probe")
        kit.native("swallow()") {
            try {
                kit.testClass("loop()")
            } catch (e: McvmInstructionLimitException) {
                log += "swallowed"
            }
            // 握りつぶした後の入れ子の呼び出しも最初の命令で打ち切られる
            try {
                kit.testClass("probeCaller()")
            } catch (e: McvmInstructionLimitException) {
                log += "swallowed again"
            }
        }
        kit.function("probeCaller()") { callTest("probe()"); append(I.RET) }
        kit.function {
            callTest("swallow()")
            callTest("probe()") // 握りつぶしの後の命令
            append(I.RET)
        }
        kit.confirm()
        assertFailsWith<McvmInstructionLimitException> { kit.run() }
        assertEquals(listOf("swallowed", "swallowed again"), log)
        assertEquals(30, vm.instructionCount)
        assertEquals(0, vm.frameDepth)
        kit.assertDepths()
    }

    // ---- 別の VM の打ち切り（要件 17.7） ----

    /** 上限 10 で無限ループする別の VM（B）。 */
    private fun abortingOther(): BytecodeTestKit = kitOf(10).also { infiniteLoop(it); it.confirm() }

    @Test
    fun `the abort carries the vm that was aborted`() {
        val other = abortingOther()
        val e = assertFailsWith<McvmInstructionLimitException> { other.run("loop()") }
        assertSame(other.vm, e.vm)
    }

    @Test
    fun `an abort of another vm left a native is a catchable native error and does not abort this vm`() {
        val other = abortingOther()
        val kit = kitOf(1000)
        val vm = kit.vm
        kit.native("bridge()") { other.vm.invokeStatic("test.Test", "loop()") }
        kit.function {
            val e = coverEverything()
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            callTest("bridge()")
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.RET)
        }
        kit.run()
        val caught = assertNotNull(kit.popObjects().single())
        assertSame(vm.builtins[BuiltinExceptionKind.NATIVE_ERROR], caught.mcvmClass)
        val message = assertNotNull(vm.builtins.messageOf(caught))
        assertTrue("instruction limit exceeded: 10" in message, message)
        assertEquals(3, vm.instructionCount, "try・fun・ハンドラーの ret だけを数え、別の VM の命令は数えない")
        assertEquals(10, other.vm.instructionCount)
        assertEquals(0, vm.frameDepth)
        kit.assertDepths()
    }

    @Test
    fun `an uncaught abort of another vm reaches the caller as a runtime exception of this vm, not as an abort`() {
        val other = abortingOther()
        val kit = kitOf(1000)
        kit.native("bridge()") { other.vm.invokeStatic("test.Test", "loop()") }
        kit.function { callTest("bridge()"); append(I.RET) }
        val e = kit.runFailing()
        assertIsNot<McvmInstructionLimitException>(e)
        kit.assertBuiltin(e, BuiltinExceptionKind.NATIVE_ERROR, "instruction limit exceeded: 10")
        assertSame(kit.vm, e.vm)
    }

    @Test
    fun `an abort of another vm left the command executor becomes a command failure of this vm`() {
        val other = abortingOther()
        val kit = kitOf(1000)
        val vm = kit.vm
        vm.commandExecutor = McvmCommandExecutor { other.vm.invokeStatic("test.Test", "loop()"); 0 }
        kit.function {
            val e = coverEverything()
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            runCommand("say x")
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.RET)
        }
        kit.run()
        val caught = assertNotNull(kit.popObjects().single())
        assertSame(vm.builtins[BuiltinExceptionKind.COMMAND], caught.mcvmClass)
        val message = assertNotNull(vm.builtins.messageOf(caught))
        assertTrue("say x" in message && "instruction limit exceeded: 10" in message, message)
        assertEquals(3, vm.instructionCount)

        // Kotlin の run でも打ち切りではなくコマンド失敗になる
        val e = assertFailsWith<McvmRuntimeException> { vm.run("say y") }
        assertIsNot<McvmInstructionLimitException>(e)
        kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "say y", "instruction limit exceeded: 10")
    }

    @Test
    fun `an abort of the same vm still passes through a native and the command executor`() {
        val kit = kitOf(30)
        val vm = kit.vm
        infiniteLoop(kit)
        kit.native("reenter()") { kit.testClass("loop()") }
        vm.commandExecutor = McvmCommandExecutor { kit.testClass("loop()"); 0 }
        kit.function("viaNative()") { callTest("reenter()"); append(I.RET) }
        kit.function("viaCommand()") { runCommand("say x"); append(I.RET) }
        kit.confirm()
        for (entry in listOf("viaNative()", "viaCommand()")) {
            val e = assertFailsWith<McvmInstructionLimitException>(entry) { kit.run(entry) }
            assertSame(vm, e.vm, entry)
        }
    }

    // ---- tick による計数のリセット（要件 16.5） ----

    @Test
    fun `without a tick clock every outermost call starts from zero`() {
        val kit = kitOf(5)
        val vm = kit.vm
        threeInstructions(kit)
        repeat(3) {
            kit.run("three()")
            assertEquals(3, vm.instructionCount)
        }
    }

    @Test
    fun `with a tick clock the count is summed within a tick and reset when the tick changes`() {
        val kit = kitOf(8)
        val vm = kit.vm
        val clock = FixedTickClock(100L)
        vm.tickClock = clock
        threeInstructions(kit)

        kit.run("three()")
        assertEquals(3, vm.instructionCount)
        kit.run("three()")
        assertEquals(6, vm.instructionCount, "the same tick sums the calls")
        // 同じ tick の 3 回目は 2 命令で上限に達し、ret の前で打ち切られる
        assertFailsWith<McvmInstructionLimitException> { kit.run("three()") }
        assertEquals(8, vm.instructionCount)

        clock.tick = 101L
        kit.run("three()")
        assertEquals(3, vm.instructionCount, "a new tick starts from zero")
    }

    @Test
    fun `the tick clock is consulted only at the start of the outermost call`() {
        val kit = kitOf(1_000)
        val vm = kit.vm
        var queries = 0
        vm.tickClock = McvmTickClock { queries++; 7L }
        threeInstructions(kit)
        kit.native("reenter()") { kit.testClass("three()") }
        kit.function { callTest("reenter()"); callTest("reenter()"); append(I.RET) }
        kit.run()
        assertEquals(1, queries)
        assertEquals(1 + 3 + 1 + 3 + 1, vm.instructionCount)
    }

    @Test
    fun `the first call with a tick clock after calls without one starts from zero`() {
        val kit = kitOf(1_000)
        val vm = kit.vm
        threeInstructions(kit)
        kit.run("three()")
        assertEquals(3, vm.instructionCount)

        // 取得手段を設定した後の最初の呼び出しは、tick の値にかかわらず新しい tick として扱う
        val clock = FixedTickClock(0L)
        vm.tickClock = clock
        kit.run("three()")
        assertEquals(3, vm.instructionCount)
        kit.run("three()")
        assertEquals(6, vm.instructionCount)

        // 取得手段を外すと毎回 0 に戻り、同じ tick の取得手段を付け直しても新しい tick として扱う
        vm.tickClock = null
        kit.run("three()")
        assertEquals(3, vm.instructionCount)
        vm.tickClock = clock
        kit.run("three()")
        assertEquals(3, vm.instructionCount)
    }

    // ---- 読み取りと明示的なリセット（要件 16.6） ----

    @Test
    fun `the count can be read and explicitly reset from Kotlin`() {
        val kit = kitOf(5)
        val vm = kit.vm
        vm.tickClock = FixedTickClock(1L)
        threeInstructions(kit)
        kit.run("three()")
        assertEquals(3, vm.instructionCount)
        assertFailsWith<McvmInstructionLimitException> { kit.run("three()") }
        assertEquals(5, vm.instructionCount)

        // 同じ tick のままでも、明示的に 0 に戻せば再び実行できる
        vm.resetInstructionCount()
        assertEquals(0, vm.instructionCount)
        kit.run("three()")
        assertEquals(3, vm.instructionCount)
    }

    @Test
    fun `an explicit reset from a native function lets the current call continue`() {
        val kit = kitOf(6)
        val vm = kit.vm
        threeInstructions(kit)
        kit.native("reset()") { vm.resetInstructionCount() }
        kit.function {
            callTest("three()") // 4 命令
            callTest("reset()") // 5 命令目で 0 に戻す
            callTest("three()") // 4 命令
            append(I.RET) // 5 命令目
        }
        kit.run()
        assertEquals(5, vm.instructionCount)
    }
}

/** 自分自身へ分岐する `jmp` を書き込む（無限ループ）。 */
private fun FrameImage.jumpToSelf() {
    val loop = createAnchor()
    placeAnchor(loop)
    append(I.JMP)
    appendIndex(loop)
}

/** `try` / `tryend`（[op]）と項目番号 [entry] を書き込む。 */
private fun FrameImage.tryOp(op: Int, entry: Int) {
    append(op)
    appendIndex(entry)
}

/** テスト用クラス `test.Test` の関数 [signature] を `fun` で呼ぶ命令を書き込む。 */
private fun FrameImage.callTest(signature: String) {
    append(I.FUN)
    appendIndex(addClassPool("^test.Test"))
    appendIndex(addSignaturePool(signature))
}

/** 文字列プールのコマンド [command] を `rund` で実行する命令を書き込む（結果は積まない）。 */
private fun FrameImage.runCommand(command: String) {
    append(I.RUND)
    appendIndex(addStringPool(command))
}

/** 例外テーブルの 1 項目の始点・終点・ハンドラーのアンカー番号と項目番号。 */
private class LimitEntry(val start: Int, val end: Int, val handler: Int, val index: Int)

/** 未配置のアンカー 3 つで、すべての例外を捕捉する例外テーブルの項目を 1 つ足す。 */
private fun FrameImage.coverEverything(): LimitEntry {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    return LimitEntry(start, end, handler, addExceptionHandler(start, end, handler))
}

/**
 * VM 全体の現在の try の記録数。記録を 1 つ作ってその番号（= 作る前の記録数）を読み、すぐに解放する（状態は変わらない）。
 * 上限に達していて作れなければ上限の値を返す。
 */
private fun McvmMemory.markCount(): Int {
    val mark = try {
        markStacks()
    } catch (e: McvmMemoryException) {
        if (e.fault == MemoryFault.STACK_MARK_OVERFLOW) return config.maxStackMarks
        throw e
    }
    releaseStacks(mark)
    return mark.id
}
