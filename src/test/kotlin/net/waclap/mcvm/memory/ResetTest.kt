// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class ResetTest {
    /** 各領域に [size] 個ずつを持つテスト用の関数定義。 */
    private class Layout(size: Int) : FrameLayout {
        override val varListSize: Int = size
        override val longHolderSize: Int = size
        override val stringHolderSize: Int = size
        override val objectHolderSize: Int = size
        override val intArrayHolderSize: Int = size
        override val longArrayHolderSize: Int = size
        override val stringArrayHolderSize: Int = size
        override val objectArrayHolderSize: Int = size
    }

    private class Obj : McvmObject()

    private val config = McvmConfig(
        intStackSize = 16,
        longStackSize = 16,
        stringStackSize = 16,
        objectStackSize = 16,
        intArrayStackSize = 16,
        longArrayStackSize = 16,
        stringArrayStackSize = 16,
        objectArrayStackSize = 16,
        varListSize = 32,
        longHolderSize = 32,
        stringHolderSize = 32,
        objectHolderSize = 32,
        intArrayHolderSize = 32,
        longArrayHolderSize = 32,
        stringArrayHolderSize = 32,
        objectArrayHolderSize = 32,
        maxFrameDepth = 8,
        maxStackMarks = 8,
    )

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

    /** 現在フレームの全ホルダーの全スロットに値を書く（参照型は非 null）。 */
    private fun McvmMemory.fillCurrentFrame(size: Int) {
        for (i in 0 until size) {
            vars[i] = i
            longHolder[i] = i.toLong()
            stringHolder[i] = "h$i"
            objectHolder[i] = Obj()
            intArrayHolder[i] = IntArray(1)
            longArrayHolder[i] = LongArray(1)
            stringArrayHolder[i] = arrayOfNulls(1)
            objectArrayHolder[i] = arrayOfNulls(1)
        }
    }

    /** 入れ子フレーム・記録・積まれた値・ホルダーの参照がある状態を作る。 */
    private fun dirtyMemory(): McvmMemory {
        val memory = McvmMemory(config)
        memory.pushEach(2)
        memory.markStacks(1)
        memory.createFrame(Layout(3))
        memory.fillCurrentFrame(3)
        memory.pushEach(3)
        memory.markStacks(2)
        memory.createFrame(Layout(4))
        memory.fillCurrentFrame(4)
        memory.pushEach(1)
        memory.markStacks()
        return memory
    }

    private val McvmMemory.bases: List<Int>
        get() = listOf(
            varListBase, longHolderBase, stringHolderBase, objectHolderBase,
            intArrayHolderBase, longArrayHolderBase, stringArrayHolderBase, objectArrayHolderBase,
        )

    private val McvmMemory.referenceAreas: List<Pair<String, Array<*>>>
        get() = listOf(
            "stringStack" to stringStack,
            "objectStack" to objectStack,
            "intArrayStack" to intArrayStack,
            "longArrayStack" to longArrayStack,
            "stringArrayStack" to stringArrayStack,
            "objectArrayStack" to objectArrayStack,
            "stringHolders" to stringHolders,
            "objectHolders" to objectHolders,
            "intArrayHolders" to intArrayHolders,
            "longArrayHolders" to longArrayHolders,
            "stringArrayHolders" to stringArrayHolders,
            "objectArrayHolders" to objectArrayHolders,
        )

    private val McvmMemory.regions: List<Any>
        get() = listOf<Any>(
            intStack, longStack, stringStack, objectStack,
            intArrayStack, longArrayStack, stringArrayStack, objectArrayStack,
            varList, longHolders, stringHolders, objectHolders,
            intArrayHolders, longArrayHolders, stringArrayHolders, objectArrayHolders,
            markTops, markTags,
        )

    // ---- 13.1: フレーム・記録の破棄、スタックを空に、ベース 0 ----

    @Test
    fun `reset discards all frames and marks and empties all stacks`() {
        val memory = dirtyMemory()

        memory.reset()

        assertNull(memory.currentFrame)
        assertEquals(0, memory.frameDepth)
        assertEquals(0, memory.markCount)
        StackType.entries.forEach { assertEquals(0, memory.stackDepth(it), "$it depth") }
        assertEquals(List(8) { 0 }, memory.bases)
        assertEquals(StackMark.NONE, memory.findStackMark(1))
        assertEquals(StackMark.NONE, memory.findStackMark(-1))
    }

    // ---- 13.2: 参照を取り除く ----

    @Test
    fun `reset removes every reference from stacks and reference holders`() {
        val memory = dirtyMemory()

        memory.reset()

        for ((name, area) in memory.referenceAreas) {
            area.forEachIndexed { i, slot -> assertNull(slot, "$name[$i]") }
        }
    }

    // ---- 13.3: 設定値と領域の大きさを保つ ----

    @Test
    fun `reset keeps config and the same region instances with the same sizes`() {
        val memory = dirtyMemory()
        val regionsBefore = memory.regions
        val sizesBefore = regionsBefore.map { java.lang.reflect.Array.getLength(it) }

        memory.reset()

        assertSame(config, memory.config)
        val regionsAfter = memory.regions
        regionsBefore.zip(regionsAfter).forEach { (before, after) -> assertSame(before, after) }
        assertEquals(sizesBefore, regionsAfter.map { java.lang.reflect.Array.getLength(it) })
    }

    // ---- 復帰後に通常どおり使える ----

    @Test
    fun `memory is usable from scratch after reset`() {
        val memory = dirtyMemory()

        memory.reset()

        val frame = memory.createFrame(Layout(2))
        assertEquals(0, frame.markBase)
        assertEquals(1, memory.frameDepth)
        assertEquals(List(8) { 0 }, memory.bases)
        assertEquals(StackMark(0), memory.markStacks())
        memory.pushInt(7)
        assertEquals(7, memory.popInt())
        memory.destroyFrame()
        assertNull(memory.currentFrame)
    }

    @Test
    fun `reset on a fresh memory keeps it empty`() {
        val memory = McvmMemory(config)

        memory.reset()

        assertNull(memory.currentFrame)
        assertEquals(0, memory.frameDepth)
        assertEquals(0, memory.markCount)
        StackType.entries.forEach { assertEquals(0, memory.stackDepth(it), "$it depth") }
    }
}
