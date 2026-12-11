// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PackedArrayTest {
    // ---- memo の例とビット配置（9.1, 9.2） ----

    @Test
    fun `byte array matches memo example`() {
        val a = 0x12
        val b = 0xAB
        val c = 0x7F
        val array = PackedByteArray.create(3)
        array[0] = a.toByte()
        array[1] = b.toByte()
        array[2] = c.toByte()

        assertContentEquals(intArrayOf(3, (a shl 24) or (b shl 16) or (c shl 8)), array.raw)
    }

    @Test
    fun `boolean array packs bits from the most significant bit`() {
        val array = PackedBooleanArray.create(33)
        array[0] = true
        array[2] = true
        array[31] = true
        array[32] = true

        assertContentEquals(intArrayOf(33, (1 shl 31) or (1 shl 29) or 1, 1 shl 31), array.raw)
    }

    @Test
    fun `char array packs two bytes per element big endian`() {
        val array = PackedCharArray.create(3)
        array[0] = 'ሴ'
        array[1] = '￾'
        array[2] = 'a'

        assertContentEquals(intArrayOf(3, (0x1234 shl 16) or 0xFFFE, 'a'.code shl 16), array.raw)
    }

    @Test
    fun `short array packs two bytes per element big endian`() {
        val array = PackedShortArray.create(3)
        array[0] = 0x0102
        array[1] = -1
        array[2] = Short.MIN_VALUE

        assertContentEquals(intArrayOf(3, (0x0102 shl 16) or 0xFFFF, 0x8000 shl 16), array.raw)
    }

    // ---- 作成と実体長の境界: 要素数 0, 1, k, k+1（9.1, 9.3） ----

    @Test
    fun `raw length is 1 plus ceil of n over k at boundaries`() {
        for ((n, words) in listOf(0 to 0, 1 to 1, 32 to 1, 33 to 2)) {
            val array = PackedBooleanArray.create(n)
            assertEquals(1 + words, array.raw.size, "boolean n=$n")
            assertEquals(n, array.size)
            assertEquals(n, array.raw[0])
        }
        for ((n, words) in listOf(0 to 0, 1 to 1, 4 to 1, 5 to 2)) {
            val array = PackedByteArray.create(n)
            assertEquals(1 + words, array.raw.size, "byte n=$n")
            assertEquals(n, array.size)
        }
        for ((n, words) in listOf(0 to 0, 1 to 1, 2 to 1, 3 to 2)) {
            val chars = PackedCharArray.create(n)
            val shorts = PackedShortArray.create(n)
            assertEquals(1 + words, chars.raw.size, "char n=$n")
            assertEquals(1 + words, shorts.raw.size, "short n=$n")
            assertEquals(n, chars.size)
            assertEquals(n, shorts.size)
        }
    }

    @Test
    fun `created arrays are zero filled`() {
        val booleans = PackedBooleanArray.create(33)
        val chars = PackedCharArray.create(3)
        val bytes = PackedByteArray.create(5)
        val shorts = PackedShortArray.create(3)

        for (i in 0 until 33) assertFalse(booleans[i])
        for (i in 0 until 3) assertEquals('\u0000', chars[i])
        for (i in 0 until 5) assertEquals(0.toByte(), bytes[i])
        for (i in 0 until 3) assertEquals(0.toShort(), shorts[i])
    }

    @Test
    fun `size reads logical size from raw index 0`() {
        val array = PackedByteArray(intArrayOf(2, 0x01020000))
        assertEquals(2, array.size)
        assertEquals(1.toByte(), array[0])
        assertEquals(2.toByte(), array[1])
    }

    // ---- 符号付き・符号なしの読み出し（9.4） ----

    @Test
    fun `byte and short are read as signed and char as unsigned`() {
        val bytes = PackedByteArray.create(2)
        bytes[0] = -128
        bytes[1] = 127
        assertEquals((-128).toByte(), bytes[0])
        assertEquals(127.toByte(), bytes[1])

        val shorts = PackedShortArray.create(2)
        shorts[0] = Short.MIN_VALUE
        shorts[1] = Short.MAX_VALUE
        assertEquals(Short.MIN_VALUE, shorts[0])
        assertEquals(Short.MAX_VALUE, shorts[1])

        val chars = PackedCharArray.create(2)
        chars[0] = '￿'
        chars[1] = '耀'
        assertEquals(65535, chars[0].code)
        assertEquals(0x8000, chars[1].code)
    }

    @Test
    fun `boolean round trips true and false`() {
        val array = PackedBooleanArray.create(3)
        array[1] = true
        assertTrue(array[1])
        array[1] = false
        assertFalse(array[1])
    }

    // ---- 隣接要素への非干渉（9.5） ----

    @Test
    fun `writing one element does not disturb neighbours`() {
        val booleans = PackedBooleanArray.create(64)
        for (i in 0 until 64) booleans[i] = true
        booleans[31] = false
        booleans[32] = false
        for (i in 0 until 64) assertEquals(i != 31 && i != 32, booleans[i], "boolean $i")

        val bytes = PackedByteArray.create(8)
        for (i in 0 until 8) bytes[i] = -1
        bytes[3] = 0
        bytes[4] = 0x55
        for (i in 0 until 8) {
            val expected = when (i) { 3 -> 0; 4 -> 0x55; else -> -1 }
            assertEquals(expected.toByte(), bytes[i], "byte $i")
        }

        val chars = PackedCharArray.create(4)
        for (i in 0 until 4) chars[i] = '￿'
        chars[1] = '\u0000'
        chars[2] = 'x'
        assertEquals(listOf('￿', '\u0000', 'x', '￿'), (0 until 4).map { chars[it] })

        val shorts = PackedShortArray.create(4)
        for (i in 0 until 4) shorts[i] = -1
        shorts[0] = 0
        shorts[3] = 0x1234
        assertEquals(listOf<Short>(0, -1, -1, 0x1234), (0 until 4).map { shorts[it] })
    }

    // ---- 範囲外（9.6） ----

    @Test
    fun `out of range index reports ARRAY_INDEX_OUT_OF_RANGE and leaves array unchanged`() {
        val bytes = PackedByteArray.create(5)
        bytes[4] = 9
        val snapshot = bytes.raw.copyOf()

        for (index in listOf(-1, 5, Int.MAX_VALUE, Int.MIN_VALUE)) {
            assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, index, 5) { bytes[index] }
            assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, index, 5) { bytes[index] = 1 }
        }
        assertContentEquals(snapshot, bytes.raw)

        val booleans = PackedBooleanArray.create(32)
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, 32, 32) { booleans[32] = true }
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, -1, 32) { booleans[-1] }
        val chars = PackedCharArray.create(0)
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, 0, 0) { chars[0] }
        val shorts = PackedShortArray.create(3)
        assertFault(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, 3, 3) { shorts[3] = 1 }
    }

    // ---- 負の要素数（9.7） ----

    @Test
    fun `negative size reports NEGATIVE_ARRAY_SIZE`() {
        assertFault(MemoryFault.NEGATIVE_ARRAY_SIZE, -1) { PackedBooleanArray.create(-1) }
        assertFault(MemoryFault.NEGATIVE_ARRAY_SIZE, -2) { PackedCharArray.create(-2) }
        assertFault(MemoryFault.NEGATIVE_ARRAY_SIZE, -3) { PackedByteArray.create(-3) }
        assertFault(MemoryFault.NEGATIVE_ARRAY_SIZE, Int.MIN_VALUE) { PackedShortArray.create(Int.MIN_VALUE) }
    }

    // ---- 不正な実体（9.8） ----

    @Test
    fun `raw without logical size reports MALFORMED_ARRAY`() {
        val empty = intArrayOf()
        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedBooleanArray(empty).size }
        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedCharArray(empty)[0] }
        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedByteArray(empty)[0] = 1 }
        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedShortArray(empty).size }

        val negative = intArrayOf(-1, 0)
        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedByteArray(negative).size }
        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedByteArray(negative)[0] }
    }

    @Test
    fun `raw too short for logical size reports MALFORMED_ARRAY and is not changed`() {
        val raw = intArrayOf(5, 0)
        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedByteArray(raw).size }
        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedByteArray(raw)[4] }
        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedByteArray(raw)[0] = 1 }
        assertContentEquals(intArrayOf(5, 0), raw)

        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedBooleanArray(intArrayOf(33, 0)).size }
        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedCharArray(intArrayOf(3, 0))[2] }
        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedShortArray(intArrayOf(1)).size }
        assertFault(MemoryFault.MALFORMED_ARRAY) { PackedByteArray(intArrayOf(Int.MAX_VALUE)).size }
    }

    @Test
    fun `raw longer than needed is accepted`() {
        val array = PackedByteArray(intArrayOf(1, 0x7F000000, 0))
        assertEquals(1, array.size)
        assertEquals(0x7F.toByte(), array[0])
    }

    // ---- 確保なし（7.4） ----

    private var raws: Array<IntArray> = emptyArray()
    private var sinkInt = 0

    @Test
    fun `element access and rewrapping do not allocate`() {
        val booleanRaw = PackedBooleanArray.create(64).raw
        val charRaw = PackedCharArray.create(8).raw
        val byteRaw = PackedByteArray.create(8).raw
        val shortRaw = PackedShortArray.create(8).raw
        raws = arrayOf(booleanRaw, charRaw, byteRaw, shortRaw)
        var i = 0

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            val index = i and 7
            val booleans = PackedBooleanArray(raws[0])
            booleans[index] = !booleans[index]
            val chars = PackedCharArray(raws[1])
            chars[index] = Char(chars[index].code + 1 and 0xFFFF)
            val packedBytes = PackedByteArray(raws[2])
            packedBytes[index] = (packedBytes[index] + 1).toByte()
            val shorts = PackedShortArray(raws[3])
            shorts[index] = (shorts[index] + 1).toShort()
            sinkInt += booleans.size + chars.size + packedBytes.size + shorts.size
            sinkInt += booleans.raw.size + shorts.raw.size
            i++
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "packed array access should not allocate, but measured $bytes bytes")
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
