// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class McvmMemoryExceptionTest {
    @Test
    fun `there are 11 memory fault kinds`() {
        assertEquals(
            listOf(
                MemoryFault.STACK_OVERFLOW, MemoryFault.STACK_UNDERFLOW,
                MemoryFault.LOCAL_INDEX_OUT_OF_RANGE, MemoryFault.ARRAY_INDEX_OUT_OF_RANGE,
                MemoryFault.NEGATIVE_ARRAY_SIZE, MemoryFault.MALFORMED_ARRAY,
                MemoryFault.AREA_EXHAUSTED, MemoryFault.FRAME_DEPTH_EXCEEDED, MemoryFault.NO_FRAME,
                MemoryFault.STACK_MARK_OVERFLOW, MemoryFault.INVALID_STACK_MARK,
            ),
            MemoryFault.entries,
        )
    }

    @Test
    fun `exception keeps fault, type, index and limit`() {
        val e = McvmMemoryException(MemoryFault.LOCAL_INDEX_OUT_OF_RANGE, StackType.STRING, 7, 4)
        assertEquals(MemoryFault.LOCAL_INDEX_OUT_OF_RANGE, e.fault)
        assertEquals(StackType.STRING, e.type)
        assertEquals(7, e.index)
        assertEquals(4, e.limit)
    }

    @Test
    fun `message contains fault, target, index and limit`() {
        val message = McvmMemoryException(MemoryFault.STACK_OVERFLOW, StackType.LONG_ARRAY, 12, 34).message ?: ""
        assertTrue("STACK_OVERFLOW" in message, message)
        assertTrue("LONG_ARRAY" in message, message)
        assertTrue("12" in message, message)
        assertTrue("34" in message, message)
    }

    @Test
    fun `message without target type still contains fault, index and limit`() {
        val e = McvmMemoryException(MemoryFault.FRAME_DEPTH_EXCEEDED, null, 65, 64)
        assertNull(e.type)
        val message = e.message ?: ""
        assertTrue("FRAME_DEPTH_EXCEEDED" in message, message)
        assertTrue("65" in message, message)
        assertTrue("64" in message, message)
    }

    @Test
    fun `exception does not capture a stack trace`() {
        val e = McvmMemoryException(MemoryFault.STACK_UNDERFLOW, StackType.INT, -1, 0)
        assertEquals(0, e.stackTrace.size)
        assertNull(e.cause)
    }
}
