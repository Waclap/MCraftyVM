// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * Double（D）の Virtual 配列（要件 10.1–10.5, 7.4, 11.3）。
 *
 * [raw] は LongArray スタックの実体そのもので、各要素に Double のビット列（`toBits()`）を持つ。
 * コンストラクタは包むだけで確保しない（要件 7.4）。範囲外は JVM の例外に任せず明示的に検査する。
 */
@JvmInline
value class VirtualDoubleArray(val raw: LongArray) {
    /** 要素数（実体の長さ）。 */
    val size: Int
        get() = raw.size

    /** [index] 番目の要素をビット列から戻して返す。 */
    operator fun get(index: Int): Double = Double.fromBits(raw[checkIndex(index, raw.size)])

    /** [index] 番目の要素に [value] のビット列を格納する。 */
    operator fun set(index: Int, value: Double) {
        raw[checkIndex(index, raw.size)] = value.toBits()
    }

    companion object {
        /** 全要素 0.0 の要素数 [size] の配列を作る。負なら [MemoryFault.NEGATIVE_ARRAY_SIZE]。 */
        fun create(size: Int): VirtualDoubleArray {
            if (size < 0) throw McvmMemoryException(MemoryFault.NEGATIVE_ARRAY_SIZE, null, size, -1)
            return VirtualDoubleArray(LongArray(size))
        }

        private fun checkIndex(index: Int, size: Int): Int {
            if (index !in 0 until size) {
                throw McvmMemoryException(MemoryFault.ARRAY_INDEX_OUT_OF_RANGE, null, index, size)
            }
            return index
        }
    }
}
