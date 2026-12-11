// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * パック形式配列の共通ビット演算と検査（要件 9.1, 9.2, 9.5, 9.6, 9.7, 9.8）。
 *
 * 実体は `IntArray` で、`raw[0]` が論理サイズ n、`raw[1..]` に要素を上位ビットから詰める。
 * 1 要素のビット幅を w、1 Int あたりの要素数を k = 32 / w として、
 * 要素 i は語 `1 + i / k`、シフト量 `32 - w * (i % k + 1)` に置かれる。
 */
internal object PackedBits {
    /** Boolean（Z）の 1 要素のビット幅。 */
    const val BOOLEAN_WIDTH = 1

    /** Byte（B）の 1 要素のビット幅。 */
    const val BYTE_WIDTH = 8

    /** Char（C）の 1 要素のビット幅。 */
    const val CHAR_WIDTH = 16

    /** Short（S）の 1 要素のビット幅。 */
    const val SHORT_WIDTH = 16

    private const val INT_BITS = 32

    /** 要素数 [size]・ビット幅 [width] の配列に必要な実体の長さ `1 + ceil(size / k)`。 */
    fun rawLength(size: Int, width: Int): Int {
        val perWord = INT_BITS / width
        return 1 + size / perWord + (if (size % perWord != 0) 1 else 0)
    }

    /** 全要素 0 で論理サイズ [size] の実体を作る。負なら [MemoryFault.NEGATIVE_ARRAY_SIZE]。 */
    fun create(size: Int, width: Int): IntArray {
        if (size < 0) throw McvmMemoryException(MemoryFault.NEGATIVE_ARRAY_SIZE, null, size, -1)
        val raw = IntArray(rawLength(size, width))
        raw[0] = size
        return raw
    }

    /**
     * 実体を検査して論理サイズを返す。論理サイズが無い・負・格納に足りない実体は
     * [MemoryFault.MALFORMED_ARRAY]。
     */
    fun checkedSize(raw: IntArray, width: Int): Int {
        if (raw.isEmpty()) malformed(-1, 0)
        val size = raw[0]
        if (size < 0 || raw.size < rawLength(size, width)) malformed(size, raw.size)
        return size
    }

    /** [index] 番目の要素の [width] ビットを符号なしの Int で返す。 */
    fun read(raw: IntArray, index: Int, width: Int): Int {
        checkIndex(index, checkedSize(raw, width))
        val perWord = INT_BITS / width
        return (raw[1 + index / perWord] ushr shiftOf(index, width, perWord)) and maskOf(width)
    }

    /** [index] 番目の要素だけを [value] の下位 [width] ビットで置き換える。 */
    fun write(raw: IntArray, index: Int, width: Int, value: Int) {
        checkIndex(index, checkedSize(raw, width))
        val perWord = INT_BITS / width
        val word = 1 + index / perWord
        val shift = shiftOf(index, width, perWord)
        val mask = maskOf(width)
        raw[word] = (raw[word] and (mask shl shift).inv()) or ((value and mask) shl shift)
    }

    private fun shiftOf(index: Int, width: Int, perWord: Int): Int = INT_BITS - width * (index % perWord + 1)

    private fun maskOf(width: Int): Int = (1 shl width) - 1

    private fun checkIndex(index: Int, size: Int) {
        if (index !in 0 until size) {
            throw McvmMemoryException(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, null, index, size)
        }
    }

    private fun malformed(index: Int, limit: Int): Nothing =
        throw McvmMemoryException(MemoryFault.MALFORMED_ARRAY, null, index, limit)
}
