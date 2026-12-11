// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FrameTest {
    /** テスト用の関数定義。 */
    private data class Layout(
        override val varListSize: Int = 0,
        override val longHolderSize: Int = 0,
        override val stringHolderSize: Int = 0,
        override val objectHolderSize: Int = 0,
        override val intArrayHolderSize: Int = 0,
        override val longArrayHolderSize: Int = 0,
        override val stringArrayHolderSize: Int = 0,
        override val objectArrayHolderSize: Int = 0,
    ) : FrameLayout

    private class Obj : McvmObject()

    /** 各領域で異なるサイズを持つ関数定義（[k] で値をずらす）。 */
    private fun layoutOf(k: Int) = Layout(1 + k, 2 + k, 3 + k, 4 + k, 5 + k, 6 + k, 7 + k, 8 + k)

    private fun McvmMemory.bases(): List<Int> = listOf(
        varListBase, longHolderBase, stringHolderBase, objectHolderBase,
        intArrayHolderBase, longArrayHolderBase, stringArrayHolderBase, objectArrayHolderBase,
    )

    private fun Frame.sizes(): List<Int> = listOf(
        varListSize, longHolderSize, stringHolderSize, objectHolderSize,
        intArrayHolderSize, longArrayHolderSize, stringArrayHolderSize, objectArrayHolderSize,
    )

    private fun FrameLayout.sizes(): List<Int> = listOf(
        varListSize, longHolderSize, stringHolderSize, objectHolderSize,
        intArrayHolderSize, longArrayHolderSize, stringArrayHolderSize, objectArrayHolderSize,
    )

    // ---- 生成（6.1, 6.2, 6.8） ----

    @Test
    fun `memory starts without frames`() {
        val memory = McvmMemory()
        assertNull(memory.currentFrame)
        assertEquals(0, memory.frameDepth)
        assertEquals(List(8) { 0 }, memory.bases())
        assertEquals(0, memory.markCount)
    }

    @Test
    fun `first frame copies sizes from the layout and starts at pc 0 with bases 0`() {
        val memory = McvmMemory()
        val layout = layoutOf(0)

        val frame = memory.createFrame(layout)

        assertSame(frame, memory.currentFrame)
        assertSame(layout, frame.layout)
        assertEquals(layout.sizes(), frame.sizes())
        assertEquals(0, frame.pc)
        assertNull(frame.caller)
        assertEquals(0, frame.markBase)
        assertEquals(1, memory.frameDepth)
        assertEquals(List(8) { 0 }, memory.bases())
    }

    @Test
    fun `bases advance by the sizes of the previous current frame`() {
        val memory = McvmMemory()
        val first = memory.createFrame(layoutOf(0))
        val second = memory.createFrame(layoutOf(10))

        assertSame(second, memory.currentFrame)
        assertSame(first, second.caller)
        assertEquals(2, memory.frameDepth)
        assertEquals(first.sizes(), memory.bases())

        val third = memory.createFrame(layoutOf(100))
        assertSame(second, third.caller)
        assertEquals(3, memory.frameDepth)
        assertEquals(first.sizes().zip(second.sizes()) { a, b -> a + b }, memory.bases())
    }

    @Test
    fun `zero sized frames do not move the bases`() {
        val memory = McvmMemory()
        memory.createFrame(Layout())
        memory.createFrame(Layout())
        assertEquals(List(8) { 0 }, memory.bases())
        assertEquals(2, memory.frameDepth)
    }

    @Test
    fun `mark base records the mark count at creation time`() {
        val memory = McvmMemory()
        memory.markCount = 3
        val frame = memory.createFrame(layoutOf(0))
        assertEquals(3, frame.markBase)
    }

    @Test
    fun `pc of the current frame can be read and written`() {
        val memory = McvmMemory()
        memory.createFrame(layoutOf(0))
        val frame = memory.currentFrame ?: error("no current frame")
        frame.pc = 42
        assertEquals(42, memory.currentFrame?.pc)
    }

    // ---- 領域不足（6.3） ----

    @Test
    fun `area exhaustion is reported per area without changing state`() {
        val memory = McvmMemory(
            McvmConfig(
                varListSize = 5,
                longHolderSize = 6,
                stringHolderSize = 7,
                objectHolderSize = 8,
                intArrayHolderSize = 9,
                longArrayHolderSize = 10,
                stringArrayHolderSize = 11,
                objectArrayHolderSize = 12,
            ),
        )
        val first = memory.createFrame(Layout(2, 2, 2, 2, 2, 2, 2, 2))
        val capacities = listOf(5, 6, 7, 8, 9, 10, 11, 12)

        for (type in StackType.entries) {
            val remaining = capacities[type.ordinal] - 2
            val sizes = IntArray(8).also { it[type.ordinal] = remaining + 1 }
            val tooLarge = Layout(sizes[0], sizes[1], sizes[2], sizes[3], sizes[4], sizes[5], sizes[6], sizes[7])

            val e = assertFailsWith<McvmMemoryException> { memory.createFrame(tooLarge) }

            assertEquals(MemoryFault.AREA_EXHAUSTED, e.fault, "$type")
            assertEquals(type, e.type)
            assertEquals(remaining + 1, e.index, "$type requested size")
            assertEquals(remaining, e.limit, "$type remaining")
            assertSame(first, memory.currentFrame)
            assertEquals(1, memory.frameDepth)
            assertEquals(List(8) { 0 }, memory.bases())
        }
    }

    @Test
    fun `a frame that exactly fills the remaining area is accepted`() {
        val memory = McvmMemory(McvmConfig(varListSize = 5))
        memory.createFrame(Layout(varListSize = 2))
        val second = memory.createFrame(Layout(varListSize = 3))
        assertSame(second, memory.currentFrame)
        assertEquals(2, memory.varListBase)

        val e = assertFailsWith<McvmMemoryException> { memory.createFrame(Layout(varListSize = 1)) }
        assertEquals(MemoryFault.AREA_EXHAUSTED, e.fault)
        assertEquals(StackType.INT, e.type)
        assertEquals(1, e.index)
        assertEquals(0, e.limit)
        assertSame(second, memory.currentFrame)
        assertEquals(2, memory.varListBase)
    }

    // ---- ネスト数超過（6.4） ----

    @Test
    fun `frame depth limit is reported without changing state`() {
        val memory = McvmMemory(McvmConfig(maxFrameDepth = 2))
        memory.createFrame(layoutOf(0))
        val second = memory.createFrame(layoutOf(0))
        val bases = memory.bases()

        val e = assertFailsWith<McvmMemoryException> { memory.createFrame(layoutOf(0)) }

        assertEquals(MemoryFault.FRAME_DEPTH_EXCEEDED, e.fault)
        assertNull(e.type)
        assertEquals(2, e.index)
        assertEquals(2, e.limit)
        assertSame(second, memory.currentFrame)
        assertEquals(2, memory.frameDepth)
        assertEquals(bases, memory.bases())
    }

    // ---- 不正な関数定義 ----

    @Test
    fun `layouts with negative sizes are rejected without changing state`() {
        val memory = McvmMemory()
        val first = memory.createFrame(layoutOf(0))

        for (type in StackType.entries) {
            val sizes = IntArray(8).also { it[type.ordinal] = -1 }
            val negative = Layout(sizes[0], sizes[1], sizes[2], sizes[3], sizes[4], sizes[5], sizes[6], sizes[7])

            assertFailsWith<IllegalArgumentException>("$type") { memory.createFrame(negative) }

            assertSame(first, memory.currentFrame)
            assertEquals(1, memory.frameDepth)
            assertEquals(List(8) { 0 }, memory.bases())
        }
    }

    // ---- 破棄（6.5, 6.6, 6.7） ----

    @Test
    fun `destroy clears the six reference holder ranges and keeps var list and long holders`() {
        val memory = McvmMemory()
        val first = memory.createFrame(Layout(2, 2, 2, 2, 2, 2, 2, 2))
        val second = memory.createFrame(Layout(3, 3, 3, 3, 3, 3, 3, 3))
        val obj = Obj()
        val ints = IntArray(1)
        val longs = LongArray(1)
        val strings = arrayOfNulls<String>(1)
        val objects = arrayOfNulls<McvmObject>(1)

        // 呼び出し元 [0, 2)、現在 [2, 5)、その上 [5, 6) に値を置く
        for (i in 0 until 6) {
            memory.varList[i] = 100 + i
            memory.longHolders[i] = 200L + i
            memory.stringHolders[i] = "s$i"
            memory.objectHolders[i] = obj
            memory.intArrayHolders[i] = ints
            memory.longArrayHolders[i] = longs
            memory.stringArrayHolders[i] = strings
            memory.objectArrayHolders[i] = objects
        }
        second.pc = 7
        first.pc = 13

        memory.destroyFrame()

        for (i in 0 until 6) {
            val inRange = i in 2 until 5
            assertEquals(100 + i, memory.varList[i], "varList[$i]")
            assertEquals(200L + i, memory.longHolders[i], "longHolders[$i]")
            if (inRange) {
                assertNull(memory.stringHolders[i], "stringHolders[$i]")
                assertNull(memory.objectHolders[i], "objectHolders[$i]")
                assertNull(memory.intArrayHolders[i], "intArrayHolders[$i]")
                assertNull(memory.longArrayHolders[i], "longArrayHolders[$i]")
                assertNull(memory.stringArrayHolders[i], "stringArrayHolders[$i]")
                assertNull(memory.objectArrayHolders[i], "objectArrayHolders[$i]")
            } else {
                assertEquals("s$i", memory.stringHolders[i])
                assertSame(obj, memory.objectHolders[i])
                assertSame(ints, memory.intArrayHolders[i])
                assertSame(longs, memory.longArrayHolders[i])
                assertSame(strings, memory.stringArrayHolders[i])
                assertSame(objects, memory.objectArrayHolders[i])
            }
        }

        // ベースと現在フレームが戻り、呼び出し元の pc は保たれる
        assertSame(first, memory.currentFrame)
        assertEquals(13, first.pc)
        assertEquals(1, memory.frameDepth)
        assertEquals(List(8) { 0 }, memory.bases())
    }

    @Test
    fun `bases return step by step through nested frames`() {
        val memory = McvmMemory()
        val first = memory.createFrame(layoutOf(0))
        val second = memory.createFrame(layoutOf(10))
        memory.createFrame(layoutOf(100))
        val afterSecond = memory.bases()

        memory.destroyFrame()
        assertSame(second, memory.currentFrame)
        assertEquals(first.sizes(), memory.bases())
        assertEquals(2, memory.frameDepth)

        // 同じ深さで再生成すると同じベースになる
        memory.createFrame(layoutOf(5))
        assertEquals(afterSecond, memory.bases())
        memory.destroyFrame()

        memory.destroyFrame()
        assertSame(first, memory.currentFrame)
        assertEquals(List(8) { 0 }, memory.bases())

        memory.destroyFrame()
        assertNull(memory.currentFrame)
        assertEquals(0, memory.frameDepth)
        assertEquals(List(8) { 0 }, memory.bases())
    }

    @Test
    fun `destroying the only frame clears its reference holders`() {
        val memory = McvmMemory()
        memory.createFrame(Layout(stringHolderSize = 2, objectArrayHolderSize = 1))
        memory.stringHolders[0] = "a"
        memory.stringHolders[1] = "b"
        memory.stringHolders[2] = "outside"
        memory.objectArrayHolders[0] = arrayOfNulls(1)

        memory.destroyFrame()

        assertNull(memory.stringHolders[0])
        assertNull(memory.stringHolders[1])
        assertEquals("outside", memory.stringHolders[2])
        assertNull(memory.objectArrayHolders[0])
    }

    @Test
    fun `destroy without frames is reported as no frame`() {
        val memory = McvmMemory()
        val e = assertFailsWith<McvmMemoryException> { memory.destroyFrame() }
        assertEquals(MemoryFault.NO_FRAME, e.fault)
        assertNull(e.type)
        assertNull(memory.currentFrame)
        assertEquals(0, memory.frameDepth)
        assertEquals(List(8) { 0 }, memory.bases())

        memory.createFrame(layoutOf(0))
        memory.destroyFrame()
        assertEquals(MemoryFault.NO_FRAME, assertFailsWith<McvmMemoryException> { memory.destroyFrame() }.fault)
    }

    // ---- 新しいフレームの初期値（6.9） ----

    @Test
    fun `new frame sees null reference holders and does not clear var list or long holders`() {
        val memory = McvmMemory()
        memory.createFrame(Layout(1, 1, 1, 1, 1, 1, 1, 1))
        memory.varList[0] = 99
        memory.longHolders[0] = 98L
        memory.objectHolders[0] = Obj()
        memory.destroyFrame()

        memory.createFrame(Layout(1, 1, 1, 1, 1, 1, 1, 1))

        // 変数リストと Long ホルダーは初期化しない（値は保証しないが、生成時に書き換えない）
        assertEquals(99, memory.varList[0])
        assertEquals(98L, memory.longHolders[0])
        assertNull(memory.objectHolders[0])
    }

    // ---- 領域を再確保しない（7.2） ----

    @Test
    fun `create and destroy do not reallocate regions`() {
        val memory = McvmMemory()
        val regions = listOf<Any>(
            memory.varList, memory.longHolders, memory.stringHolders, memory.objectHolders,
            memory.intArrayHolders, memory.longArrayHolders, memory.stringArrayHolders, memory.objectArrayHolders,
            memory.intStack, memory.longStack, memory.stringStack, memory.objectStack,
            memory.intArrayStack, memory.longArrayStack, memory.stringArrayStack, memory.objectArrayStack,
            memory.markTops, memory.markTags,
        )

        memory.createFrame(layoutOf(0))
        memory.createFrame(layoutOf(1))
        memory.destroyFrame()
        memory.destroyFrame()

        val after = listOf<Any>(
            memory.varList, memory.longHolders, memory.stringHolders, memory.objectHolders,
            memory.intArrayHolders, memory.longArrayHolders, memory.stringArrayHolders, memory.objectArrayHolders,
            memory.intStack, memory.longStack, memory.stringStack, memory.objectStack,
            memory.intArrayStack, memory.longArrayStack, memory.stringArrayStack, memory.objectArrayStack,
            memory.markTops, memory.markTags,
        )
        regions.zip(after).forEach { (before, now) -> assertSame(before, now) }
    }

    @Test
    fun `create and destroy round trips allocate only the frame object`() {
        val memory = McvmMemory()
        val outer = layoutOf(0)
        val inner = layoutOf(3)
        memory.createFrame(outer)

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            memory.createFrame(inner)
            memory.destroyFrame()
        }

        assertTrue(bytes <= ITERATIONS.toLong() * MAX_FRAME_BYTES, "allocated $bytes bytes for $ITERATIONS round trips")
    }

    private companion object {
        const val ITERATIONS = 100_000
        const val MAX_FRAME_BYTES = 100L
    }
}
