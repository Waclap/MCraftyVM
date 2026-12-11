// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmMemory
import net.waclap.mcvm.memory.McvmMemoryException
import net.waclap.mcvm.memory.MemoryFault
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 使用例のシナリオ（要件 20.2, 20.3）。
 *
 * - 設計メモの「実行の例」の使い方: 文字列配列を積んで `main([T)` を呼び、例外を `McvmRuntimeException` の
 *   メッセージで受け取る（要件 13.3, 17.1, 18.1, 18.3, 18.5）。
 * - 再帰（フィボナッチ、再帰の底からの例外、フレームごとの try の記録。要件 11.1, 11.9, 14.7, 14.19）。
 * - 言語側の try / catch / finally: `try` / `tryend` と例外テーブル、`isinst` で分岐して再 `throw`、ループ内の try と break
 *   （要件 14.1–14.5, 14.8, 14.12, 14.13）。
 * - ネイティブ関数からの再入（要件 17.4, 18.6）。
 */
class InterpreterScenarioTest {

    // ---- memo の実行例（文字列配列を引数に main([T) を呼ぶ） ----

    /**
     * memo の「登録の例」「実行の例」に沿った VM。
     *
     * `langmc.basic.Sample.main([T)` は引数が無ければ `mcvm.lang.Exception("usage: main <name>...")` を投げ、
     * あれば各要素 `name` について `say Hello, <name>` を実行する（null の要素は文字列の連結で null 参照になる）。
     */
    private class MemoExample {
        val vm = Mcvm.create(maxInstruction = 8192, intStackSize = 1000)
        val executor = RecordingCommandExecutor()
        val main: FrameImage

        init {
            val clazz = vm.createClass("langmc.basic.Sample", parent = null, memberSize = 10, fieldSize = 5)
            main = clazz.createNormalFun("main([T)", varSize = 2, stringArrayHolderSize = 1).apply {
                val loop = createAnchor()
                val end = createAnchor()
                val hasArgs = createAnchor()
                op(I.POP_TA, 0); op(I.STORE, 1) // taH[0] = args、Var[1] = その番号
                op(I.PUSH_TA, 1); append(I.ASIZE_T, I.SETF)
                op(I.JIF, hasArgs)
                constText("usage: main <name>...")
                op(I.INIT, addClassPool("^mcvm.lang.Exception"), addSignaturePool("(T)"))
                append(I.THROW)
                placeAnchor(hasArgs)
                constInt(0); op(I.STORE, 0) // i = 0
                placeAnchor(loop)
                op(I.LOAD, 0); op(I.PUSH_TA, 1); append(I.ASIZE_T, I.ICMP, I.FL, I.SETF)
                op(I.JEL, end) // i < args.size でなければ終わり
                constText("say Hello, ")
                op(I.PUSH_TA, 1); op(I.LOAD, 0); append(I.AGET_T)
                append(I.TADD, I.RUN)
                op(I.LOAD, 0); constInt(1); append(I.IADD); op(I.STORE, 0) // i++
                op(I.JMP, loop)
                placeAnchor(end)
                append(I.RET)
                trimCode()
            }
            vm.commandExecutor = executor
            vm.confirm()
        }

        /** memo の「実行の例」: 文字列配列を積んで `main([T)` を呼び、失敗はメッセージで受け取る。後始末は finally で行う。 */
        fun execute(args: Array<String>?, nullAt: Int = -1): String? {
            var error: String? = null
            if (args != null) {
                val array = arrayOfNulls<String>(args.size)
                for ((index, arg) in args.withIndex()) array[index] = if (index == nullAt) null else arg
                vm.pushStringArray(array)
            } else {
                vm.pushStringArray(null)
            }
            try {
                vm.invokeStatic("main([T)")
            } catch (e: McvmRuntimeException) {
                error = e.message
            } finally {
                // source の後始末に相当（ここではスタックが呼び出し前に戻っていることを確かめる）
                assertEquals(List(8) { 0 }, vm.depths())
                assertEquals(0, vm.frameDepth)
            }
            return error
        }
    }

    @Test
    fun `memo example runs main with a string array argument`() {
        val example = MemoExample()
        assertEquals(null, example.execute(arrayOf("Alice", "Bob")))
        assertEquals(listOf("say Hello, Alice", "say Hello, Bob"), example.executor.commands)
    }

    @Test
    fun `memo example receives the language side exception as the message`() {
        val example = MemoExample()
        val message = assertNotNull(example.execute(arrayOf()))
        assertTrue(message.startsWith("mcvm.lang.Exception: usage: main <name>... (at langmc.basic.Sample.main([T) pc="), message)
        assertEquals(emptyList(), example.executor.commands)
    }

    @Test
    fun `memo example receives builtin exceptions as the message and can run again`() {
        val example = MemoExample()
        val nullElement = assertNotNull(example.execute(arrayOf("Alice", "x", "Carol"), nullAt = 1))
        assertTrue(nullElement.startsWith("mcvm.lang.NullPointerException: "), nullElement)
        assertTrue("langmc.basic.Sample.main([T)" in nullElement, nullElement)
        assertEquals(listOf("say Hello, Alice"), example.executor.commands)

        val nullArray = assertNotNull(example.execute(null))
        assertTrue(nullArray.startsWith("mcvm.lang.NullPointerException: "), nullArray)

        // 失敗の後も同じ VM で実行できる（要件 17.5）
        assertEquals(null, example.execute(arrayOf("Dave")))
        assertEquals(listOf("say Hello, Alice", "say Hello, Dave"), example.executor.commands)
    }

    // ---- 再帰 ----

    /** `fib(I)I` を登録する: n < 2 なら n、そうでなければ fib(n - 1) + fib(n - 2)。 */
    private fun BytecodeTestKit.fibonacci() = function("fib(I)I", varSize = 1) {
        val recurse = createAnchor()
        op(I.STORE, 0)
        op(I.LOAD, 0); constInt(2); append(I.ICMP, I.FL, I.SETF)
        op(I.JEL, recurse)
        op(I.LOAD, 0)
        append(I.RET)
        placeAnchor(recurse)
        op(I.LOAD, 0); constInt(1); append(I.ISUB); callTest("fib(I)I")
        op(I.LOAD, 0); constInt(2); append(I.ISUB); callTest("fib(I)I")
        append(I.IADD, I.RET)
    }

    @Test
    fun `recursive fibonacci keeps each frame's variables apart`() {
        val kit = BytecodeTestKit()
        kit.fibonacci()
        kit.confirm()
        val results = (0..15).map { n ->
            kit.run("fib(I)I") { int(n) }
            kit.popInts().single()
        }
        assertEquals(listOf(0, 1, 1, 2, 3, 5, 8, 13, 21, 34, 55, 89, 144, 233, 377, 610), results)
        kit.assertDepths()
        assertEquals(0, kit.vm.frameDepth)
    }

    @Test
    fun `an exception at the bottom of a deep recursion unwinds every frame to the caller's handler`() {
        val kit = BytecodeTestKit()
        val vm = kit.vm
        // down(n): n == 0 なら 0 除算、そうでなければ down(n - 1)
        kit.function("down(I)", varSize = 1) {
            val bottom = createAnchor()
            op(I.STORE, 0)
            op(I.LOAD, 0); append(I.SETF)
            op(I.JEL, bottom)
            op(I.LOAD, 0); constInt(1); append(I.ISUB); callTest("down(I)")
            append(I.RET)
            placeAnchor(bottom)
            constInt(1); constInt(0); append(I.IDIV)
            append(I.RET)
        }
        kit.function {
            val entry = tryEntry()
            constInt(7) // try の前に積んだ値は残る
            op(I.TRY, entry.index)
            placeAnchor(entry.start)
            constInt(200); callTest("down(I)")
            placeAnchor(entry.end)
            append(I.RET)
            placeAnchor(entry.handler)
            op(I.ISINST, addClassPool("^" + BuiltinExceptionKind.ARITHMETIC.className))
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(7, 1), kit.popInts())
        kit.assertDepths()
        assertEquals(0, vm.frameDepth)
        assertEquals(0, vm.liveRecords())
    }

    @Test
    fun `recursive frames keep their own try records for the same entry`() {
        val kit = BytecodeTestKit()
        val vm = kit.vm
        kit.native("records()I") { it.pushInt(it.liveRecords()) }
        // rec(n): try { if (n == 0) 1 / 0 else rec(n - 1) } catch { records() }
        kit.function("rec(I)I", varSize = 1) {
            val entry = tryEntry()
            val zero = createAnchor()
            val out = createAnchor()
            op(I.STORE, 0)
            op(I.TRY, entry.index)
            placeAnchor(entry.start)
            op(I.LOAD, 0); append(I.SETF)
            op(I.JEL, zero)
            op(I.LOAD, 0); constInt(1); append(I.ISUB); callTest("rec(I)I")
            op(I.TRYEND, entry.index)
            op(I.JMP, out)
            placeAnchor(zero)
            constInt(1); constInt(0); append(I.IDIV)
            placeAnchor(entry.end)
            placeAnchor(entry.handler)
            append(I.DROP_O)
            callTest("records()I") // 底のフレームの記録は捕捉で破棄され、外側の 5 フレームの記録は残っている
            append(I.RET)
            placeAnchor(out)
            append(I.RET)
        }
        kit.run("rec(I)I") { int(5) }
        assertEquals(listOf(5), kit.popInts())
        kit.assertDepths()
        assertEquals(0, vm.frameDepth)
        assertEquals(0, vm.liveRecords())
    }

    // ---- 言語側の try / catch / finally ----

    /**
     * 言語側の次のコードをバイトコードにした `guarded(I)` を登録する（`mode` で本体の振る舞いを選ぶ）。
     *
     * ```
     * try {
     *     log("body")
     *     if (mode % 2 == 1) 1 / 0             // 組み込みの算術例外（mode 1, 3）
     *     if (mode == 2) throw Thrown()        // catch しない例外
     * } catch (e: ArithmeticException) {
     *     log("catch: " + e.message)
     *     if (mode == 3) throw null            // catch の中の例外（null 参照）
     * } finally {
     *     log("finally")
     * }
     * ```
     *
     * 項目 0 が try 本体、項目 1 が catch 本体を守り、どちらのハンドラーも finally を実行してから再 `throw` する。
     * catch の判定は `isinst` で行い、該当しなければ finally の後に同じ例外を再 `throw` する。
     */
    private fun BytecodeTestKit.guarded() = function("guarded(I)", varSize = 2, objectHolderSize = 1) {
        val body = tryEntry()
        val catchBody = tryEntry()
        val notArithmetic = createAnchor()
        val notThrown = createAnchor()
        val noFailure = createAnchor()
        val rethrow = createAnchor()
        op(I.STORE, 0)

        op(I.TRY, body.index)
        placeAnchor(body.start)
        log("body")
        op(I.LOAD, 0); constInt(1); append(I.IAND, I.SETF)
        op(I.JEL, notArithmetic)
        constInt(1); constInt(0); append(I.IDIV)
        placeAnchor(notArithmetic)
        ifModeIsNot(2, notThrown)
        op(I.INIT, addClassPool("^test.Thrown"), addSignaturePool("()"))
        append(I.THROW)
        placeAnchor(notThrown)
        op(I.TRYEND, body.index)
        placeAnchor(body.end)
        log("finally")
        append(I.RET)

        placeAnchor(body.handler) // Object スタックの一番上に例外がある
        append(I.DUP_O)
        op(I.ISINST, addClassPool("^" + BuiltinExceptionKind.ARITHMETIC.className))
        append(I.SETF)
        op(I.JEL, rethrow)
        op(I.POP_O, 0); op(I.STORE, 1) // Var[1] = 例外を移したホルダーの番号
        op(I.TRY, catchBody.index)
        placeAnchor(catchBody.start)
        constText("catch: ")
        op(I.PUSH_O, 1); op(I.OGET_T, 0) // 組み込み例外のフィールド 0 はメッセージ
        append(I.TADD)
        callTest("log(T)")
        ifModeIsNot(3, noFailure)
        append(I.NULL_O, I.THROW)
        placeAnchor(noFailure)
        op(I.TRYEND, catchBody.index)
        placeAnchor(catchBody.end)
        log("finally")
        append(I.RET)

        placeAnchor(catchBody.handler)
        placeAnchor(rethrow)
        log("finally")
        append(I.THROW)
    }

    /** `mode`（変数 0）が [mode] でなければ [skip] へ分岐する命令を書き込む。 */
    private fun FrameImage.ifModeIsNot(mode: Int, skip: Int) {
        op(I.LOAD, 0); constInt(mode); append(I.ICMP, I.FE, I.SETF)
        op(I.JEL, skip)
    }

    /** `log(T)` に [text] を渡す命令を書き込む。 */
    private fun FrameImage.log(text: String) {
        constText(text)
        callTest("log(T)")
    }

    /** `log(T)` と `test.Thrown` を登録した VM の土台。 */
    private class LogFixture {
        val kit = BytecodeTestKit()
        val vm get() = kit.vm
        val log = ArrayList<String?>()
        val thrown: McvmClass = vm.createClass("test.Thrown")

        init {
            kit.native("log(T)") { log += it.popString() }
            kit.function("()", owner = thrown) { append(I.DROP_O, I.RET) }
        }

        /** 実行後の共通の確認: スタック・フレーム・記録が呼び出し前に戻っている。 */
        fun assertClean() {
            kit.assertDepths()
            assertEquals(0, vm.frameDepth)
            assertEquals(0, vm.liveRecords())
        }
    }

    @Test
    fun `try catch finally runs finally after a normal body`() {
        val f = LogFixture()
        f.kit.guarded()
        f.kit.run("guarded(I)") { int(0) }
        assertEquals(listOf<String?>("body", "finally"), f.log)
        f.assertClean()
    }

    @Test
    fun `try catch finally catches the matching exception and runs finally`() {
        val f = LogFixture()
        f.kit.guarded()
        f.kit.run("guarded(I)") { int(1) }
        assertEquals(3, f.log.size, f.log.toString())
        assertEquals("body", f.log[0])
        val caught = assertNotNull(f.log[1])
        assertTrue(caught.startsWith("catch: ") && caught.length > "catch: ".length, caught)
        assertEquals("finally", f.log[2])
        f.assertClean()
    }

    @Test
    fun `try catch finally rethrows an unmatched exception after finally`() {
        val f = LogFixture()
        val fn = f.kit.guarded()
        val e = f.kit.runFailing("guarded(I)") { int(2) }
        assertEquals(listOf<String?>("body", "finally"), f.log)
        val exception = assertNotNull(e.exception)
        assertSame(f.thrown, exception.mcvmClass)
        assertEquals("test.Thrown", e.exceptionClassName)
        assertSame(fn, e.originFunction) // 最初の throw の位置（再 throw では更新されない）
        f.assertClean()
    }

    @Test
    fun `try catch finally runs finally when the catch body throws`() {
        val f = LogFixture()
        f.kit.guarded()
        val e = f.kit.runFailing("guarded(I)") { int(3) }
        assertEquals(3, f.log.size, f.log.toString())
        assertTrue(f.log[1]?.startsWith("catch: ") == true)
        assertEquals("finally", f.log[2])
        f.kit.assertBuiltin(e, BuiltinExceptionKind.NULL_POINTER)
        f.assertClean()
    }

    @Test
    fun `try inside a loop with break and an exception caught in some iterations`() {
        val f = LogFixture()
        f.kit.native("records()I") { it.pushInt(it.liveRecords()) }
        // for (i in 0 until 10) { try { if (i == 3) break; log(i); if (i == 1) 1 / 0 } catch { log("caught") } }
        f.kit.function("loop()", varSize = 1) {
            val entry = tryEntry()
            val loop = createAnchor()
            val next = createAnchor()
            val brk = createAnchor()
            val end = createAnchor()
            val noFailure = createAnchor()
            constInt(0); op(I.STORE, 0)
            placeAnchor(loop)
            op(I.LOAD, 0); constInt(10); append(I.ICMP, I.FL, I.SETF)
            op(I.JEL, end)
            op(I.TRY, entry.index)
            placeAnchor(entry.start)
            op(I.LOAD, 0); constInt(3); append(I.ICMP, I.FE, I.SETF)
            op(I.JIF, brk) // break: 区間の外の tryend へ
            op(I.LOAD, 0); append(I.I2T); callTest("log(T)")
            op(I.LOAD, 0); constInt(1); append(I.ICMP, I.FE, I.SETF)
            op(I.JEL, noFailure)
            constInt(1); constInt(0); append(I.IDIV)
            placeAnchor(noFailure)
            op(I.TRYEND, entry.index)
            placeAnchor(entry.end)
            placeAnchor(next)
            op(I.LOAD, 0); constInt(1); append(I.IADD); op(I.STORE, 0)
            op(I.JMP, loop)
            placeAnchor(entry.handler)
            append(I.DROP_O)
            constText("caught"); callTest("log(T)")
            op(I.JMP, next)
            placeAnchor(brk)
            op(I.TRYEND, entry.index)
            placeAnchor(end)
            callTest("records()I") // break の後に記録は残っていない
            append(I.RET)
        }
        f.kit.run("loop()")
        assertEquals(listOf<String?>("0", "1", "caught", "2"), f.log)
        assertEquals(listOf(0), f.kit.popInts())
        f.assertClean()
    }

    // ---- ネイティブ関数からの再入 ----

    @Test
    fun `bytecode calls a native function that reenters the vm and the outer handler catches the inner exception`() {
        val f = LogFixture()
        f.kit.fibonacci()
        f.kit.native("viaNative(I)I") { m ->
            val vm = m as? Mcvm ?: error("MCrafty VM 以外のモデルです")
            vm.invokeStatic("test.Test", "fib(I)I") // 引数はバイトコードが積んだもの、戻り値はそのまま残す
        }
        f.kit.function("fail()") {
            op(I.INIT, addClassPool("^test.Thrown"), addSignaturePool("()"))
            append(I.THROW)
        }
        f.kit.native("failViaNative()") { m ->
            val vm = m as? Mcvm ?: error("MCrafty VM 以外のモデルです")
            vm.invokeStatic("test.Test", "fail()")
        }
        f.kit.function {
            val entry = tryEntry()
            constInt(10); callTest("viaNative(I)I")
            op(I.TRY, entry.index)
            placeAnchor(entry.start)
            callTest("failViaNative()")
            placeAnchor(entry.end)
            append(I.RET)
            placeAnchor(entry.handler)
            op(I.ISINST, addClassPool("^test.Thrown")) // 入れ子の呼び出しの例外は元のオブジェクトとして届く
            append(I.RET)
        }
        f.kit.run()
        assertEquals(listOf(55, 1), f.kit.popInts())
        f.assertClean()
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// 補助
// ---------------------------------------------------------------------------------------------------------------------

/**
 * VM 全体の現在の try の記録数。記録を 1 つ作ってその番号（= 作る前の記録数）を読み、すぐに解放する（状態は変わらない）。
 * 上流に記録数を読む公開 API が無いため、公開の `markStacks` / `releaseStacks` で数える。
 */
private fun McvmMemory.liveRecords(): Int {
    val mark = try {
        markStacks()
    } catch (e: McvmMemoryException) {
        if (e.fault == MemoryFault.STACK_MARK_OVERFLOW) return config.maxStackMarks
        throw e
    }
    releaseStacks(mark)
    return mark.id
}

/** 命令 [op] とオペランド（可変長インデックス）を書き込む。 */
private fun FrameImage.op(op: Int, vararg indices: Int) {
    append(op)
    indices.forEach(::appendIndex)
}

/** `push_4` で Int [value] を積む命令を書き込む。 */
private fun FrameImage.constInt(value: Int) {
    append(I.PUSH_4)
    appendConst4(value)
}

/** 文字列プールに [value] を足し、`string` で積む命令を書き込む。 */
private fun FrameImage.constText(value: String) = op(I.STRING, addStringPool(value))

/** テスト用クラス `test.Test` の関数 [signature] を `fun` で呼ぶ命令を書き込む。 */
private fun FrameImage.callTest(signature: String) = op(I.FUN, addClassPool("^test.Test"), addSignaturePool(signature))

/** 例外テーブルの 1 項目の始点・終点・ハンドラーのアンカー番号と項目番号。 */
private class ScenarioEntry(val start: Int, val end: Int, val handler: Int, val index: Int)

/** 未配置のアンカー 3 つで例外テーブルの項目を 1 つ足す（位置は後で `placeAnchor` で置く）。 */
private fun FrameImage.tryEntry(): ScenarioEntry {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    return ScenarioEntry(start, end, handler, addExceptionHandler(start, end, handler))
}
