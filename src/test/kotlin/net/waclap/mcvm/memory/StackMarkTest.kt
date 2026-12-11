// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StackMarkTest {
    /** テスト用の関数定義（記録のテストでは領域を使わない）。 */
    private object EmptyLayout : FrameLayout {
        override val varListSize: Int = 0
        override val longHolderSize: Int = 0
        override val stringHolderSize: Int = 0
        override val objectHolderSize: Int = 0
        override val intArrayHolderSize: Int = 0
        override val longArrayHolderSize: Int = 0
        override val stringArrayHolderSize: Int = 0
        override val objectArrayHolderSize: Int = 0
    }

    private class Obj : McvmObject()

    /** 8 種のスタックそれぞれに [count] 個ずつ積む（参照型は非 null の値）。 */
    private fun McvmMemory.pushEach(count: Int) {
        repeat(count) {
            pushInt(it)
            pushLong(it.toLong())
            pushString("s$it")
            pushObject(Obj())
            pushIntArray(IntArray(1))
            pushLongArray(LongArray(1))
            pushStringArray(arrayOfNulls(1))
            pushObjectArray(arrayOfNulls(1))
        }
    }

    private fun McvmMemory.depths(): List<Int> = StackType.entries.map { stackDepth(it) }

    /** 参照型スタック 6 種の [from] 以上 [to] 未満のスロットがすべて null であることを確かめる。 */
    private fun McvmMemory.assertReferencesCleared(from: Int, to: Int) {
        for (i in from until to) {
            assertNull(stringStack[i], "string[$i]")
            assertNull(objectStack[i], "object[$i]")
            assertNull(intArrayStack[i], "intArray[$i]")
            assertNull(longArrayStack[i], "longArray[$i]")
            assertNull(stringArrayStack[i], "stringArray[$i]")
            assertNull(objectArrayStack[i], "objectArray[$i]")
        }
    }

    private fun assertInvalidMark(id: Int, count: Int, action: () -> Unit) {
        val e = assertFailsWith<McvmMemoryException> { action() }
        assertEquals(MemoryFault.INVALID_STACK_MARK, e.fault)
        assertNull(e.type)
        assertEquals(id, e.index)
        assertEquals(count, e.limit)
    }

    // ---- 番兵 ----

    @Test
    fun `NONE has id -1 and is none`() {
        assertEquals(-1, StackMark.NONE.id)
        assertTrue(StackMark.NONE.isNone)
    }

    @Test
    fun `ordinary marks are not none`() {
        assertFalse(StackMark(0).isNone)
        assertFalse(StackMark(5).isNone)
        assertNotEquals(StackMark.NONE, StackMark(0))
    }

    // ---- 記録と復元（8.1, 8.2, 8.3） ----

    @Test
    fun `mark returns sequential ids and records all eight tops in ordinal order`() {
        val memory = McvmMemory()
        memory.pushInt(1)
        memory.pushLong(2L)
        memory.pushLong(3L)
        memory.pushObject(Obj())

        val first = memory.markStacks()
        val second = memory.markStacks()

        assertEquals(0, first.id)
        assertEquals(1, second.id)
        assertEquals(2, memory.markCount)
        assertEquals(listOf(1, 2, 0, 1, 0, 0, 0, 0), (0 until 8).map { memory.markTops[it] })
    }

    @Test
    fun `restore returns all eight stacks to the recorded positions`() {
        val memory = McvmMemory()
        memory.pushEach(2)
        val mark = memory.markStacks()
        memory.pushEach(3)

        memory.restoreStacks(mark)

        assertEquals(List(8) { 2 }, memory.depths())
        assertEquals(1, memory.peekInt())
        assertEquals(1L, memory.peekLong())
        assertEquals("s1", memory.peekString())
    }

    @Test
    fun `restore removes references above the restored position`() {
        val memory = McvmMemory()
        memory.pushEach(2)
        val mark = memory.markStacks()
        memory.pushEach(3)

        memory.restoreStacks(mark)

        memory.assertReferencesCleared(2, 5)
        // 記録位置より下の参照は残る
        assertEquals("s1", memory.stringStack[1])
    }

    @Test
    fun `restore raises positions back when values were popped below the record`() {
        val memory = McvmMemory()
        memory.pushEach(3)
        val mark = memory.markStacks()
        memory.popInt()
        memory.popString()
        memory.popObjectArray()

        memory.restoreStacks(mark)

        assertEquals(List(8) { 3 }, memory.depths())
    }

    @Test
    fun `restore keeps the mark valid`() {
        val memory = McvmMemory()
        val mark = memory.markStacks()
        memory.pushEach(1)
        memory.restoreStacks(mark)
        memory.pushEach(2)

        memory.restoreStacks(mark)

        assertEquals(List(8) { 0 }, memory.depths())
        assertEquals(1, memory.markCount)
    }

    // ---- 解放（8.4） ----

    @Test
    fun `release invalidates the mark and every later mark`() {
        val memory = McvmMemory()
        val m0 = memory.markStacks()
        memory.pushEach(1)
        val m1 = memory.markStacks()
        val m2 = memory.markStacks()

        memory.releaseStacks(m1)

        assertEquals(1, memory.markCount)
        assertInvalidMark(m1.id, 1) { memory.restoreStacks(m1) }
        assertInvalidMark(m2.id, 1) { memory.restoreStacks(m2) }
        assertInvalidMark(m2.id, 1) { memory.releaseStacks(m2) }
        memory.restoreStacks(m0)
        assertEquals(List(8) { 0 }, memory.depths())
        // 解放後の次の記録は解放した番号を再利用する
        assertEquals(1, memory.markStacks().id)
    }

    @Test
    fun `release does not change the stacks`() {
        val memory = McvmMemory()
        val mark = memory.markStacks()
        memory.pushEach(2)

        memory.releaseStacks(mark)

        assertEquals(List(8) { 2 }, memory.depths())
        assertEquals(0, memory.markCount)
    }

    // ---- フレーム破棄による無効化（8.5） ----

    @Test
    fun `destroying a frame invalidates marks created while it was current`() {
        val memory = McvmMemory()
        val outer = memory.markStacks(1)
        val frame = memory.createFrame(EmptyLayout)
        assertEquals(1, frame.markBase)
        val inner1 = memory.markStacks(2)
        val inner2 = memory.markStacks()

        memory.destroyFrame()

        assertEquals(1, memory.markCount)
        assertInvalidMark(inner1.id, 1) { memory.restoreStacks(inner1) }
        assertInvalidMark(inner2.id, 1) { memory.releaseStacks(inner2) }
        memory.restoreStacks(outer)
        assertEquals(outer, memory.findStackMark(1))
    }

    @Test
    fun `destroying nested frames restores the mark count of each frame`() {
        val memory = McvmMemory()
        memory.createFrame(EmptyLayout)
        memory.markStacks()
        memory.createFrame(EmptyLayout)
        memory.markStacks()
        memory.markStacks()

        memory.destroyFrame()
        assertEquals(1, memory.markCount)
        memory.destroyFrame()
        assertEquals(0, memory.markCount)
    }

    // ---- 異常（8.6, 8.7, 8.11） ----

    @Test
    fun `marking beyond the limit fails without changing records or stacks`() {
        val memory = McvmMemory(McvmConfig(maxStackMarks = 2))
        memory.markStacks(10)
        memory.pushEach(1)
        val second = memory.markStacks(11)
        memory.pushEach(1)
        val topsBefore = memory.markTops.toList()
        val tagsBefore = memory.markTags.toList()

        val e = assertFailsWith<McvmMemoryException> { memory.markStacks(12) }
        assertEquals(MemoryFault.STACK_MARK_OVERFLOW, e.fault)
        assertNull(e.type)
        assertEquals(2, e.index)
        assertEquals(2, e.limit)
        assertFailsWith<McvmMemoryException> { memory.markStacks() }

        assertEquals(2, memory.markCount)
        assertEquals(topsBefore, memory.markTops.toList())
        assertEquals(tagsBefore, memory.markTags.toList())
        assertEquals(List(8) { 2 }, memory.depths())
        memory.restoreStacks(second)
        assertEquals(List(8) { 1 }, memory.depths())
    }

    @Test
    fun `zero mark capacity rejects every mark`() {
        val memory = McvmMemory(McvmConfig(maxStackMarks = 0))
        val e = assertFailsWith<McvmMemoryException> { memory.markStacks() }
        assertEquals(MemoryFault.STACK_MARK_OVERFLOW, e.fault)
        assertEquals(0, e.index)
        assertEquals(0, e.limit)
        assertEquals(StackMark.NONE, memory.findStackMark(-1))
    }

    @Test
    fun `nonexistent marks fail restore and release without changing state`() {
        val memory = McvmMemory()
        memory.markStacks()
        memory.pushEach(2)

        assertInvalidMark(1, 1) { memory.restoreStacks(StackMark(1)) }
        assertInvalidMark(5, 1) { memory.releaseStacks(StackMark(5)) }
        assertInvalidMark(-2, 1) { memory.restoreStacks(StackMark(-2)) }

        assertEquals(List(8) { 2 }, memory.depths())
        assertEquals(1, memory.markCount)
        assertEquals("s1", memory.stringStack[1])
    }

    @Test
    fun `NONE fails restore and release as an invalid mark without changing state`() {
        val memory = McvmMemory()
        val mark = memory.markStacks(4)
        memory.pushEach(2)

        assertInvalidMark(-1, 1) { memory.restoreStacks(StackMark.NONE) }
        assertInvalidMark(-1, 1) { memory.releaseStacks(StackMark.NONE) }

        assertEquals(List(8) { 2 }, memory.depths())
        assertEquals(1, memory.markCount)
        assertEquals(mark, memory.findStackMark(4))
    }

    @Test
    fun `NONE fails even when there are no records`() {
        val memory = McvmMemory()
        assertInvalidMark(-1, 0) { memory.restoreStacks(StackMark.NONE) }
        assertInvalidMark(-1, 0) { memory.releaseStacks(StackMark.NONE) }
    }

    @Test
    fun `marks of the caller frame cannot be restored or released from the callee`() {
        val memory = McvmMemory()
        memory.pushEach(1)
        val callerMark = memory.markStacks()
        memory.createFrame(EmptyLayout)
        memory.pushEach(1)
        val calleeMark = memory.markStacks()
        val depths = memory.depths()

        assertInvalidMark(callerMark.id, 2) { memory.restoreStacks(callerMark) }
        assertInvalidMark(callerMark.id, 2) { memory.releaseStacks(callerMark) }
        assertEquals(2, memory.markCount)
        assertEquals(depths, memory.depths())

        // 呼び出し先自身の記録は従来どおり使える
        memory.restoreStacks(calleeMark)
        memory.releaseStacks(calleeMark)
        assertEquals(1, memory.markCount)
    }

    @Test
    fun `the record count never drops below the frame mark base so destroy cannot revive a released mark`() {
        val memory = McvmMemory()
        val callerMark = memory.markStacks()
        memory.createFrame(EmptyLayout)
        // 呼び出し先から呼び出し元の記録を解放しようとしても拒否され、記録数は記録ベースを下回らない
        assertInvalidMark(callerMark.id, 1) { memory.releaseStacks(callerMark) }
        memory.markStacks(7)
        memory.destroyFrame()

        // 破棄後の記録数は呼び出し元の記録だけを数え、呼び出し先の記録の中身が呼び出し元の目印として現れない
        assertEquals(1, memory.markCount)
        assertEquals(StackMark.NONE, memory.findStackMark(7))
        memory.releaseStacks(callerMark)
        assertEquals(0, memory.markCount)
    }

    // ---- タグ付きの記録と検索（8.8, 8.9, 8.10） ----

    @Test
    fun `tagged mark is found by its tag`() {
        val memory = McvmMemory()
        memory.markStacks(1)
        val tagged = memory.markStacks(7)
        memory.markStacks(2)

        assertEquals(tagged, memory.findStackMark(7))
        assertEquals(7, memory.markTags[tagged.id])
    }

    @Test
    fun `mark without a tag is tagged -1`() {
        val memory = McvmMemory()
        memory.markStacks(3)
        val untagged = memory.markStacks()

        assertEquals(-1, memory.markTags[untagged.id])
        assertEquals(untagged, memory.findStackMark(-1))
    }

    @Test
    fun `search returns the latest of several marks with the same tag`() {
        val memory = McvmMemory()
        memory.createFrame(EmptyLayout)
        memory.markStacks(5)
        memory.markStacks(6)
        val latest = memory.markStacks(5)
        memory.markStacks(6)

        assertEquals(latest, memory.findStackMark(5))
    }

    @Test
    fun `search does not return marks of the caller frame`() {
        val memory = McvmMemory()
        memory.createFrame(EmptyLayout)
        val callerMark = memory.markStacks(3)
        memory.createFrame(EmptyLayout)

        assertEquals(StackMark.NONE, memory.findStackMark(3))

        val calleeMark = memory.markStacks(3)
        assertEquals(calleeMark, memory.findStackMark(3))

        memory.destroyFrame()
        assertEquals(callerMark, memory.findStackMark(3))
    }

    @Test
    fun `search without a frame covers every record`() {
        val memory = McvmMemory()
        val topLevel = memory.markStacks(3)
        memory.createFrame(EmptyLayout)
        assertEquals(StackMark.NONE, memory.findStackMark(3))
        memory.destroyFrame()

        assertSame(null, memory.currentFrame)
        assertEquals(topLevel, memory.findStackMark(3))
    }

    @Test
    fun `search returns NONE after release, after frame destruction and when nothing matches`() {
        val memory = McvmMemory()
        assertEquals(StackMark.NONE, memory.findStackMark(1))

        memory.createFrame(EmptyLayout)
        val mark = memory.markStacks(1)
        assertEquals(StackMark.NONE, memory.findStackMark(2))

        memory.releaseStacks(mark)
        assertEquals(StackMark.NONE, memory.findStackMark(1))

        memory.markStacks(1)
        memory.destroyFrame()
        assertEquals(StackMark.NONE, memory.findStackMark(1))
        assertTrue(memory.findStackMark(1).isNone)
    }

    @Test
    fun `search does not change stacks or records`() {
        val memory = McvmMemory()
        memory.markStacks(1)
        memory.pushEach(1)
        memory.markStacks(2)

        memory.findStackMark(1)
        memory.findStackMark(9)

        assertEquals(2, memory.markCount)
        assertEquals(List(8) { 1 }, memory.depths())
    }

    @Test
    fun `catch flow restores the try record of the current frame and releases it`() {
        val memory = McvmMemory()
        memory.createFrame(EmptyLayout)
        memory.pushEach(1)
        // try $0
        memory.markStacks(0)
        memory.pushEach(2)
        // try $0 をもう一度実行すると既存の記録を置き換える
        memory.releaseStacks(memory.findStackMark(0))
        val retry = memory.markStacks(0)
        memory.pushEach(2)

        // catch: findStackMark → restoreStacks → releaseStacks
        val found = memory.findStackMark(0)
        assertEquals(retry, found)
        memory.restoreStacks(found)
        memory.releaseStacks(found)

        assertEquals(List(8) { 3 }, memory.depths())
        memory.assertReferencesCleared(3, 5)
        assertEquals(StackMark.NONE, memory.findStackMark(0))
        assertEquals(0, memory.markCount)
    }

    // ---- 確保なし（7.3） ----

    @Test
    fun `mark, search, restore and release loop does not allocate`() {
        val memory = McvmMemory()
        val value = Obj()
        memory.createFrame(EmptyLayout)
        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            val outer = memory.markStacks()
            memory.pushInt(1)
            memory.pushLong(2L)
            memory.pushObject(value)
            val tagged = memory.markStacks(7)
            memory.pushString("x")
            val found = memory.findStackMark(7)
            memory.findStackMark(8)
            memory.restoreStacks(found)
            memory.releaseStacks(tagged)
            memory.restoreStacks(outer)
            memory.releaseStacks(outer)
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "mark loop should not allocate, but measured $bytes bytes")
        assertEquals(0, memory.markCount)
        assertEquals(List(8) { 0 }, memory.depths())
    }

    private companion object {
        const val ITERATIONS = 100_000
        const val TOLERANCE_BYTES = 4_096L
    }
}
