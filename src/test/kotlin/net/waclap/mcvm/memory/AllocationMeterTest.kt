// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertTrue

class AllocationMeterTest {
    private var sink: Any? = null
    private var counter = 0L

    @Test
    fun `allocating loop is measured as allocating`() {
        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            sink = LongArray(4)
        }

        // LongArray(4) はヘッダーを含めて少なくとも 32 バイト以上を確保する
        assertTrue(bytes >= ITERATIONS * 16L, "allocating loop should allocate, but measured $bytes bytes")
    }

    @Test
    fun `non-allocating loop is measured as almost zero`() {
        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            counter += 1
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "non-allocating loop should not allocate, but measured $bytes bytes")
    }

    @Test
    fun `allocating and non-allocating loops are distinguishable`() {
        val allocating = AllocationMeter.allocatedBytes(ITERATIONS) { sink = Any() }
        val nonAllocating = AllocationMeter.allocatedBytes(ITERATIONS) { counter += 1 }

        assertTrue(
            allocating > nonAllocating + TOLERANCE_BYTES,
            "allocating=$allocating bytes, non-allocating=$nonAllocating bytes",
        )
    }

    private companion object {
        const val ITERATIONS = 100_000
        const val TOLERANCE_BYTES = 4_096L
    }
}
