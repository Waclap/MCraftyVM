// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * メモリ操作で検出される異常の種類（要件 12.1）。
 *
 * 組み込み例外への変換は上位の層（vm-interpreter）が行う（要件 12.4）。
 */
enum class MemoryFault {
    /** 満杯のスタックへの push（2.7, 4.5）。 */
    STACK_OVERFLOW,

    /** 空のスタックからの pop / peek（2.8, 4.5）。 */
    STACK_UNDERFLOW,

    /** 変数リスト・ホルダーの範囲外（5.3）。 */
    LOCAL_INDEX_OUT_OF_RANGE,

    /** Packed / Virtual 配列の範囲外（9.6, 10.4）。 */
    ARRAY_INDEX_OUT_OF_RANGE,

    /** 負の要素数での作成（9.7, 10.5, 11.5）。 */
    NEGATIVE_ARRAY_SIZE,

    /** パック形式として不正な実体（9.8）。 */
    MALFORMED_ARRAY,

    /** フレーム生成時の共有領域不足（6.3）。 */
    AREA_EXHAUSTED,

    /** 最大ネスト数超過（6.4）。 */
    FRAME_DEPTH_EXCEEDED,

    /** フレームが無い状態での領域アクセス・破棄（5.4, 6.7）。 */
    NO_FRAME,

    /** 記録数の超過（8.6）。 */
    STACK_MARK_OVERFLOW,

    /** 無効・存在しない目印（8.7）。 */
    INVALID_STACK_MARK,
}
