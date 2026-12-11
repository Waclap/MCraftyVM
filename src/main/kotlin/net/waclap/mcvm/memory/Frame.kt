// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * 関数 1 回の実行状態を表す極小のフレーム（要件 6.1, 6.8, 7.1）。
 *
 * 変数リスト・ホルダーの実体は [McvmMemory] の共有領域にあり、フレームはサイズだけを持つ。
 * フィールドは Int 10 個（サイズ 8 個・[pc]・[markBase]）と参照 2 個（[layout]・[caller]）のみで、
 * 配列・コレクション・ボックス型のフィールドを持たない（生成 1 回あたりの確保を 100 バイト以内に保つ）。
 *
 * 生成は [McvmMemory.createFrame] だけが行う。
 *
 * @property layout 関数定義（FrameImage）への参照。
 * @property caller 呼び出し元フレーム（最初のフレームでは null）。
 * @property markBase 生成時点のスタック位置の記録数（破棄時にここまで記録を戻す）。
 */
class Frame internal constructor(
    val layout: FrameLayout,
    internal val caller: Frame?,
    internal val markBase: Int,
) {
    // 以下 8 個は生成時に layout から写す（関数定義の値が後から変わってもフレームのサイズは変わらない）
    val varListSize: Int = layout.varListSize
    val longHolderSize: Int = layout.longHolderSize
    val stringHolderSize: Int = layout.stringHolderSize
    val objectHolderSize: Int = layout.objectHolderSize
    val intArrayHolderSize: Int = layout.intArrayHolderSize
    val longArrayHolderSize: Int = layout.longArrayHolderSize
    val stringArrayHolderSize: Int = layout.stringArrayHolderSize
    val objectArrayHolderSize: Int = layout.objectArrayHolderSize

    /** プログラムカウンタ。0 から始まり、vm-interpreter が読み書きする。 */
    var pc: Int = 0
}
