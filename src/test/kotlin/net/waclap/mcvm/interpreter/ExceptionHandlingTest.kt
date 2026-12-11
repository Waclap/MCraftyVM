// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.AllocationMeter
import net.waclap.mcvm.memory.McvmMemory
import net.waclap.mcvm.memory.McvmMemoryException
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.MemoryFault
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmInstance
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 例外の送出（要件 14.1, 14.2, 17.2）と、`try` / `tryend` による記録の作成と破棄（要件 14.5, 14.12–14.15, 14.17–14.19）。
 * 例外テーブルによる捕捉と巻き戻し（要件 14.3, 14.4, 14.6–14.8, 14.10, 14.11, 14.15, 14.16）。
 */
class ExceptionHandlingTest {
    private val kit = BytecodeTestKit()
    private val vm = kit.vm

    @Test
    fun `throw sends an arbitrary object as the exception`() {
        val payloadClass = vm.createClass("test.Payload")
        val fn = kit.function("test(^test.Payload)") {
            append(I.PUSH_1, 1, I.DROP_I) // throw を pc 3 に置く
            append(I.THROW)
            append(I.RET)
        }
        kit.confirm()
        val payload = payloadClass.newInstance()
        val e = kit.runFailing("test(^test.Payload)") { obj(payload) }
        assertSame(payload, e.exception)
        assertEquals("test.Payload", e.exceptionClassName)
        assertNull(e.exceptionMessage)
        assertSame(fn, e.originFunction)
        assertEquals(3, e.originPc)
        kit.assertDepths()
    }

    @Test
    fun `throw records its own origin instead of a previous one`() {
        val payloadClass = vm.createClass("test.Payload")
        val other = kit.function("other()") { append(0xF0) } // 未定義 opcode（pc 0）
        val fn = kit.function("test(^test.Payload)") {
            append(I.NULL_T, I.DROP_T) // throw を pc 2 に置く
            append(I.THROW)
            append(I.RET)
        }
        kit.confirm()
        val first = kit.runFailing("other()")
        assertSame(other, first.originFunction)
        assertEquals(0, first.originPc)

        val payload = payloadClass.newInstance()
        val e = kit.runFailing("test(^test.Payload)") { obj(payload) }
        assertSame(payload, e.exception)
        assertSame(fn, e.originFunction)
        assertEquals(2, e.originPc)
    }

    @Test
    fun `throw of a builtin exception object keeps the object and its message`() {
        val fn = kit.function("test(^mcvm.lang.Exception)") {
            append(I.NULL_O, I.DROP_O)
            append(I.THROW)
            append(I.RET)
        }
        kit.confirm()
        val builtin = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "made by test")
        val e = kit.runFailing("test(^mcvm.lang.Exception)") { obj(builtin) }
        assertSame(builtin, e.exception)
        kit.assertBuiltin(e, BuiltinExceptionKind.ARITHMETIC, "made by test")
        assertSame(fn, e.originFunction)
        assertEquals(2, e.originPc)
    }

    @Test
    fun `throw null is a null pointer exception at the throw`() {
        val fn = kit.function {
            append(I.NULL_O)
            append(I.THROW)
            append(I.RET)
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.NULL_POINTER, "throw")
        assertSame(fn, e.originFunction)
        assertEquals(1, e.originPc)
        kit.assertDepths()
    }

    @Test
    fun `throw on an empty object stack is invalid code`() {
        val fn = kit.function { append(I.THROW, I.RET) }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE)
        assertSame(fn, e.originFunction)
        assertEquals(0, e.originPc)
    }

    @Test
    fun `vm can run again after a throw`() {
        val payloadClass = vm.createClass("test.Payload")
        kit.function("test(^test.Payload)") { append(I.THROW) }
        kit.function("ok()") { append(I.PUSH_1, 5, I.RET) }
        kit.confirm()
        kit.runFailing("test(^test.Payload)") { obj(payloadClass.newInstance()) }
        kit.assertDepths()
        kit.run("ok()")
        assertEquals(listOf(5), kit.popInts())
    }

    // ---- try / tryend による記録の作成と破棄（要件 14.5, 14.12–14.15, 14.17–14.19） ----

    /** probe() が呼ばれた時点の [snapshot]（呼ばれた順）。 */
    private val probes = ArrayList<List<Int>>()

    /** 呼ばれた時点の記録数と現在のフレームの項目 0〜3 の記録の番号を [probes] に残すネイティブ関数 `probe()` を登録する。 */
    private fun installProbe(target: BytecodeTestKit = kit, sink: MutableList<List<Int>> = probes) =
        target.native("probe()") { sink += it.snapshot() }

    @Test
    fun `try records the positions of all eight stacks as the entry of the current frame`() {
        val atTry = ArrayList<List<Int>>()
        kit.native("check()") { m ->
            val mark = m.findStackMark(0)
            m.pushInt(9)
            m.pushLong(9L)
            m.pushString("x")
            m.pushObject(null)
            m.restoreStacks(mark)
            atTry += StackType.entries.map(m::stackDepth)
        }
        kit.function {
            emptyEntries(1)
            append(I.PUSH_1, 1, I.PUSH_1, 2, I.PUSH_1, 3, I.I2L)
            append(I.NULL_T, I.NULL_O, I.NULL_O, I.NULL_IA, I.NULL_LA, I.NULL_TA, I.NULL_OA)
            tryOp(I.TRY, 0)
            append(I.PUSH_1, 4, I.NULL_O) // 式の途中の try の後にさらに積む
            callTest("check()") // try の時点の位置へ戻すので、後から積んだ 4 と null は消える
            tryOp(I.TRYEND, 0)
            append(I.RET)
        }
        kit.run()
        // try の時点（Int 2・Long 1・String 1・Object 2・各配列 1）が記録されている（要件 14.5）
        assertEquals(listOf(listOf(2, 1, 1, 2, 1, 1, 1, 1)), atTry)
        assertEquals(listOf(1, 2), kit.popInts())
        assertEquals(0, vm.markCount())
    }

    @Test
    fun `try adds one record and tryend removes it`() {
        installProbe()
        kit.function {
            emptyEntries(1)
            callTest("probe()")
            tryOp(I.TRY, 0)
            callTest("probe()")
            tryOp(I.TRYEND, 0)
            callTest("probe()")
            append(I.RET)
        }
        kit.run()
        assertEquals(
            listOf(
                listOf(0, NONE, NONE, NONE, NONE),
                listOf(1, 0, NONE, NONE, NONE),
                listOf(0, NONE, NONE, NONE, NONE),
            ),
            probes,
        )
        kit.assertDepths()
    }

    @Test
    fun `try again on the same entry releases it and the later records before recording anew`() {
        installProbe()
        kit.function {
            emptyEntries(3)
            tryOp(I.TRY, 0)
            tryOp(I.TRY, 1)
            tryOp(I.TRY, 2)
            callTest("probe()")
            tryOp(I.TRY, 1) // 1 と後の 2 を破棄して 1 を記録し直す
            callTest("probe()")
            tryOp(I.TRY, 0) // 0 と後の 1 を破棄して 0 を記録し直す
            callTest("probe()")
            append(I.RET)
        }
        kit.run()
        assertEquals(
            listOf(
                listOf(3, 0, 1, 2, NONE),
                listOf(2, 0, 1, NONE, NONE),
                listOf(1, 0, NONE, NONE, NONE),
            ),
            probes,
        )
    }

    @Test
    fun `a loop repeating try without tryend keeps a single record even with a small limit`() {
        val loopKit = BytecodeTestKit(Mcvm.create(maxInstruction = Int.MAX_VALUE, maxStackMarks = 4))
        installProbe(loopKit)
        loopKit.function("test(I)") {
            emptyEntries(1)
            val loop = createAnchor()
            val end = createAnchor()
            placeAnchor(loop)
            tryOp(I.TRY, 0)
            append(I.DUP_I, I.SETF)
            append(I.JEL); appendIndex(end)
            append(I.PUSH_1, 1, I.ISUB)
            append(I.JMP); appendIndex(loop)
            placeAnchor(end)
            append(I.DROP_I)
            callTest("probe()")
            append(I.RET)
        }
        loopKit.run("test(I)") { int(10_000) }
        assertEquals(listOf(listOf(1, 0, NONE, NONE, NONE)), probes)
        loopKit.assertDepths()
    }

    @Test
    fun `tryend of an outer entry also releases the inner records`() {
        installProbe()
        kit.function {
            emptyEntries(3)
            tryOp(I.TRY, 0)
            tryOp(I.TRY, 1)
            tryOp(I.TRY, 2)
            tryOp(I.TRYEND, 1) // break 相当: 1 と内側の 2 をまとめて破棄
            callTest("probe()")
            tryOp(I.TRYEND, 2) // 既に無い内側の tryend は何もしない
            callTest("probe()")
            tryOp(I.TRYEND, 0)
            callTest("probe()")
            append(I.RET)
        }
        kit.run()
        assertEquals(
            listOf(
                listOf(1, 0, NONE, NONE, NONE),
                listOf(1, 0, NONE, NONE, NONE),
                listOf(0, NONE, NONE, NONE, NONE),
            ),
            probes,
        )
    }

    @Test
    fun `tryend without a record changes nothing`() {
        installProbe()
        kit.function {
            emptyEntries(2)
            tryOp(I.TRYEND, 0) // 記録が 1 つも無い
            callTest("probe()")
            tryOp(I.TRY, 0)
            append(I.PUSH_1, 5)
            tryOp(I.TRYEND, 1) // 項目 1 の記録は無い。項目 0 の記録とスタックは変わらない
            callTest("probe()")
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(listOf(0, NONE, NONE, NONE, NONE), listOf(1, 0, NONE, NONE, NONE)), probes)
        assertEquals(listOf(5), kit.popInts())
    }

    @Test
    fun `try and tryend with an entry index out of range are invalid code at the instruction`() {
        val cases = listOf(
            Triple(I.TRY, 1, 1), // 項目数 1 で $0 = 1
            Triple(I.TRYEND, 2, 1),
            Triple(I.TRY, 0, 0), // 例外テーブルが空
            Triple(I.TRYEND, 200, 1), // 2 バイトの $0
        )
        for ((op, entry, count) in cases) {
            val caseKit = BytecodeTestKit()
            val fn = caseKit.function {
                emptyEntries(count)
                append(I.NULL_T, I.DROP_T) // 命令を pc 2 に置く
                tryOp(op, entry)
                append(I.RET)
            }
            val e = caseKit.runFailing()
            caseKit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "entry $entry", "size $count")
            assertSame(fn, e.originFunction)
            assertEquals(2, e.originPc)
            assertEquals(0, caseKit.vm.markCount())
        }
    }

    @Test
    fun `an entry index out of range leaves the records unchanged`() {
        val fn = kit.function { emptyEntries(2); append(I.RET) }
        kit.confirm()
        vm.createFrame(fn)
        vm.beginTry(fn, 0, 0)
        vm.beginTry(fn, 1, 0)
        for (entry in listOf(2, -1, 100)) {
            assertFailsWith<VmThrow> { vm.beginTry(fn, entry, 0) }
            assertFailsWith<VmThrow> { vm.endTry(fn, entry, 0) }
        }
        assertEquals(listOf(2, 0, 1, NONE, NONE), vm.snapshot())
        vm.destroyFrame()
        assertEquals(0, vm.markCount())
    }

    @Test
    fun `try up to the record limit succeeds and one more is a stack overflow`() {
        val limitKit = BytecodeTestKit(Mcvm.create(maxStackMarks = 2))
        val sink = ArrayList<List<Int>>()
        installProbe(limitKit, sink)
        val fn = limitKit.function {
            emptyEntries(3)
            tryOp(I.TRY, 0)
            tryOp(I.TRY, 1) // 上限ちょうど
            callTest("probe()")
            tryOp(I.TRY, 1) // 上限でも同じ項目の再実行は解放してから記録するので成功する
            callTest("probe()")
            tryOp(I.TRY, 2) // 超過
            append(I.RET)
        }
        val e = limitKit.runFailing()
        assertEquals(listOf(listOf(2, 0, 1, NONE, NONE), listOf(2, 0, 1, NONE, NONE)), sink)
        limitKit.assertBuiltin(e, BuiltinExceptionKind.STACK_OVERFLOW)
        assertSame(fn, e.originFunction)
        assertEquals(fn.code.size - 3, e.originPc) // try $2（2 バイト）と ret（1 バイト）が末尾
        assertEquals(0, limitKit.vm.markCount())
    }

    @Test
    fun `an overflowing try leaves the existing records and the stacks unchanged`() {
        val limitVm = Mcvm.create(maxStackMarks = 2)
        val limitKit = BytecodeTestKit(limitVm)
        val fn = limitKit.function { emptyEntries(3); append(I.RET) }
        limitKit.confirm()
        limitVm.createFrame(fn)
        limitVm.pushInt(7)
        limitVm.pushObject(null)
        limitVm.beginTry(fn, 0, 0)
        limitVm.pushInt(8)
        limitVm.beginTry(fn, 1, 0)
        val depths = limitVm.depths()
        val e = assertFailsWith<McvmMemoryException> { limitVm.beginTry(fn, 2, 0) }
        assertEquals(MemoryFault.STACK_MARK_OVERFLOW, e.fault)
        assertEquals(depths, limitVm.depths())
        assertEquals(NONE, limitVm.findStackMark(2).id)
        assertEquals(0, limitVm.findStackMark(0).id)
        assertEquals(1, limitVm.findStackMark(1).id)
        limitVm.destroyFrame()
        assertEquals(listOf(7, 8), limitKit.popInts())
        limitKit.popObjects()
    }

    @Test
    fun `ret inside a try region removes only the records of the callee`() {
        installProbe()
        kit.function("callee()") {
            emptyEntries(1)
            callTest("probe()") // 呼び出し元の項目 0 の記録は見えない
            tryOp(I.TRY, 0)
            callTest("probe()")
            append(I.RET) // tryend なしで戻る
        }
        kit.function {
            emptyEntries(1)
            tryOp(I.TRY, 0)
            callTest("probe()")
            callTest("callee()")
            callTest("probe()")
            tryOp(I.TRYEND, 0)
            callTest("probe()")
            append(I.RET)
        }
        kit.run()
        assertEquals(
            listOf(
                listOf(1, 0, NONE, NONE, NONE),
                listOf(1, NONE, NONE, NONE, NONE),
                listOf(2, 1, NONE, NONE, NONE),
                listOf(1, 0, NONE, NONE, NONE), // 呼び出しの前後で記録数が変わらない
                listOf(0, NONE, NONE, NONE, NONE),
            ),
            probes,
        )
    }

    @Test
    fun `recursive frames of the same function keep their own records`() {
        installProbe()
        kit.function("rec(I)") {
            emptyEntries(1)
            val end = createAnchor()
            tryOp(I.TRY, 0)
            callTest("probe()")
            append(I.DUP_I, I.SETF)
            append(I.JEL); appendIndex(end)
            append(I.DUP_I, I.PUSH_1, 1, I.ISUB)
            callTest("rec(I)")
            placeAnchor(end)
            append(I.DROP_I)
            callTest("probe()")
            append(I.RET)
        }
        kit.run("rec(I)") { int(2) }
        assertEquals(
            listOf(
                listOf(1, 0, NONE, NONE, NONE),
                listOf(2, 1, NONE, NONE, NONE),
                listOf(3, 2, NONE, NONE, NONE),
                listOf(3, 2, NONE, NONE, NONE),
                listOf(2, 1, NONE, NONE, NONE),
                listOf(1, 0, NONE, NONE, NONE),
            ),
            probes,
        )
        kit.assertDepths()
    }

    @Test
    fun `records left by try are released when the activation ends`() {
        val payloadClass = vm.createClass("test.Payload")
        kit.function { emptyEntries(1); tryOp(I.TRY, 0); append(I.RET) }
        kit.function("fail(^test.Payload)") { emptyEntries(1); tryOp(I.TRY, 0); append(I.THROW) }
        kit.confirm()
        kit.run()
        assertEquals(0, vm.markCount())
        kit.runFailing("fail(^test.Payload)") { obj(payloadClass.newInstance()) }
        assertEquals(0, vm.markCount())
        kit.assertDepths()
    }

    @Test
    fun `a try and tryend loop does not allocate`() {
        // 1 回の呼び出しの中でカウントダウンにより本体を n 回繰り返す（入口の呼び出しの確保を計測に含めないため）
        val loopKit = BytecodeTestKit(Mcvm.create(maxInstruction = Int.MAX_VALUE, maxStackMarks = 4))
        loopKit.function("test(I)") {
            emptyEntries(2)
            val loop = createAnchor()
            val end = createAnchor()
            placeAnchor(loop)
            append(I.DUP_I, I.SETF)
            append(I.JEL); appendIndex(end)
            tryOp(I.TRY, 0)
            tryOp(I.TRY, 1)
            tryOp(I.TRYEND, 1)
            tryOp(I.TRYEND, 1) // 記録の無い tryend
            tryOp(I.TRY, 1)
            tryOp(I.TRY, 0) // tryend を通らない再実行
            append(I.PUSH_1, 1, I.ISUB)
            append(I.JMP); appendIndex(loop)
            placeAnchor(end)
            append(I.DROP_I, I.RET)
        }
        loopKit.confirm()
        val loopVm = loopKit.vm
        val bytes = AllocationMeter.allocatedBytes(iterations = 1, warmup = 20) {
            loopVm.pushInt(100_000)
            loopKit.testClass("test(I)")
        }
        loopKit.assertDepths()
        assertEquals(0, loopVm.markCount())
        assertTrue(bytes <= 4096, "allocated $bytes bytes")
    }

    // ---- 例外テーブルによる捕捉と巻き戻し（要件 14.3, 14.4, 14.6–14.8, 14.10, 14.11, 14.15, 14.16） ----

    /** 捕捉のテストで投げる任意のクラス（登録段階で作っておく）。 */
    private val thrownClass = vm.createClass("test.Thrown")

    /** [thrownClass] のオブジェクト。確定前なら先に確定する。 */
    private fun payload(): McvmObject {
        if (!vm.isConfirmed) kit.confirm()
        return thrownClass.newInstance()
    }

    @Test
    fun `the range includes its start anchor and excludes its end anchor`() {
        kit.function("atStart(^test.Thrown)") {
            val e = newEntry()
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            append(I.THROW) // 始点ちょうど
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.PUSH_1, 1, I.RET)
        }
        kit.function("beforeEnd(^test.Thrown)") {
            val e = newEntry()
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            append(I.NULL_T, I.DROP_T)
            append(I.THROW) // 終点の直前の命令
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.PUSH_1, 2, I.RET)
        }
        val atEnd = kit.function("atEnd(^test.Thrown)") {
            val e = newEntry()
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            append(I.NULL_T, I.DROP_T)
            placeAnchor(e.end)
            append(I.THROW) // 終点ちょうど（範囲外）
            append(I.RET)
            placeAnchor(e.handler)
            append(I.PUSH_1, 3, I.RET)
        }
        kit.confirm()
        val p1 = payload()
        kit.run("atStart(^test.Thrown)") { obj(p1) }
        assertEquals(listOf(1), kit.popInts())
        assertEquals(listOf<Any?>(null, p1), kit.popObjects())
        val p2 = payload()
        kit.run("beforeEnd(^test.Thrown)") { obj(p2) }
        assertEquals(listOf(2), kit.popInts())
        assertEquals(listOf<Any?>(null, p2), kit.popObjects())
        val p3 = payload()
        val e = kit.runFailing("atEnd(^test.Thrown)") { obj(p3) }
        assertSame(p3, e.exception)
        assertSame(atEnd, e.originFunction)
        assertEquals(0, vm.markCount())
        kit.assertDepths()
    }

    @Test
    fun `the first registered entry covering the position wins`() {
        installProbe()
        kit.function("test(^test.Thrown)") {
            val first = newEntry()
            val second = newEntry()
            tryOp(I.TRY, first.index)
            tryOp(I.TRY, second.index)
            placeAnchor(first.start)
            placeAnchor(second.start)
            append(I.THROW)
            placeAnchor(first.end)
            placeAnchor(second.end)
            append(I.RET)
            placeAnchor(first.handler)
            callTest("probe()") // 項目 0 の記録と後の項目 1 の記録が破棄されている
            append(I.PUSH_1, 10, I.RET)
            placeAnchor(second.handler)
            append(I.PUSH_1, 20, I.RET)
        }
        kit.run("test(^test.Thrown)") { obj(payload()) }
        assertEquals(listOf(10), kit.popInts())
        assertEquals(listOf(listOf(0, NONE, NONE, NONE, NONE)), probes)
        kit.popObjects()
    }

    @Test
    fun `findEntry follows the same rule as findHandler and does not allocate`() {
        val fn = kit.function {
            val a = createAnchor()
            val b = createAnchor()
            val c = createAnchor()
            val d = createAnchor()
            addExceptionHandler(b, c, a) // 項目 0: [2, 4)
            addExceptionHandler(a, d, d) // 項目 1: [0, 6)
            placeAnchor(a)
            append(I.NULL_T, I.DROP_T)
            placeAnchor(b)
            append(I.NULL_T, I.DROP_T)
            placeAnchor(c)
            append(I.NULL_T, I.DROP_T)
            placeAnchor(d)
            append(I.RET)
        }
        val empty = kit.function("empty()") { append(I.RET) }
        kit.confirm()
        assertEquals(listOf(1, 1, 0, 0, 1, 1, NO_ENTRY, NO_ENTRY), (0..7).map { findEntry(fn, it) })
        assertEquals(listOf(6, 6, 0, 0, 6, 6, -1, -1), (0..7).map { fn.findHandler(it) })
        assertEquals(NO_ENTRY, findEntry(empty, 0))
        var sink = 0
        val bytes = AllocationMeter.allocatedBytes(iterations = 100_000) { sink += findEntry(fn, 5) }
        assertTrue(sink != 0)
        assertTrue(bytes <= 4096, "allocated $bytes bytes")
    }

    @Test
    fun `an exception from a callee is caught at the call instruction of the caller`() {
        kit.function("boom(^test.Thrown)") { append(I.THROW) }
        kit.function("test(^test.Thrown)") {
            val e = newEntry()
            append(I.PUSH_1, 7) // 式の途中
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            callTest("boom(^test.Thrown)")
            placeAnchor(e.end) // 戻り先（呼び出し命令の直後）が終点でも、呼び出し命令の位置で判定する
            append(I.RET)
            placeAnchor(e.handler)
            append(I.PUSH_1, 2, I.RET)
        }
        val p = payload()
        kit.run("test(^test.Thrown)") { obj(p) }
        assertEquals(listOf(7, 2), kit.popInts())
        // 呼び出し先が取り出した引数の位置は null として戻り、その上に例外が積まれる（要件 14.6）
        assertEquals(listOf<Any?>(null, p), kit.popObjects())
        assertEquals(0, vm.frameDepth)
    }

    @Test
    fun `a region starting at the return address does not cover the call`() {
        val boom = kit.function("boom(^test.Thrown)") { append(I.THROW) }
        kit.function("test(^test.Thrown)") {
            val e = newEntry()
            tryOp(I.TRY, e.index)
            callTest("boom(^test.Thrown)")
            placeAnchor(e.start)
            append(I.NULL_T, I.DROP_T)
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.RET)
        }
        val p = payload()
        val e = kit.runFailing("test(^test.Thrown)") { obj(p) }
        assertSame(p, e.exception)
        assertSame(boom, e.originFunction) // 伝播では発生位置を更新しない
        assertEquals(0, e.originPc)
        kit.assertDepths()
    }

    @Test
    fun `a try in the middle of an expression keeps earlier values and restores all eight stacks`() {
        kit.function("test(^test.Thrown)") {
            val e = newEntry()
            append(I.PUSH_1, 1, I.PUSH_1, 2, I.I2L, I.NULL_T, I.NULL_IA)
            tryOp(I.TRY, e.index) // Int 1・Long 1・String 1・Object 1・IntArray 1
            placeAnchor(e.start)
            append(I.PUSH_1, 3, I.NULL_T, I.NULL_LA, I.NULL_TA, I.NULL_OA, I.DUP_O)
            append(I.THROW)
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.RET)
        }
        val p = payload()
        kit.run("test(^test.Thrown)") { obj(p) }
        kit.assertDepths(int = 1, long = 1, string = 1, obj = 2, intArray = 1)
        assertEquals(listOf(1), kit.popInts())
        assertEquals(listOf(2L), kit.popLongs())
        assertEquals(listOf<Any?>(p, p), kit.popObjects())
        vm.popString()
        vm.popIntArray()
    }

    @Test
    fun `values taken below the try position come back as null after the catch`() {
        kit.function("test(^test.Thrown)") {
            val e = newEntry()
            append(I.PUSH_1, 1, I.PUSH_1, 2, I.NULL_T, I.NULL_O, I.DROP_O)
            append(I.STRING); appendIndex(addStringPool("kept"))
            tryOp(I.TRY, e.index) // Int 2・String 2・Object 1
            placeAnchor(e.start)
            append(I.DROP_I, I.DROP_I, I.DROP_T, I.DROP_T)
            append(I.THROW) // Object 0
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.RET)
        }
        val p = payload()
        kit.run("test(^test.Thrown)") { obj(p) }
        kit.assertDepths(int = 2, string = 2, obj = 2)
        assertEquals(listOf<String?>(null, null), kit.popStrings())
        assertEquals(listOf<Any?>(null, p), kit.popObjects())
        kit.popInts() // Int / Long の値は不定
    }

    @Test
    fun `a full object stack after restoring makes a stack overflow that propagates to the caller`() {
        val smallKit = BytecodeTestKit(Mcvm.create(objectStackSize = 2))
        val smallVm = smallKit.vm
        val smallThrown = smallVm.createClass("test.Thrown")
        smallKit.function("inner(^test.Thrown)") {
            val e = newEntry()
            append(I.NULL_O) // [p, null] で満杯
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            append(I.DROP_O)
            append(I.THROW) // pc 4。戻すと [null, null] で積めない
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.PUSH_1, 9, I.RET) // 実行されない
        }
        smallKit.function("test(^test.Thrown)") {
            val e = newEntry()
            tryOp(I.TRY, e.index) // Object 1
            placeAnchor(e.start)
            callTest("inner(^test.Thrown)")
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.RET)
        }
        smallKit.function("alone(^test.Thrown)") {
            val e = newEntry()
            append(I.NULL_O)
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            append(I.DROP_O, I.THROW)
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.RET)
        }
        smallKit.confirm()
        smallKit.run("test(^test.Thrown)") { obj(smallThrown.newInstance()) }
        val objects = smallKit.popObjects()
        assertEquals(2, objects.size)
        assertNull(objects[0])
        val overflow = objects[1]
        assertTrue(overflow != null && overflow.mcvmClass === smallVm.builtins[BuiltinExceptionKind.STACK_OVERFLOW])
        assertTrue("entry 0" in (smallVm.builtins.messageOf(overflow) ?: ""))
        assertEquals(listOf<Int>(), smallKit.popInts()) // 呼び出し先のハンドラー（9 を積む）は実行されない
        assertEquals(0, smallVm.markCount())
        // 入口フレームで積めなければ VM の外へスタック溢れとして伝わる
        val e = smallKit.runFailing("alone(^test.Thrown)") { obj(smallThrown.newInstance()) }
        smallKit.assertBuiltin(e, BuiltinExceptionKind.STACK_OVERFLOW, "no room for the exception")
        assertEquals(0, smallVm.markCount())
        smallKit.assertDepths()
    }

    @Test
    fun `entering a region without try is invalid code naming the entry and the exception class`() {
        val fn = kit.function("noTry(^test.Thrown)") {
            val e = newEntry()
            val unused = newEntry()
            tryOp(I.TRY, unused.index) // 別の項目の記録はある
            placeAnchor(unused.start)
            placeAnchor(unused.end)
            placeAnchor(unused.handler)
            append(I.NULL_T, I.DROP_T)
            placeAnchor(e.start)
            append(I.THROW) // pc 4
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.PUSH_1, 1, I.RET)
        }
        kit.function("test(^test.Thrown)") {
            val e = newEntry()
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            callTest("noTry(^test.Thrown)")
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.RET)
        }
        kit.confirm()
        val e = kit.runFailing("noTry(^test.Thrown)") { obj(payload()) }
        kit.assertBuiltin(
            e,
            BuiltinExceptionKind.INVALID_CODE,
            "no active try record for exception table entry 0 (caught test.Thrown)",
        )
        assertSame(fn, e.originFunction)
        assertEquals(4, e.originPc)
        assertEquals(0, vm.markCount())
        kit.assertDepths()
        // 呼び出し元では置き換えた不正コード例外を捕捉できる
        kit.run("test(^test.Thrown)") { obj(payload()) }
        val objects = kit.popObjects()
        val caught = objects.last()
        assertTrue(caught != null && caught.mcvmClass === vm.builtins[BuiltinExceptionKind.INVALID_CODE])
        assertEquals(listOf<Int>(), kit.popInts())
    }

    @Test
    fun `an inner handler rethrows to the outer entry`() {
        installProbe()
        kit.function("test(^test.Thrown)") {
            val inner = newEntry() // 内側を先に登録する
            val outer = newEntry()
            tryOp(I.TRY, outer.index)
            placeAnchor(outer.start)
            tryOp(I.TRY, inner.index)
            placeAnchor(inner.start)
            append(I.THROW)
            placeAnchor(inner.end)
            placeAnchor(inner.handler) // 外側の区間の中
            callTest("probe()")
            append(I.PUSH_1, 1)
            append(I.THROW) // 再送出
            placeAnchor(outer.end)
            append(I.RET)
            placeAnchor(outer.handler)
            callTest("probe()")
            append(I.PUSH_1, 2, I.RET)
        }
        val p = payload()
        kit.run("test(^test.Thrown)") { obj(p) }
        assertEquals(
            listOf(
                listOf(1, NONE, 0, NONE, NONE), // 内側の記録は破棄され、外側の記録は残る
                listOf(0, NONE, NONE, NONE, NONE),
            ),
            probes,
        )
        assertEquals(listOf(2), kit.popInts()) // 外側の try の時点へ戻るので 1 は消える
        assertEquals(listOf<Any?>(null, p), kit.popObjects())
    }

    @Test
    fun `a loop of try without tryend restores the position of the last try`() {
        installProbe()
        kit.function("test(^test.Thrown)", varSize = 1) {
            val e = newEntry()
            val loop = createAnchor()
            append(I.PUSH_1, 3, I.STORE); appendIndex(0)
            placeAnchor(loop)
            append(I.PUSH_1, 7) // 1 周ごとに 1 つ増える
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            append(I.LOAD); appendIndex(0)
            append(I.PUSH_1, 1, I.ISUB, I.DUP_I, I.STORE); appendIndex(0)
            append(I.SETF, I.JIF); appendIndex(loop)
            callTest("probe()")
            append(I.THROW)
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            callTest("probe()")
            append(I.RET)
        }
        val p = payload()
        kit.run("test(^test.Thrown)") { obj(p) }
        assertEquals(listOf(7, 7, 7), kit.popInts())
        assertEquals(listOf<Any?>(null, p), kit.popObjects())
        assertEquals(listOf(listOf(1, 0, NONE, NONE, NONE), listOf(0, NONE, NONE, NONE, NONE)), probes)
    }

    @Test
    fun `unwinding a frame with records drops them and restores the record of the caller`() {
        installProbe()
        kit.function("callee(^test.Thrown)") {
            emptyEntries(1)
            tryOp(I.TRY, 0)
            append(I.PUSH_1, 5)
            callTest("probe()")
            append(I.THROW) // 項目 0 の範囲外
        }
        kit.function("test(^test.Thrown)") {
            val e = newEntry()
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            callTest("probe()")
            callTest("callee(^test.Thrown)")
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            callTest("probe()")
            append(I.RET)
        }
        kit.run("test(^test.Thrown)") { obj(payload()) }
        assertEquals(
            listOf(
                listOf(1, 0, NONE, NONE, NONE),
                listOf(2, 1, NONE, NONE, NONE),
                listOf(0, NONE, NONE, NONE, NONE),
            ),
            probes,
        )
        assertEquals(listOf<Int>(), kit.popInts()) // 呼び出し先の 5 は消える
        kit.popObjects()
        assertEquals(0, vm.frameDepth)
    }

    @Test
    fun `records return to the count before the call after an exception leaves the vm`() {
        val counts = ArrayList<Int>()
        kit.function("inner(^test.Thrown)") {
            emptyEntries(2)
            tryOp(I.TRY, 0)
            tryOp(I.TRY, 1)
            append(I.THROW)
        }
        kit.native("nested()") { m ->
            counts += vm.markCount()
            val failure = assertFailsWith<McvmRuntimeException> {
                m.pushObject(payload())
                kit.testClass("inner(^test.Thrown)")
            }
            assertSame(thrownClass, (failure.exception as? McvmInstance)?.mcvmClass)
            counts += vm.markCount()
        }
        kit.function {
            emptyEntries(1)
            tryOp(I.TRY, 0)
            callTest("nested()")
            tryOp(I.TRYEND, 0)
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(1, 1), counts)
        assertEquals(0, vm.markCount())
        kit.assertDepths()
    }

    @Test
    fun `builtin native and command exceptions are caught by the same table`() {
        vm.commandExecutor = McvmCommandExecutor { throw McvmCommandException("nope") }
        kit.native("fail()") { throw IllegalStateException("native boom") }
        val kinds = listOf(
            BuiltinExceptionKind.ARITHMETIC,
            BuiltinExceptionKind.NULL_POINTER,
            BuiltinExceptionKind.NATIVE_ERROR,
            BuiltinExceptionKind.COMMAND,
        )
        kinds.forEachIndexed { i, kind ->
            kit.function("case$i()") {
                val e = newEntry()
                tryOp(I.TRY, e.index)
                placeAnchor(e.start)
                when (kind) {
                    BuiltinExceptionKind.ARITHMETIC -> append(I.PUSH_1, 1, I.PUSH_1, 0, I.IDIV)
                    BuiltinExceptionKind.NULL_POINTER -> append(I.NULL_O, I.THROW)
                    BuiltinExceptionKind.NATIVE_ERROR -> callTest("fail()")
                    else -> { append(I.RUND); appendIndex(addStringPool("say x")) }
                }
                placeAnchor(e.end)
                append(I.RET)
                placeAnchor(e.handler)
                append(I.RET)
            }
        }
        kit.confirm()
        kinds.forEachIndexed { i, kind ->
            kit.run("case$i()")
            val objects = kit.popObjects()
            assertEquals(1, objects.size, "case $kind")
            assertSame(vm.builtins[kind], objects[0]?.mcvmClass, "case $kind")
            kit.assertDepths()
        }
    }

    @Test
    fun `an object thrown from a nested call inside a native is caught by the original object`() {
        kit.function("inner(^test.Thrown)") { append(I.THROW) }
        val thrown = ArrayList<McvmObject>()
        kit.native("bridge()") { m ->
            val p = thrownClass.newInstance()
            thrown += p
            m.pushObject(p)
            kit.testClass("inner(^test.Thrown)")
        }
        kit.function {
            val e = newEntry()
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            callTest("bridge()")
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.RET)
        }
        kit.run()
        assertEquals(1, thrown.size)
        assertEquals(listOf<Any?>(thrown[0]), kit.popObjects())
    }

    @Test
    fun `a stack overflow of init after the two objects are inserted is caught at the try position`() {
        val smallKit = BytecodeTestKit(Mcvm.create(maxFrameDepth = 1))
        smallKit.function("()") { append(I.RET) }
        smallKit.function("test(^test.Test)") {
            val e = newEntry()
            tryOp(I.TRY, e.index) // Object 1
            placeAnchor(e.start)
            append(I.INIT); appendIndex(addClassPool("^test.Test")); appendIndex(addSignaturePool("()"))
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.RET)
        }
        smallKit.confirm()
        val receiver = smallKit.testClass.newInstance()
        smallKit.run("test(^test.Test)") { obj(receiver) }
        val objects = smallKit.popObjects()
        assertEquals(2, objects.size) // 差し込まれた 2 つは消え、引数と例外だけが残る
        assertSame(receiver, objects[0])
        assertSame(smallKit.vm.builtins[BuiltinExceptionKind.STACK_OVERFLOW], objects[1]?.mcvmClass)
    }

    @Test
    fun `a class initialization failure is caught as a class init exception`() {
        val a = vm.createClass("test.A")
        a.createNativeClassInitializer().setProcess { throw IllegalStateException("bad init") }
        kit.native("f()", owner = a) {}
        kit.function {
            val e = newEntry()
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            append(I.FUN); appendIndex(addClassPool("^test.A")); appendIndex(addSignaturePool("f()"))
            placeAnchor(e.end)
            append(I.RET)
            placeAnchor(e.handler)
            append(I.RET)
        }
        kit.run()
        val objects = kit.popObjects()
        assertEquals(1, objects.size)
        val caught = objects[0]
        assertSame(vm.builtins[BuiltinExceptionKind.CLASS_INIT], caught?.mcvmClass)
        assertTrue("bad init" in (caught?.let(vm.builtins::messageOf) ?: ""))
    }

    @Test
    fun `the flag is not changed by a catch`() {
        val flags = ArrayList<Boolean>()
        kit.native("flag()") { flags += vm.flag }
        kit.native("boom()") { throw IllegalStateException("x") }
        for (value in listOf(1, 0)) {
            kit.function("test$value()") {
                val e = newEntry()
                append(I.PUSH_1, value, I.SETF)
                tryOp(I.TRY, e.index)
                placeAnchor(e.start)
                callTest("boom()")
                placeAnchor(e.end)
                append(I.RET)
                placeAnchor(e.handler)
                callTest("flag()")
                append(I.DROP_O, I.RET)
            }
        }
        kit.run("test1()")
        kit.run("test0()")
        assertEquals(listOf(true, false), flags)
        kit.assertDepths()
    }

    @Test
    fun `language try catch finally compiles to catch and rethrow`() {
        val log = ArrayList<String>()
        val myError = vm.createClass("test.MyError")
        val other = vm.createClass("test.Other")
        for (name in listOf("body", "caught", "finally")) kit.native("$name()") { log += name }
        kit.native("catchFails()") { throw IllegalStateException("in catch") }
        // try { body(); throw x } catch (e: MyError) { caught(); [catchFails()] } finally { finally() }
        fun FrameImage.compile(failInCatch: Boolean) {
            val tryEntry = newEntry() // 項目 0: try 本体 → catch
            val catchEntry = newEntry() // 項目 1: catch 本体 → finally して再送出
            val rethrow = createAnchor()
            val done = createAnchor()
            append(I.POP_O); appendIndex(0) // 投げるオブジェクトをホルダーへ移す
            append(I.STORE); appendIndex(0) // Var[0] = ホルダー番号
            tryOp(I.TRY, tryEntry.index)
            placeAnchor(tryEntry.start)
            callTest("body()")
            append(I.PUSH_O); appendIndex(0)
            append(I.THROW)
            placeAnchor(tryEntry.end)
            tryOp(I.TRYEND, tryEntry.index)
            callTest("finally()")
            append(I.JMP); appendIndex(done)
            placeAnchor(tryEntry.handler) // Object: [例外]
            append(I.DUP_O, I.ISINST); appendIndex(addClassPool("^test.MyError"))
            append(I.SETF, I.JEL); appendIndex(rethrow)
            tryOp(I.TRY, catchEntry.index)
            placeAnchor(catchEntry.start)
            callTest("caught()")
            if (failInCatch) callTest("catchFails()")
            placeAnchor(catchEntry.end)
            tryOp(I.TRYEND, catchEntry.index)
            append(I.DROP_O)
            callTest("finally()")
            append(I.JMP); appendIndex(done)
            placeAnchor(catchEntry.handler) // Object: [元の例外, 新しい例外]
            placeAnchor(rethrow)
            callTest("finally()")
            append(I.THROW)
            placeAnchor(done)
            append(I.RET)
        }
        kit.function("run(^test.Thrown)", varSize = 1, objectHolderSize = 1) { compile(failInCatch = false) }
        kit.function("runFailingCatch(^test.Thrown)", varSize = 1, objectHolderSize = 1) { compile(failInCatch = true) }
        kit.confirm()

        kit.run("run(^test.Thrown)") { obj(myError.newInstance()) }
        assertEquals(listOf("body", "caught", "finally"), log)
        kit.assertDepths()

        log.clear()
        val o = other.newInstance()
        val e1 = kit.runFailing("run(^test.Thrown)") { obj(o) }
        assertSame(o, e1.exception)
        assertEquals(listOf("body", "finally"), log)
        kit.assertDepths()

        log.clear()
        val e2 = kit.runFailing("runFailingCatch(^test.Thrown)") { obj(myError.newInstance()) }
        kit.assertBuiltin(e2, BuiltinExceptionKind.NATIVE_ERROR, "in catch")
        assertEquals(listOf("body", "caught", "finally"), log)
        assertEquals(0, vm.markCount())
        kit.assertDepths()
    }

    @Test
    fun `unwind without a matching entry leaves the entry frame records and stacks unchanged`() {
        val fn = kit.function { emptyEntries(2); append(I.RET) }
        kit.confirm()
        vm.createFrame(fn)
        vm.pushInt(1)
        vm.beginTry(fn, 0, 0)
        vm.pushObject(null)
        vm.beginTry(fn, 1, 0)
        val depths = vm.depths()
        val p = payload()
        assertSame(p, vm.unwind(p, 0, vm.frameDepth))
        assertEquals(depths, vm.depths())
        assertEquals(listOf(2, 0, 1, NONE, NONE), vm.snapshot())
        assertEquals(1, vm.frameDepth)
        vm.destroyFrame()
        vm.popObject()
        vm.popInt()
    }
}

/** 記録が無いことを表す目印の番号（`StackMark.NONE` の番号）。 */
private const val NONE = -1

/**
 * 例外テーブルに、範囲が空でハンドラーも同じ位置の項目を [count] 個足す（記録の作成・破棄だけを検査するため、捕捉はしない）。
 */
private fun FrameImage.emptyEntries(count: Int) = repeat(count) {
    val anchor = createAnchor()
    placeAnchor(anchor)
    addExceptionHandler(anchor, anchor, anchor)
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

/**
 * VM 全体の現在の記録数。記録を 1 つ作ってその番号（= 作る前の記録数）を読み、すぐに解放する（状態は変わらない）。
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

/** 現在の記録数と、現在のフレームにおける項目 0〜3 の記録の番号（無ければ [NONE]）。 */
private fun McvmMemory.snapshot(): List<Int> = listOf(markCount()) + (0..3).map { findStackMark(it).id }

/** 例外テーブルの 1 項目の始点・終点・ハンドラーのアンカー番号と項目番号。 */
private class Entry(val start: Int, val end: Int, val handler: Int, val index: Int)

/** 未配置のアンカー 3 つで例外テーブルの項目を 1 つ足す（位置は後で `placeAnchor` で置く）。 */
private fun FrameImage.newEntry(): Entry {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    return Entry(start, end, handler, addExceptionHandler(start, end, handler))
}
