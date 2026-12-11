// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * 倍々に拡張する [IntArray] で Int を保持する可変長の並び。
 *
 * 要素の読み書きでボクシングによる確保を起こさない（要件 14.1）。アンカーテーブルと例外テーブルの組み立てに使う。
 */
internal class IntList {
    private var buffer: IntArray = EMPTY

    /** 要素数。 */
    var size: Int = 0
        private set

    /** [index] 番目の要素。範囲の検査は呼び出し側が行う。 */
    operator fun get(index: Int): Int = buffer[index]

    /** [index] 番目の要素を [value] に置き換える。範囲の検査は呼び出し側が行う。 */
    operator fun set(index: Int, value: Int) {
        buffer[index] = value
    }

    /** [value] を末尾に追加する。 */
    operator fun plusAssign(value: Int) {
        if (size == buffer.size) buffer = buffer.copyOf(maxOf(MIN_CAPACITY, buffer.size * 2))
        buffer[size++] = value
    }

    /** [index] が有効な要素番号なら true。 */
    infix fun hasIndex(index: Int): Boolean = index in 0..<size

    /** 有効な要素だけを長さちょうどの新しい配列に写して返す。 */
    fun toIntArray(): IntArray = buffer.copyOf(size)

    private companion object {
        val EMPTY = IntArray(0)
        const val MIN_CAPACITY = 8
    }
}
