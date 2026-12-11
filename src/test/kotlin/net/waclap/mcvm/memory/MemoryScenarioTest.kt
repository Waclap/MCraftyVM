// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 呼び出し・例外捕捉・初期化を通した統合シナリオ（タスク 5.2。要件 3.7, 5.2, 6.2, 6.6, 8.2, 8.5, 8.9, 11.1, 12.3, 13.1）。
 *
 * インタプリタやクラスモデルは使わず、vm-memory の公開操作とテスト用の [FrameLayout] だけで
 * 関数呼び出し（createFrame / destroyFrame）と try-catch（タグ付きの記録・検索・復元・解放）を模す。
 */
class MemoryScenarioTest {
    /** テスト用の関数定義。省略した領域は 0。 */
    private class Layout(
        override val varListSize: Int = 0,
        override val longHolderSize: Int = 0,
        override val stringHolderSize: Int = 0,
        override val objectHolderSize: Int = 0,
        override val intArrayHolderSize: Int = 0,
        override val longArrayHolderSize: Int = 0,
        override val stringArrayHolderSize: Int = 0,
        override val objectArrayHolderSize: Int = 0,
    ) : FrameLayout

    /** 例外オブジェクト役の McvmObject。 */
    private class Thrown(val message: String) : McvmObject()

    private class Obj : McvmObject()

    private val config = McvmConfig(
        intStackSize = 32,
        longStackSize = 32,
        stringStackSize = 32,
        objectStackSize = 32,
        intArrayStackSize = 32,
        longArrayStackSize = 32,
        stringArrayStackSize = 32,
        objectArrayStackSize = 32,
        varListSize = 64,
        longHolderSize = 64,
        stringHolderSize = 64,
        objectHolderSize = 64,
        intArrayHolderSize = 64,
        longArrayHolderSize = 64,
        stringArrayHolderSize = 64,
        objectArrayHolderSize = 64,
        maxFrameDepth = 8,
        maxStackMarks = 16,
    )

    private val outerLayout = Layout(varListSize = 3, longHolderSize = 2, stringHolderSize = 2, objectHolderSize = 1, stringArrayHolderSize = 1)
    private val middleLayout = Layout(varListSize = 2, longHolderSize = 1, stringHolderSize = 1, objectHolderSize = 2, intArrayHolderSize = 1)
    private val innerLayout = Layout(varListSize = 4, longHolderSize = 3, stringHolderSize = 2, objectHolderSize = 1, longArrayHolderSize = 1)

    /** 8 種のスタックの要素数のスナップショット。 */
    private val McvmMemory.depths: List<Int>
        get() = StackType.entries.map(::stackDepth)

    /** 8 種のスタックそれぞれに [count] 個ずつ積む（参照型は非 null）。 */
    private fun McvmMemory.pushEach(count: Int, label: String) {
        repeat(count) {
            pushInt(it)
            pushLong(it.toLong())
            pushString("$label$it")
            pushObject(Obj())
            pushIntArray(IntArray(1))
            pushLongArray(LongArray(1))
            pushStringArray(arrayOfNulls(1))
            pushObjectArray(arrayOfNulls(1))
        }
    }

    /** [action] が [fault] の異常を通知し、その前後で 8 スタックの要素数・フレーム・ネスト数が変わらないことを確かめる。 */
    private fun McvmMemory.expectFaultKeepingState(fault: MemoryFault, action: McvmMemory.() -> Unit) {
        val depthsBefore = depths
        val frameBefore = currentFrame
        val nestBefore = frameDepth
        val e = assertFailsWith<McvmMemoryException> { action() }
        assertEquals(fault, e.fault)
        assertEquals(depthsBefore, depths)
        assertSame(frameBefore, currentFrame)
        assertEquals(nestBefore, frameDepth)
    }

    // ---- シナリオ 1: 3 段の入れ子呼び出し（要件 5.2, 6.2, 6.6） ----

    /** 3 段の入れ子呼び出しを実行し、各段の値が戻り後も呼び出し元で保たれることを確かめる。 */
    private fun McvmMemory.runNestedCalls() {
        val outer = createFrame(outerLayout)
        vars[0] = 100
        vars[2] = 102
        longHolder[1] = 1_001L
        stringHolder[0] = "outer"
        val outerObj = Obj()
        objectHolder[0] = outerObj
        outer.pc = 7

        val middle = createFrame(middleLayout)
        assertEquals(0, middle.pc)
        vars[0] = 200
        vars[1] = 201
        longHolder[0] = 2_000L
        stringHolder[0] = "middle"
        val middleInts = intArrayOf(2, 0, 1)
        intArrayHolder[0] = middleInts
        middle.pc = 13

        val inner = createFrame(innerLayout)
        assertEquals(3, frameDepth)
        // 内側の書き込みは呼び出し元の範囲を壊さない（ベースが呼び出し元のサイズだけ進んでいる）
        for (n in 0 until innerLayout.varListSize) vars[n] = 300 + n
        for (n in 0 until innerLayout.longHolderSize) longHolder[n] = 3_000L + n
        stringHolder[0] = "inner0"
        stringHolder[1] = "inner1"
        objectHolder[0] = Obj()
        longArrayHolder[0] = longArrayOf(3L)
        inner.pc = 21
        assertEquals(303, vars[3])
        assertEquals("inner1", stringHolder[1])

        // 内側から戻る → 中段の値と pc が保たれている
        destroyFrame()
        assertSame(middle, currentFrame)
        assertEquals(2, frameDepth)
        assertEquals(13, middle.pc)
        assertEquals(200, vars[0])
        assertEquals(201, vars[1])
        assertEquals(2_000L, longHolder[0])
        assertEquals("middle", stringHolder[0])
        assertSame(middleInts, intArrayHolder[0])

        // 中段から戻る → 外側の値と pc が保たれている
        destroyFrame()
        assertSame(outer, currentFrame)
        assertEquals(1, frameDepth)
        assertEquals(7, outer.pc)
        assertEquals(100, vars[0])
        assertEquals(102, vars[2])
        assertEquals(1_001L, longHolder[1])
        assertEquals("outer", stringHolder[0])
        assertSame(outerObj, objectHolder[0])

        // 同じ深さでもう一度呼ぶと、破棄済みの参照ホルダーは null に戻っている（要件 6.5）
        createFrame(middleLayout)
        assertNull(stringHolder[0])
        assertNull(objectHolder[1])
        assertNull(intArrayHolder[0])
        destroyFrame()
        assertEquals("outer", stringHolder[0])

        destroyFrame()
        assertNull(currentFrame)
        assertEquals(0, frameDepth)
    }

    @Test
    fun `3 段の入れ子呼び出しで各段のホルダーの値が戻り後も呼び出し元で保たれる`() {
        McvmMemory(config).runNestedCalls()
    }

    // ---- シナリオ 2: 例外捕捉（要件 8.2, 8.5, 8.9, 12.3） ----

    /**
     * 外側の try（タグ [TRY_TAG]）→ 内側の呼び出しで値を積み、内側でも同じタグの try を作る →
     * 内側で異常 → 内側フレームを破棄して巻き戻す → 外側の try をタグで引き、復元・解放して例外オブジェクトを積む。
     */
    private fun McvmMemory.runCatchAcrossCall() {
        createFrame(outerLayout)
        vars[0] = 42
        stringHolder[1] = "kept"
        pushInt(10)
        pushString("below-try")

        // try {
        val outerTry = markStacks(TRY_TAG)
        val depthsAtOuterTry = depths
        // 呼び出しの引数
        pushInt(1)
        pushString("arg")
        pushObject(Obj())

        createFrame(innerLayout)
        pushEach(2, "inner")
        // 内側の関数の try { : 同じタグでも検索で返るのは現在フレームの記録
        val innerTry = markStacks(TRY_TAG)
        assertEquals(innerTry, findStackMark(TRY_TAG))
        pushEach(1, "innerTry")

        // 内側で異常が起きる。異常は状態を変えない（要件 12.3）
        expectFaultKeepingState(MemoryFault.LOCAL_INDEX_OUT_OF_RANGE) { vars[innerLayout.varListSize] = 1 }
        expectFaultKeepingState(MemoryFault.LOCAL_INDEX_OUT_OF_RANGE) { stringHolder[-1] }

        // 内側の try では捕捉しない（例: 型が合わない）→ 内側フレームを破棄して巻き戻す。内側の記録は無効になる（要件 8.5）
        destroyFrame()
        expectFaultKeepingState(MemoryFault.INVALID_STACK_MARK) { restoreStacks(innerTry) }

        // 外側の catch: タグで外側の記録を引く（要件 8.9）
        val found = findStackMark(TRY_TAG)
        assertEquals(outerTry, found)
        restoreStacks(found)
        releaseStacks(found)

        // スタックが記録時に戻り（要件 8.2）、記録より上の参照は取り除かれている
        assertEquals(depthsAtOuterTry, depths)
        assertNull(stringStack[depthsAtOuterTry[StackType.STRING.ordinal]])
        assertNull(objectStack[depthsAtOuterTry[StackType.OBJECT.ordinal]])
        assertEquals("below-try", peekString())
        assertEquals(10, peekInt())
        assertTrue(findStackMark(TRY_TAG).isNone)

        // 例外オブジェクトを積んで catch 節を継続できる
        val thrown = Thrown("boom")
        pushObject(thrown)
        assertSame(thrown, peekObject())
        val caught = popObject()
        assertSame(thrown, caught)
        assertEquals("boom", (caught as? Thrown)?.message)

        // 外側フレームのローカルは巻き戻しの影響を受けない
        assertEquals(42, vars[0])
        assertEquals("kept", stringHolder[1])

        // catch 後の通常処理
        pushInt(popInt() + vars[0])
        assertEquals(52, popInt())
        assertEquals("below-try", popString())
        destroyFrame()
        assertEquals(List(StackType.entries.size) { 0 }, depths)
    }

    @Test
    fun `外側でタグ付き記録を作り内側の異常後にタグで引いて復元すると記録時に戻り例外オブジェクトを積める`() {
        McvmMemory(config).runCatchAcrossCall()
    }

    // ---- シナリオ 3: memo の実行例（要件 3.7, 11.1） ----

    /** memo の実行例: 引数を String 配列に入れて積み、main 相当のフレームで同じ配列を受け取る。 */
    private fun McvmMemory.runMemoExample(args: Array<String>) {
        val array = createStringArray(args.size)
        assertEquals(0, stackDepth(StackType.STRING_ARRAY), "createStringArray does not push")
        for ((index, arg) in args.withIndex()) {
            array[index] = arg
        }
        pushStringArray(array)
        assertEquals(1, stackDepth(StackType.STRING_ARRAY))

        // invokeStatic("main([T)") 相当: 関数定義でフレームを生成し、引数をホルダーへ受け取る
        val main = Layout(stringArrayHolderSize = 1, varListSize = 1)
        createFrame(main)
        stringArrayHolder[0] = popStringArray()
        val received = stringArrayHolder[0]
        assertSame(array, received)
        assertEquals(args.toList(), received?.toList())
        vars[0] = received?.size ?: -1
        assertEquals(args.size, vars[0])

        destroyFrame()
        assertEquals(0, stackDepth(StackType.STRING_ARRAY))
        assertNull(currentFrame)
    }

    @Test
    fun `memo の実行例のとおり String 配列を作って値を入れフレーム生成後に同じ配列を取り出せる`() {
        McvmMemory(config).runMemoExample(arrayOf("pos[", "1", "]"))
    }

    // ---- シナリオ 4: 異常の後の状態保持と初期化後の再実行（要件 12.3, 13.1） ----

    @Test
    fun `異常の後も状態が保たれ初期化後に同じシナリオを再び実行できる`() {
        val vm = McvmMemory(config)
        vm.runNestedCalls()
        vm.runCatchAcrossCall()
        vm.runMemoExample(arrayOf("a", "b"))

        // 実行の途中（フレーム・記録・積まれた値がある）で異常が起きて中断した状態を作る
        vm.createFrame(outerLayout)
        vm.stringHolder[0] = "interrupted"
        vm.pushEach(2, "pending")
        vm.markStacks(TRY_TAG)
        vm.createFrame(innerLayout)
        vm.markStacks()
        vm.pushEach(1, "deep")
        with(vm) {
            expectFaultKeepingState(MemoryFault.AREA_EXHAUSTED) { createFrame(Layout(varListSize = config.varListSize)) }
            expectFaultKeepingState(MemoryFault.STACK_UNDERFLOW) { peekObject(stackDepth(StackType.OBJECT)) }
            expectFaultKeepingState(MemoryFault.NEGATIVE_ARRAY_SIZE) { createStringArray(-1) }
            expectFaultKeepingState(MemoryFault.INVALID_STACK_MARK) { restoreStacks(StackMark.NONE) }
        }
        // 異常の後も続けて操作できる（要件 12.3）
        assertEquals(2, vm.frameDepth)
        vm.destroyFrame()
        assertEquals("interrupted", vm.stringHolder[0])
        assertFalse(vm.findStackMark(TRY_TAG).isNone)

        // 上位層が次の実行の前に初期化する（要件 13.1）
        vm.reset()
        assertNull(vm.currentFrame)
        assertEquals(0, vm.frameDepth)
        assertEquals(List(StackType.entries.size) { 0 }, vm.depths)
        assertTrue(vm.findStackMark(TRY_TAG).isNone)

        // 初期化後に同じシナリオを再び実行できる
        vm.runNestedCalls()
        vm.runCatchAcrossCall()
        vm.runMemoExample(arrayOf("a", "b"))
    }

    private companion object {
        const val TRY_TAG = 5
    }
}
