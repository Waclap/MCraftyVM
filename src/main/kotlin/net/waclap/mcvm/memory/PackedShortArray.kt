// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * Short（S、2 バイト/要素、符号付き）のパック形式配列（要件 9.1–9.8, 11.3）。
 *
 * [raw] は IntArray スタックの実体そのもの。コンストラクタは包むだけで検査せず確保もしない（要件 7.4）。
 * 検査は [size] / [get] / [set] の時に行う。
 */
@JvmInline
value class PackedShortArray(val raw: IntArray) {
    /** 論理サイズ（`raw[0]`）。 */
    val size: Int
        get() = PackedBits.checkedSize(raw, PackedBits.SHORT_WIDTH)

    /** [index] 番目の要素（符号付き）。 */
    operator fun get(index: Int): Short = PackedBits.read(raw, index, PackedBits.SHORT_WIDTH).toShort()

    /** [index] 番目の要素だけを [value] に書き換える。 */
    operator fun set(index: Int, value: Short) {
        PackedBits.write(raw, index, PackedBits.SHORT_WIDTH, value.toInt())
    }

    companion object {
        /** 全要素 0 の要素数 [size] の配列を作る。負なら [MemoryFault.NEGATIVE_ARRAY_SIZE]。 */
        fun create(size: Int): PackedShortArray = PackedShortArray(PackedBits.create(size, PackedBits.SHORT_WIDTH))
    }
}
