// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * メモリ操作の異常を種類と原因情報つきで通知する例外（要件 12.1, 12.2）。
 *
 * 捕捉コストを抑えるためスタックトレースを生成しない。組み込み例外への変換は行わない（要件 12.4）。
 *
 * @property fault 異常の種類。
 * @property type 対象のスタックまたは領域。配列・フレーム数・記録の異常では null。
 * @property index 問題の番号・要求サイズ（該当なしは -1）。
 * @property limit その時点の上限・サイズ（該当なしは -1）。
 */
class McvmMemoryException(
    val fault: MemoryFault,
    val type: StackType?,
    val index: Int,
    val limit: Int,
) : RuntimeException(describe(fault, type, index, limit), null, false, false) {
    private companion object {
        fun describe(fault: MemoryFault, type: StackType?, index: Int, limit: Int): String =
            "$fault (target=${type ?: "none"}, index=$index, limit=$limit)"
    }
}
