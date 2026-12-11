// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** スタック種別を指定した duplicate / drop と、型別 peek による参照（要件 2.4, 4.2–4.5, 7.3）。 */
class StackTypeOperationTest {
    private class TestObject(val id: Int) : McvmObject() {
        override fun toString(): String = "TestObject($id)"
    }

    /** [type] のスタックに積む見本の値（[seed] ごとに別の値・別の参照）。 */
    private fun sample(type: StackType, seed: Int): Any = when (type) {
        StackType.INT -> seed * 10 + 1
        StackType.LONG -> seed * 10_000_000_000L + 1
        StackType.STRING -> "s$seed"
        StackType.OBJECT -> TestObject(seed)
        StackType.INT_ARRAY -> IntArray(1) { seed }
        StackType.LONG_ARRAY -> LongArray(1) { seed.toLong() }
        StackType.STRING_ARRAY -> arrayOf<String?>("a$seed")
        StackType.OBJECT_ARRAY -> arrayOf<McvmObject?>(TestObject(seed))
    }

    /** 種別ごとの push 関数で [value] を積む（null は参照型のみ）。 */
    private fun McvmMemory.pushValue(type: StackType, value: Any?) {
        when (type) {
            StackType.INT -> pushInt(value as Int)
            StackType.LONG -> pushLong(value as Long)
            StackType.STRING -> pushString(value as String?)
            StackType.OBJECT -> pushObject(value as McvmObject?)
            StackType.INT_ARRAY -> pushIntArray(value as IntArray?)
            StackType.LONG_ARRAY -> pushLongArray(value as LongArray?)
            StackType.STRING_ARRAY -> pushStringArray(value as StringArray?)
            StackType.OBJECT_ARRAY -> pushObjectArray(value as McvmObjectArray?)
        }
    }

    /** 種別ごとの pop 関数で取り出す。 */
    private fun McvmMemory.popValue(type: StackType): Any? = when (type) {
        StackType.INT -> popInt()
        StackType.LONG -> popLong()
        StackType.STRING -> popString()
        StackType.OBJECT -> popObject()
        StackType.INT_ARRAY -> popIntArray()
        StackType.LONG_ARRAY -> popLongArray()
        StackType.STRING_ARRAY -> popStringArray()
        StackType.OBJECT_ARRAY -> popObjectArray()
    }

    /** 種別ごとの型別 peek 関数で最上位を参照する（種別指定の peek は提供されない。要件 4.4）。 */
    private fun McvmMemory.peekValue(type: StackType): Any? = when (type) {
        StackType.INT -> peekInt()
        StackType.LONG -> peekLong()
        StackType.STRING -> peekString()
        StackType.OBJECT -> peekObject()
        StackType.INT_ARRAY -> peekIntArray()
        StackType.LONG_ARRAY -> peekLongArray()
        StackType.STRING_ARRAY -> peekStringArray()
        StackType.OBJECT_ARRAY -> peekObjectArray()
    }

    /** 参照型スタックの内部領域（Int / Long は null）。 */
    private fun McvmMemory.referenceSlots(type: StackType): Array<*>? = when (type) {
        StackType.INT, StackType.LONG -> null
        StackType.STRING -> stringStack
        StackType.OBJECT -> objectStack
        StackType.INT_ARRAY -> intArrayStack
        StackType.LONG_ARRAY -> longArrayStack
        StackType.STRING_ARRAY -> stringArrayStack
        StackType.OBJECT_ARRAY -> objectArrayStack
    }

    /** Int / Long は値の等しさ、参照型は同一性で比べる。 */
    private fun assertValue(type: StackType, expected: Any?, actual: Any?, message: String) {
        if (type.isReference) assertSame(expected, actual, "$type: $message")
        else assertEquals(expected, actual, "$type: $message")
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

    private fun assertOthersEmpty(memory: McvmMemory, type: StackType) {
        for (other in StackType.entries.filter { it != type }) {
            assertEquals(0, memory.stackDepth(other), "$other must be untouched by operations on $type")
        }
    }

    // ---- 型別 peek による参照（2.4, 4.4） ----

    @Test
    fun `typed peek returns the top of each stack without changing it`() {
        for (type in StackType.entries) {
            val memory = McvmMemory()
            val bottom = sample(type, 1)
            val top = sample(type, 2)
            memory.pushValue(type, bottom)
            memory.pushValue(type, top)

            assertValue(type, top, memory.peekValue(type), "peek")
            assertValue(type, top, memory.peekValue(type), "peek twice")
            assertEquals(2, memory.stackDepth(type), "$type depth after peek")
            assertOthersEmpty(memory, type)
            assertValue(type, top, memory.popValue(type), "pop after peek")
            assertValue(type, bottom, memory.popValue(type), "pop bottom")
        }
    }

    @Test
    fun `no peek taking a stack type is provided`() {
        val typedPeeks = McvmMemory::class.java.methods.filter { method ->
            method.name == "peek" && method.parameterTypes.contentEquals(arrayOf(StackType::class.java))
        }
        assertTrue(typedPeeks.isEmpty(), "peek(StackType) must not exist, but found $typedPeeks")
    }

    @Test
    fun `typed peek returns null on top of a reference stack`() {
        for (type in StackType.entries.filter { it.isReference }) {
            val memory = McvmMemory()
            memory.pushValue(type, sample(type, 1))
            memory.pushValue(type, null)
            assertNull(memory.peekValue(type), "$type peek null")
            assertEquals(2, memory.stackDepth(type))
        }
    }

    // ---- duplicate（4.2） ----

    @Test
    fun `duplicate pushes another copy of the top onto the same stack`() {
        for (type in StackType.entries) {
            val memory = McvmMemory()
            val bottom = sample(type, 1)
            val top = sample(type, 2)
            memory.pushValue(type, bottom)
            memory.pushValue(type, top)

            memory.duplicate(type)

            assertEquals(3, memory.stackDepth(type), "$type depth after duplicate")
            assertOthersEmpty(memory, type)
            assertValue(type, top, memory.popValue(type), "duplicated top")
            assertValue(type, top, memory.popValue(type), "original top")
            assertValue(type, bottom, memory.popValue(type), "bottom")
        }
    }

    @Test
    fun `duplicate copies a null reference`() {
        for (type in StackType.entries.filter { it.isReference }) {
            val memory = McvmMemory()
            memory.pushValue(type, null)
            memory.duplicate(type)
            assertEquals(2, memory.stackDepth(type), "$type depth")
            assertNull(memory.popValue(type))
            assertNull(memory.popValue(type))
        }
    }

    @Test
    fun `duplicate fills the stack up to its capacity`() {
        for (type in StackType.entries) {
            val memory = McvmMemory(sizedConfig(type, 2))
            val value = sample(type, 3)
            memory.pushValue(type, value)
            memory.duplicate(type)
            assertEquals(2, memory.stackDepth(type), "$type depth")
            assertValue(type, value, memory.peekValue(type), "top after duplicate into the last slot")
        }
    }

    // ---- drop（4.3） ----

    @Test
    fun `drop removes the top of the specified stack`() {
        for (type in StackType.entries) {
            val memory = McvmMemory()
            val bottom = sample(type, 1)
            val top = sample(type, 2)
            memory.pushValue(type, bottom)
            memory.pushValue(type, top)

            memory.drop(type)

            assertEquals(1, memory.stackDepth(type), "$type depth after drop")
            assertOthersEmpty(memory, type)
            assertValue(type, bottom, memory.peekValue(type), "top after drop")
            memory.drop(type)
            assertEquals(0, memory.stackDepth(type), "$type depth after second drop")
        }
    }

    @Test
    fun `drop on a reference stack leaves no reference in the vacated slot`() {
        for (type in StackType.entries.filter { it.isReference }) {
            val memory = McvmMemory()
            val bottom = sample(type, 1)
            val top = sample(type, 2)
            memory.pushValue(type, bottom)
            memory.pushValue(type, top)
            val slots = memory.referenceSlots(type) ?: error("$type must be a reference stack")

            memory.drop(type)
            assertNull(slots[1], "$type slot 1 must be cleared after drop")
            assertSame(bottom, slots[0], "$type slot 0 must be kept")

            memory.drop(type)
            assertNull(slots[0], "$type slot 0 must be cleared after drop")
        }
    }

    // ---- 空・満杯の異常（4.5, 12.3） ----

    @Test
    fun `duplicate drop and peek on an empty stack underflow without changing state`() {
        for (type in StackType.entries) {
            val memory = McvmMemory()
            val other = if (type == StackType.INT) StackType.LONG else StackType.INT
            memory.pushValue(other, sample(other, 4))

            assertFault(MemoryFault.STACK_UNDERFLOW, type, index = 0, limit = 0) { memory.duplicate(type) }
            assertFault(MemoryFault.STACK_UNDERFLOW, type, index = 0, limit = 0) { memory.drop(type) }
            assertFault(MemoryFault.STACK_UNDERFLOW, type, index = 0, limit = 0) { sink = memory.peekValue(type) }

            assertEquals(0, memory.stackDepth(type), "$type depth")
            assertEquals(1, memory.stackDepth(other), "$other depth")
            assertValue(other, sample(other, 4), memory.peekValue(other), "other stack top")
        }
    }

    @Test
    fun `duplicate onto a full stack overflows without changing state`() {
        for (type in StackType.entries) {
            val memory = McvmMemory(sizedConfig(type, 2))
            val bottom = sample(type, 1)
            val top = sample(type, 2)
            memory.pushValue(type, bottom)
            memory.pushValue(type, top)
            val slots = memory.referenceSlots(type)

            assertFault(MemoryFault.STACK_OVERFLOW, type, index = 2, limit = 2) { memory.duplicate(type) }

            assertEquals(2, memory.stackDepth(type), "$type depth")
            if (slots != null) {
                assertSame(bottom, slots[0], "$type slot 0")
                assertSame(top, slots[1], "$type slot 1")
            }
            assertValue(type, top, memory.popValue(type), "top")
            assertValue(type, bottom, memory.popValue(type), "bottom")
        }
    }

    @Test
    fun `duplicate on an empty zero sized stack reports underflow first`() {
        for (type in StackType.entries) {
            val memory = McvmMemory(sizedConfig(type, 0))
            assertFault(MemoryFault.STACK_UNDERFLOW, type, index = 0, limit = 0) { memory.duplicate(type) }
            assertEquals(0, memory.stackDepth(type))
        }
    }

    // ---- 確保なし（7.3） ----

    private var sink: Any? = null

    @Test
    fun `duplicate and drop do not allocate`() {
        val memory = McvmMemory(
            McvmConfig(
                intStackSize = 4,
                longStackSize = 4,
                stringStackSize = 4,
                objectStackSize = 4,
                intArrayStackSize = 4,
                longArrayStackSize = 4,
                stringArrayStackSize = 4,
                objectArrayStackSize = 4,
            ),
        )
        val types = StackType.entries.toTypedArray()
        val pushed = types.map { type -> sample(type, 5).also { memory.pushValue(type, it) } }

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            for (type in types) {
                memory.duplicate(type)
                memory.duplicate(type)
                memory.drop(type)
                memory.drop(type)
            }
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "duplicate/drop should not allocate, but measured $bytes bytes")
        for ((type, value) in types.zip(pushed)) {
            assertEquals(1, memory.stackDepth(type), "$type depth after the loop")
            assertValue(type, value, memory.peekValue(type), "top kept")
        }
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
