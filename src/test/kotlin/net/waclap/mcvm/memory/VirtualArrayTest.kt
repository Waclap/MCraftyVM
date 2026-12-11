// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VirtualArrayTest {
    // ---- 作成・サイズ・0.0 初期化（10.1, 10.2） ----

    @Test
    fun `float array is created on an int array of length n filled with 0_0`() {
        for (n in listOf(0, 1, 7)) {
            val array = VirtualFloatArray.create(n)
            assertEquals(n, array.raw.size)
            assertEquals(n, array.size)
            for (i in 0 until n) {
                assertEquals(0.0f.toBits(), array.raw[i])
                assertEquals(0.0f.toBits(), array[i].toBits(), "must be +0.0, not -0.0")
            }
        }
    }

    @Test
    fun `double array is created on a long array of length n filled with 0_0`() {
        for (n in listOf(0, 1, 7)) {
            val array = VirtualDoubleArray.create(n)
            assertEquals(n, array.raw.size)
            assertEquals(n, array.size)
            for (i in 0 until n) {
                assertEquals(0.0.toBits(), array.raw[i])
                assertEquals(0.0.toBits(), array[i].toBits(), "must be +0.0, not -0.0")
            }
        }
    }

    @Test
    fun `size is the length of the wrapped raw array`() {
        assertEquals(3, VirtualFloatArray(IntArray(3)).size)
        assertEquals(5, VirtualDoubleArray(LongArray(5)).size)
    }

    // ---- ビット往復（10.3, 11.3） ----

    @Test
    fun `float values round trip through bits including special values`() {
        val values = floatArrayOf(
            1.5f, -2.25f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
            -0.0f, 0.0f, Float.MIN_VALUE, Float.MAX_VALUE,
        )
        val array = VirtualFloatArray.create(values.size)
        for (i in values.indices) array[i] = values[i]

        for (i in values.indices) {
            assertEquals(values[i].toBits(), array.raw[i], "raw bits at $i")
            assertEquals(values[i].toBits(), array[i].toBits(), "read bits at $i")
        }
        assertTrue(array[2].isNaN())
        assertEquals(Float.POSITIVE_INFINITY, array[3])
        assertEquals(Float.NEGATIVE_INFINITY, array[4])
    }

    @Test
    fun `double values round trip through bits including special values`() {
        val values = doubleArrayOf(
            1.5, -2.25, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            -0.0, 0.0, Double.MIN_VALUE, Double.MAX_VALUE,
        )
        val array = VirtualDoubleArray.create(values.size)
        for (i in values.indices) array[i] = values[i]

        for (i in values.indices) {
            assertEquals(values[i].toBits(), array.raw[i], "raw bits at $i")
            assertEquals(values[i].toBits(), array[i].toBits(), "read bits at $i")
        }
        assertTrue(array[2].isNaN())
        assertEquals(Double.POSITIVE_INFINITY, array[3])
        assertEquals(Double.NEGATIVE_INFINITY, array[4])
    }

    @Test
    fun `writing one element leaves the others unchanged`() {
        val floats = VirtualFloatArray.create(3)
        floats[1] = -0.0f
        assertContentEquals(intArrayOf(0, (-0.0f).toBits(), 0), floats.raw)

        val doubles = VirtualDoubleArray.create(3)
        doubles[1] = -0.0
        assertContentEquals(longArrayOf(0L, (-0.0).toBits(), 0L), doubles.raw)
    }

    @Test
    fun `existing raw bits are read as values without copying`() {
        val intRaw = intArrayOf(1.25f.toBits())
        val floats = VirtualFloatArray(intRaw)
        assertEquals(1.25f, floats[0])
        floats[0] = 3.0f
        assertEquals(3.0f.toBits(), intRaw[0])

        val longRaw = longArrayOf(1.25.toBits())
        val doubles = VirtualDoubleArray(longRaw)
        assertEquals(1.25, doubles[0])
        doubles[0] = 3.0
        assertEquals(3.0.toBits(), longRaw[0])
    }

    // ---- 範囲外（10.4） ----

    @Test
    fun `out of range access reports ARRAY_INDEX_OUT_OF_RANGE with index and size`() {
        val floats = VirtualFloatArray.create(2)
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, index = -1, limit = 2) { floats[-1] }
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, index = 2, limit = 2) { floats[2] }
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, index = -1, limit = 2) { floats[-1] = 1.0f }
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, index = 2, limit = 2) { floats[2] = 1.0f }
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, index = 0, limit = 0) { VirtualFloatArray.create(0)[0] }
        assertContentEquals(intArrayOf(0, 0), floats.raw)

        val doubles = VirtualDoubleArray.create(2)
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, index = -1, limit = 2) { doubles[-1] }
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, index = 2, limit = 2) { doubles[2] }
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, index = -1, limit = 2) { doubles[-1] = 1.0 }
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, index = 2, limit = 2) { doubles[2] = 1.0 }
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, index = 0, limit = 0) { VirtualDoubleArray.create(0)[0] }
        assertContentEquals(longArrayOf(0L, 0L), doubles.raw)
    }

    // ---- 負サイズ（10.5） ----

    @Test
    fun `negative size reports NEGATIVE_ARRAY_SIZE`() {
        assertFault(MemoryFault.NEGATIVE_ARRAY_SIZE, index = -1, limit = -1) { VirtualFloatArray.create(-1) }
        assertFault(MemoryFault.NEGATIVE_ARRAY_SIZE, index = Int.MIN_VALUE, limit = -1) {
            VirtualFloatArray.create(Int.MIN_VALUE)
        }
        assertFault(MemoryFault.NEGATIVE_ARRAY_SIZE, index = -1, limit = -1) { VirtualDoubleArray.create(-1) }
        assertFault(MemoryFault.NEGATIVE_ARRAY_SIZE, index = Int.MIN_VALUE, limit = -1) {
            VirtualDoubleArray.create(Int.MIN_VALUE)
        }
    }

    // ---- 確保なし（7.4） ----

    private var intRaws: Array<IntArray> = emptyArray()
    private var longRaws: Array<LongArray> = emptyArray()
    private var sinkInt = 0
    private var sinkFloat = 0.0f
    private var sinkDouble = 0.0

    @Test
    fun `element access and rewrapping do not allocate`() {
        intRaws = arrayOf(VirtualFloatArray.create(8).raw)
        longRaws = arrayOf(VirtualDoubleArray.create(8).raw)
        var i = 0

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            val index = i and 7
            val floats = VirtualFloatArray(intRaws[0])
            floats[index] = floats[index] + 1.0f
            val doubles = VirtualDoubleArray(longRaws[0])
            doubles[index] = doubles[index] + 1.0
            sinkFloat += floats[index]
            sinkDouble += doubles[index]
            sinkInt += floats.size + doubles.size + floats.raw.size + doubles.raw.size
            i++
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "virtual array access should not allocate, but measured $bytes bytes")
    }

    private inline fun assertFault(
        fault: MemoryFault,
        index: Int? = null,
        limit: Int? = null,
        block: () -> Unit,
    ) {
        val e = assertFailsWith<McvmMemoryException> { block() }
        assertEquals(fault, e.fault)
        assertNull(e.type)
        if (index != null) assertEquals(index, e.index)
        if (limit != null) assertEquals(limit, e.limit)
    }

    private companion object {
        const val ITERATIONS = 100_000
        const val TOLERANCE_BYTES = 4_096L
    }
}
