// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TypedStackTest {
    // ---- 作成時の一括確保（1.5） ----

    @Test
    fun `all regions are allocated at creation with the configured sizes`() {
        val config = McvmConfig(
            intStackSize = 3,
            longStackSize = 4,
            stringStackSize = 5,
            objectStackSize = 6,
            intArrayStackSize = 7,
            longArrayStackSize = 8,
            stringArrayStackSize = 9,
            objectArrayStackSize = 10,
            varListSize = 11,
            longHolderSize = 12,
            stringHolderSize = 13,
            objectHolderSize = 14,
            intArrayHolderSize = 15,
            longArrayHolderSize = 16,
            stringArrayHolderSize = 17,
            objectArrayHolderSize = 18,
            maxStackMarks = 19,
        )
        val memory = McvmMemory(config)

        assertSame(config, memory.config)
        assertEquals(3, memory.intStack.size)
        assertEquals(4, memory.longStack.size)
        assertEquals(5, memory.stringStack.size)
        assertEquals(6, memory.objectStack.size)
        assertEquals(7, memory.intArrayStack.size)
        assertEquals(8, memory.longArrayStack.size)
        assertEquals(9, memory.stringArrayStack.size)
        assertEquals(10, memory.objectArrayStack.size)
        assertEquals(11, memory.varList.size)
        assertEquals(12, memory.longHolders.size)
        assertEquals(13, memory.stringHolders.size)
        assertEquals(14, memory.objectHolders.size)
        assertEquals(15, memory.intArrayHolders.size)
        assertEquals(16, memory.longArrayHolders.size)
        assertEquals(17, memory.stringArrayHolders.size)
        assertEquals(18, memory.objectArrayHolders.size)
        assertEquals(19 * StackType.entries.size, memory.markTops.size)
        assertEquals(19, memory.markTags.size)
    }

    @Test
    fun `default config allocates documented default sizes`() {
        val memory = McvmMemory()
        for (type in StackType.entries) assertEquals(0, memory.stackDepth(type), "$type starts empty")
        assertEquals(1_024, memory.intStack.size)
        assertEquals(65_536, memory.varList.size)
        assertEquals(1_024 * 8, memory.markTops.size)
        assertEquals(1_024, memory.markTags.size)
    }

    @Test
    fun `regions are not reallocated by stack operations or faults`() {
        val memory = McvmMemory(McvmConfig(intStackSize = 2, longStackSize = 2))
        val intStack = memory.intStack
        val longStack = memory.longStack
        val markTops = memory.markTops
        val markTags = memory.markTags

        memory.pushInt(1)
        memory.pushInt(2)
        assertFailsWith<McvmMemoryException> { memory.pushInt(3) }
        memory.pushLong(1L)
        memory.popLong()
        assertFailsWith<McvmMemoryException> { memory.popLong() }

        assertSame(intStack, memory.intStack)
        assertSame(longStack, memory.longStack)
        assertSame(markTops, memory.markTops)
        assertSame(markTags, memory.markTags)
    }

    // ---- Int・Long の LIFO（2.1, 2.3, 2.4） ----

    @Test
    fun `int stack is last in first out`() {
        val memory = McvmMemory()
        memory.pushInt(10)
        memory.pushInt(-20)
        memory.pushInt(Int.MAX_VALUE)
        assertEquals(3, memory.stackDepth(StackType.INT))

        assertEquals(Int.MAX_VALUE, memory.popInt())
        assertEquals(-20, memory.popInt())
        assertEquals(10, memory.popInt())
        assertEquals(0, memory.stackDepth(StackType.INT))
    }

    @Test
    fun `long stack is last in first out`() {
        val memory = McvmMemory()
        memory.pushLong(10L)
        memory.pushLong(Long.MIN_VALUE)
        memory.pushLong(Long.MAX_VALUE)
        assertEquals(3, memory.stackDepth(StackType.LONG))

        assertEquals(Long.MAX_VALUE, memory.popLong())
        assertEquals(Long.MIN_VALUE, memory.popLong())
        assertEquals(10L, memory.popLong())
        assertEquals(0, memory.stackDepth(StackType.LONG))
    }

    @Test
    fun `peek returns the top without changing the stack`() {
        val memory = McvmMemory()
        memory.pushInt(1)
        memory.pushInt(2)
        memory.pushLong(3L)
        memory.pushLong(4L)

        assertEquals(2, memory.peekInt())
        assertEquals(2, memory.peekInt())
        assertEquals(4L, memory.peekLong())
        assertEquals(4L, memory.peekLong())
        assertEquals(2, memory.stackDepth(StackType.INT))
        assertEquals(2, memory.stackDepth(StackType.LONG))
        assertEquals(2, memory.popInt())
        assertEquals(4L, memory.popLong())
    }

    // ---- 相互の非干渉（2.2） ----

    @Test
    fun `int and long stacks do not interfere with each other or other stacks`() {
        val memory = McvmMemory()
        memory.pushInt(1)
        memory.pushLong(100L)
        memory.pushInt(2)
        memory.pushLong(200L)
        memory.pushLong(300L)

        assertEquals(2, memory.stackDepth(StackType.INT))
        assertEquals(3, memory.stackDepth(StackType.LONG))
        for (type in StackType.entries.filter { it.isReference }) {
            assertEquals(0, memory.stackDepth(type), "$type must be untouched")
        }

        assertEquals(2, memory.popInt())
        assertEquals(3, memory.stackDepth(StackType.LONG))
        assertEquals(300L, memory.popLong())
        assertEquals(1, memory.stackDepth(StackType.INT))
        assertEquals(1, memory.popInt())
        assertEquals(200L, memory.popLong())
        assertEquals(100L, memory.popLong())
    }

    // ---- 溢れ（2.7, 12.3） ----

    @Test
    fun `push onto a full int stack overflows without changing state`() {
        val memory = McvmMemory(McvmConfig(intStackSize = 2))
        memory.pushInt(7)
        memory.pushInt(8)

        assertFault(MemoryFault.STACK_OVERFLOW, StackType.INT, index = 2, limit = 2) { memory.pushInt(9) }

        assertEquals(2, memory.stackDepth(StackType.INT))
        assertEquals(8, memory.popInt())
        assertEquals(7, memory.popInt())
        memory.pushInt(9)
        assertEquals(9, memory.peekInt())
    }

    @Test
    fun `push onto a full long stack overflows without changing state`() {
        val memory = McvmMemory(McvmConfig(longStackSize = 1))
        memory.pushLong(5L)

        assertFault(MemoryFault.STACK_OVERFLOW, StackType.LONG, index = 1, limit = 1) { memory.pushLong(6L) }

        assertEquals(1, memory.stackDepth(StackType.LONG))
        assertEquals(5L, memory.popLong())
    }

    @Test
    fun `zero sized stacks overflow on the first push`() {
        val memory = McvmMemory(McvmConfig(intStackSize = 0, longStackSize = 0))
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.INT, index = 0, limit = 0) { memory.pushInt(1) }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.LONG, index = 0, limit = 0) { memory.pushLong(1L) }
        assertEquals(0, memory.stackDepth(StackType.INT))
        assertEquals(0, memory.stackDepth(StackType.LONG))
    }

    // ---- 空（2.8, 12.3） ----

    @Test
    fun `pop and peek on empty int stack underflow without changing state`() {
        val memory = McvmMemory()
        memory.pushLong(42L)

        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT, index = 0, limit = 0) { memory.popInt() }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT, index = 0, limit = 0) { memory.peekInt() }

        assertEquals(0, memory.stackDepth(StackType.INT))
        assertEquals(1, memory.stackDepth(StackType.LONG))
        assertEquals(42L, memory.peekLong())
        memory.pushInt(3)
        assertEquals(3, memory.popInt())
    }

    @Test
    fun `pop and peek on empty long stack underflow without changing state`() {
        val memory = McvmMemory()
        memory.pushInt(42)

        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.LONG, index = 0, limit = 0) { memory.popLong() }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.LONG, index = 0, limit = 0) { memory.peekLong() }

        assertEquals(0, memory.stackDepth(StackType.LONG))
        assertEquals(1, memory.stackDepth(StackType.INT))
        assertEquals(42, memory.peekInt())
    }

    @Test
    fun `stack becomes empty again after popping everything`() {
        val memory = McvmMemory()
        memory.pushInt(1)
        memory.popInt()
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT, index = 0, limit = 0) { memory.popInt() }
    }

    // ---- 確保なし（7.3） ----

    private var sinkInt = 0
    private var sinkLong = 0L

    @Test
    fun `int and long stack operations do not allocate`() {
        val memory = McvmMemory(McvmConfig(intStackSize = 4, longStackSize = 4))
        var i = 0

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            memory.pushInt(i)
            memory.pushInt(i + 1)
            memory.pushLong(i.toLong())
            sinkInt += memory.peekInt() + memory.popInt() + memory.popInt()
            sinkLong += memory.peekLong() + memory.popLong()
            sinkInt += memory.stackDepth(StackType.INT) + memory.stackDepth(StackType.LONG)
            i++
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "int/long stack operations should not allocate, but measured $bytes bytes")
        assertEquals(0, memory.stackDepth(StackType.INT))
        assertEquals(0, memory.stackDepth(StackType.LONG))
    }

    // ---- 参照型スタック 6 種（2.1–2.8） ----

    /** 参照型スタック 1 種の操作と内部領域をまとめたテスト用の窓口。 */
    private class RefStack<T : Any>(
        val type: StackType,
        val make: (Int) -> T,
        val push: McvmMemory.(T?) -> Unit,
        val pop: McvmMemory.() -> T?,
        val peek: McvmMemory.() -> T?,
        val slots: McvmMemory.() -> Array<*>,
    ) {
        override fun toString(): String = type.toString()
    }

    private class TestObject(val id: Int) : McvmObject() {
        override fun toString(): String = "TestObject($id)"
    }

    private val refStacks: List<RefStack<*>> = listOf(
        RefStack(StackType.STRING, { "s$it" }, McvmMemory::pushString, McvmMemory::popString, McvmMemory::peekString) { stringStack },
        RefStack(StackType.OBJECT, ::TestObject, McvmMemory::pushObject, McvmMemory::popObject, { peekObject() }) { objectStack },
        RefStack(StackType.INT_ARRAY, { IntArray(1) { _ -> it } }, McvmMemory::pushIntArray, McvmMemory::popIntArray, McvmMemory::peekIntArray) { intArrayStack },
        RefStack(StackType.LONG_ARRAY, { LongArray(1) { _ -> it.toLong() } }, McvmMemory::pushLongArray, McvmMemory::popLongArray, McvmMemory::peekLongArray) { longArrayStack },
        RefStack(StackType.STRING_ARRAY, { arrayOf<String?>("a$it") }, McvmMemory::pushStringArray, McvmMemory::popStringArray, McvmMemory::peekStringArray) { stringArrayStack },
        RefStack(StackType.OBJECT_ARRAY, { arrayOf<McvmObject?>(TestObject(it)) }, McvmMemory::pushObjectArray, McvmMemory::popObjectArray, McvmMemory::peekObjectArray) { objectArrayStack },
    )

    private fun <T : Any> RefStack<T>.checkLifo() {
        val memory = McvmMemory()
        val a = make(1)
        val b = make(2)
        val c = make(3)
        memory.push(a)
        memory.push(b)
        memory.push(c)
        assertEquals(3, memory.stackDepth(type), "$type depth")
        assertSame(c, memory.peek(), "$type peek")
        assertSame(c, memory.peek(), "$type peek twice")
        assertEquals(3, memory.stackDepth(type), "$type depth after peek")
        assertSame(c, memory.pop())
        assertSame(b, memory.pop())
        assertSame(a, memory.pop())
        assertEquals(0, memory.stackDepth(type))
    }

    @Test
    fun `reference stacks are last in first out`() {
        for (stack in refStacks) stack.checkLifo()
    }

    private fun <T : Any> RefStack<T>.checkIsolation() {
        val memory = McvmMemory()
        memory.pushInt(11)
        memory.pushLong(22L)
        val value = make(5)
        memory.push(value)
        memory.push(value)
        for (other in StackType.entries) {
            val expected = when (other) {
                type -> 2
                StackType.INT, StackType.LONG -> 1
                else -> 0
            }
            assertEquals(expected, memory.stackDepth(other), "$other after pushing $type")
        }
        assertSame(value, memory.pop())
        assertEquals(11, memory.peekInt())
        assertEquals(22L, memory.peekLong())
        for (other in StackType.entries.filter { it.isReference && it != type }) {
            assertEquals(0, memory.stackDepth(other), "$other after popping $type")
        }
    }

    @Test
    fun `reference stacks do not interfere with other stacks`() {
        for (stack in refStacks) stack.checkIsolation()
    }

    @Test
    fun `all reference stacks hold values independently at the same time`() {
        val memory = McvmMemory()
        val pushed = refStacks.map { stack -> stack.pushMade(memory, stack.type.ordinal) }
        for (stack in refStacks) assertEquals(1, memory.stackDepth(stack.type), "${stack.type}")
        for ((stack, value) in refStacks.zip(pushed).reversed()) {
            assertSame(value, stack.popAny(memory), "${stack.type}")
        }
    }

    private fun <T : Any> RefStack<T>.pushMade(memory: McvmMemory, seed: Int): T {
        val value = make(seed)
        memory.push(value)
        return value
    }

    private fun <T : Any> RefStack<T>.popAny(memory: McvmMemory): Any? = memory.pop()

    private fun <T : Any> RefStack<T>.checkNulls() {
        val memory = McvmMemory()
        val value = make(9)
        memory.push(null)
        memory.push(value)
        memory.push(null)
        assertEquals(3, memory.stackDepth(type))
        assertNull(memory.peek(), "$type peek null")
        assertNull(memory.pop(), "$type pop null")
        assertSame(value, memory.pop())
        assertNull(memory.pop(), "$type pop bottom null")
        assertEquals(0, memory.stackDepth(type))
    }

    @Test
    fun `reference stacks push and pop null`() {
        for (stack in refStacks) stack.checkNulls()
    }

    private fun <T : Any> RefStack<T>.checkPopClearsSlot() {
        val memory = McvmMemory()
        val a = make(1)
        val b = make(2)
        memory.push(a)
        memory.push(b)
        assertSame(b, memory.slots()[1])
        sinkRef = memory.pop()
        assertNull(memory.slots()[1], "$type slot 1 must be cleared after pop")
        assertSame(a, memory.slots()[0], "$type slot 0 must be kept")
        sinkRef = memory.pop()
        assertNull(memory.slots()[0], "$type slot 0 must be cleared after pop")
    }

    @Test
    fun `popping a reference stack leaves no reference in the vacated slot`() {
        for (stack in refStacks) stack.checkPopClearsSlot()
    }

    private fun <T : Any> RefStack<T>.checkOverflow() {
        val memory = McvmMemory(sizedConfig(type, 2))
        val a = make(1)
        val b = make(2)
        memory.push(a)
        memory.push(b)
        assertFault(MemoryFault.STACK_OVERFLOW, type, index = 2, limit = 2) { memory.push(make(3)) }
        assertEquals(2, memory.stackDepth(type))
        assertSame(b, memory.pop())
        assertSame(a, memory.pop())
    }

    @Test
    fun `push onto a full reference stack overflows without changing state`() {
        for (stack in refStacks) stack.checkOverflow()
    }

    private fun <T : Any> RefStack<T>.checkUnderflow() {
        val memory = McvmMemory()
        memory.pushInt(1)
        assertFault(MemoryFault.STACK_UNDERFLOW, type, index = 0, limit = 0) { sinkRef = memory.pop() }
        assertFault(MemoryFault.STACK_UNDERFLOW, type, index = 0, limit = 0) { sinkRef = memory.peek() }
        assertEquals(0, memory.stackDepth(type))
        assertEquals(1, memory.stackDepth(StackType.INT))
        val value = make(4)
        memory.push(value)
        assertSame(value, memory.pop())
        assertFault(MemoryFault.STACK_UNDERFLOW, type, index = 0, limit = 0) { sinkRef = memory.pop() }
    }

    @Test
    fun `pop and peek on an empty reference stack underflow without changing state`() {
        for (stack in refStacks) stack.checkUnderflow()
    }

    private fun sizedConfig(type: StackType, size: Int): McvmConfig = when (type) {
        StackType.INT -> McvmConfig(intStackSize = size)
        StackType.LONG -> McvmConfig(longStackSize = size)
        StackType.STRING -> McvmConfig(stringStackSize = size)
        StackType.OBJECT -> McvmConfig(objectStackSize = size)
        StackType.INT_ARRAY -> McvmConfig(intArrayStackSize = size)
        StackType.LONG_ARRAY -> McvmConfig(longArrayStackSize = size)
        StackType.STRING_ARRAY -> McvmConfig(stringArrayStackSize = size)
        StackType.OBJECT_ARRAY -> McvmConfig(objectArrayStackSize = size)
    }

    private var sinkRef: Any? = null

    @Test
    fun `reference stack operations do not allocate`() {
        val memory = McvmMemory(
            McvmConfig(
                stringStackSize = 2, objectStackSize = 2, intArrayStackSize = 2,
                longArrayStackSize = 2, stringArrayStackSize = 2, objectArrayStackSize = 2,
            ),
        )
        val s = "x"
        val o = TestObject(0)
        val ia = IntArray(1)
        val la = LongArray(1)
        val sa = arrayOf<String?>("y")
        val oa = arrayOf<McvmObject?>(o)

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            memory.pushString(s); memory.pushString(null)
            memory.pushObject(o); memory.pushObject(null)
            memory.pushIntArray(ia); memory.pushIntArray(null)
            memory.pushLongArray(la); memory.pushLongArray(null)
            memory.pushStringArray(sa); memory.pushStringArray(null)
            memory.pushObjectArray(oa); memory.pushObjectArray(null)
            sinkRef = memory.peekString(); memory.popString(); sinkRef = memory.popString()
            sinkRef = memory.peekObject(); memory.popObject(); sinkRef = memory.popObject()
            sinkRef = memory.peekIntArray(); memory.popIntArray(); sinkRef = memory.popIntArray()
            sinkRef = memory.peekLongArray(); memory.popLongArray(); sinkRef = memory.popLongArray()
            sinkRef = memory.peekStringArray(); memory.popStringArray(); sinkRef = memory.popStringArray()
            sinkRef = memory.peekObjectArray(); memory.popObjectArray(); sinkRef = memory.popObjectArray()
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "reference stack operations should not allocate, but measured $bytes bytes")
        for (stack in refStacks) assertEquals(0, memory.stackDepth(stack.type), "${stack.type}")
    }

    // ---- Object スタックの深い位置（2.9–2.12） ----

    private fun McvmMemory.pushObjects(vararg values: McvmObject?) {
        for (v in values) pushObject(v)
    }

    /** Object スタックの内容を底から順に返す（内部領域の観測）。 */
    private fun McvmMemory.objectContents(): List<McvmObject?> = objectStack.take(stackDepth(StackType.OBJECT))

    @Test
    fun `peekObject at depth reads from the top without changing state`() {
        val memory = McvmMemory()
        val a = TestObject(1)
        val b = TestObject(2)
        val c = TestObject(3)
        memory.pushObjects(a, b, null, c)

        assertSame(c, memory.peekObject(0))
        assertSame(memory.peekObject(), memory.peekObject(0))
        assertNull(memory.peekObject(1))
        assertSame(b, memory.peekObject(2))
        assertSame(a, memory.peekObject(3))
        assertEquals(listOf(a, b, null, c), memory.objectContents())
    }

    @Test
    fun `peekObject outside the stack underflows without changing state`() {
        val memory = McvmMemory()
        val a = TestObject(1)
        val b = TestObject(2)
        memory.pushObjects(a, b)

        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.OBJECT, index = -1, limit = 2) { memory.peekObject(-1) }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.OBJECT, index = 2, limit = 2) { memory.peekObject(2) }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.OBJECT, index = Int.MIN_VALUE, limit = 2) {
            memory.peekObject(Int.MIN_VALUE)
        }
        assertEquals(listOf(a, b), memory.objectContents())

        val empty = McvmMemory()
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.OBJECT, index = 0, limit = 0) { empty.peekObject(0) }
        assertEquals(0, empty.stackDepth(StackType.OBJECT))
    }

    @Test
    fun `insertObject at depth zero is the same as push`() {
        val memory = McvmMemory()
        val a = TestObject(1)
        val b = TestObject(2)
        val x = TestObject(9)
        memory.pushObjects(a, b)
        memory.insertObject(0, x)
        assertEquals(listOf(a, b, x), memory.objectContents())

        val empty = McvmMemory()
        empty.insertObject(0, x)
        assertEquals(listOf<McvmObject?>(x), empty.objectContents())
    }

    @Test
    fun `insertObject in the middle places the value below depth elements keeping their order`() {
        val memory = McvmMemory()
        val a = TestObject(1)
        val b = TestObject(2)
        val c = TestObject(3)
        val x = TestObject(9)
        memory.pushObjects(a, b, c)
        memory.insertObject(2, x)
        assertEquals(listOf(a, x, b, c), memory.objectContents())
        assertSame(c, memory.popObject())
        assertSame(b, memory.popObject())
        assertSame(x, memory.popObject())
        assertSame(a, memory.popObject())
    }

    @Test
    fun `insertObject at the element count places the value at the bottom`() {
        val memory = McvmMemory()
        val a = TestObject(1)
        val b = TestObject(2)
        val x = TestObject(9)
        memory.pushObjects(a, b)
        memory.insertObject(2, x)
        assertEquals(listOf(x, a, b), memory.objectContents())
        memory.insertObject(1, null)
        assertEquals(listOf(x, a, null, b), memory.objectContents())
    }

    @Test
    fun `insertObject twice reproduces the init stack layout`() {
        val memory = McvmMemory()
        val below = TestObject(0)
        val arg1 = TestObject(1)
        val arg2 = TestObject(2)
        val obj = TestObject(9)
        memory.pushObjects(below, arg1, arg2)
        memory.insertObject(2, obj)
        memory.insertObject(2, obj)
        assertEquals(listOf(below, obj, obj, arg1, arg2), memory.objectContents())
        assertSame(obj, memory.peekObject(2))
    }

    @Test
    fun `insertObject outside the range underflows without changing state`() {
        val memory = McvmMemory()
        val a = TestObject(1)
        val b = TestObject(2)
        val x = TestObject(9)
        memory.pushObjects(a, b)

        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.OBJECT, index = -1, limit = 2) { memory.insertObject(-1, x) }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.OBJECT, index = 3, limit = 2) { memory.insertObject(3, x) }
        assertEquals(listOf(a, b), memory.objectContents())
        assertNull(memory.objectStack[2])
    }

    @Test
    fun `insertObject into a full stack overflows without changing state`() {
        val memory = McvmMemory(McvmConfig(objectStackSize = 3))
        val a = TestObject(1)
        val b = TestObject(2)
        val c = TestObject(3)
        val x = TestObject(9)
        memory.pushObjects(a, b, c)

        assertFault(MemoryFault.STACK_OVERFLOW, StackType.OBJECT, index = 3, limit = 3) { memory.insertObject(0, x) }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.OBJECT, index = 3, limit = 3) { memory.insertObject(1, x) }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.OBJECT, index = 3, limit = 3) { memory.insertObject(3, x) }
        // 範囲の検査が先
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.OBJECT, index = 4, limit = 3) { memory.insertObject(4, x) }
        assertEquals(listOf(a, b, c), memory.objectContents())
    }

    @Test
    fun `peekObject and insertObject at depth do not allocate`() {
        val memory = McvmMemory(McvmConfig(objectStackSize = 8))
        val a = TestObject(1)
        val b = TestObject(2)
        val x = TestObject(9)
        memory.pushObjects(a, b)

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            memory.insertObject(2, x)
            memory.insertObject(1, null)
            memory.insertObject(0, x)
            sinkRef = memory.peekObject(4)
            sinkRef = memory.peekObject(2)
            sinkRef = memory.peekObject(0)
            // [x, a, null, b, x] をすべて取り出して元の [a, b] に戻す
            memory.popObject()
            memory.popObject()
            memory.popObject()
            memory.popObject()
            memory.popObject()
            memory.pushObject(a)
            memory.pushObject(b)
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "peekObject/insertObject should not allocate, but measured $bytes bytes")
        assertEquals(listOf(a, b), memory.objectContents())
    }


    private inline fun assertFault(
        fault: MemoryFault,
        type: StackType,
        index: Int,
        limit: Int,
        block: () -> Unit,
    ) {
        val e = assertFailsWith<McvmMemoryException> { block() }
        assertEquals(fault, e.fault)
        assertEquals(type, e.type)
        assertEquals(index, e.index)
        assertEquals(limit, e.limit)
    }

    private companion object {
        const val ITERATIONS = 100_000
        const val TOLERANCE_BYTES = 4_096L
    }
}
