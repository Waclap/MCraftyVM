// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * Boolean（Z、1 ビット/要素）のパック形式配列（要件 9.1–9.8, 11.3）。
 *
 * [raw] は IntArray スタックの実体そのもの。コンストラクタは包むだけで検査せず確保もしない（要件 7.4）。
 * 検査は [size] / [get] / [set] の時に行う。
 */
@JvmInline
value class PackedBooleanArray(val raw: IntArray) {
    /** 論理サイズ（`raw[0]`）。 */
    val size: Int
        get() = PackedBits.checkedSize(raw, PackedBits.BOOLEAN_WIDTH)

    /** [index] 番目の要素。 */
    operator fun get(index: Int): Boolean = PackedBits.read(raw, index, PackedBits.BOOLEAN_WIDTH) != 0

    /** [index] 番目の要素だけを [value] に書き換える。 */
    operator fun set(index: Int, value: Boolean) {
        PackedBits.write(raw, index, PackedBits.BOOLEAN_WIDTH, if (value) 1 else 0)
    }

    companion object {
        /** 全要素 false の要素数 [size] の配列を作る。負なら [MemoryFault.NEGATIVE_ARRAY_SIZE]。 */
        fun create(size: Int): PackedBooleanArray = PackedBooleanArray(PackedBits.create(size, PackedBits.BOOLEAN_WIDTH))
    }
}
