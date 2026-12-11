// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * 関数定義が提供する、フレームの各領域サイズの契約（vm-class-model の FrameImage が実装する）。
 *
 * 各値は 0 以上でなければならない。
 */
interface FrameLayout {
    val varListSize: Int
    val longHolderSize: Int
    val stringHolderSize: Int
    val objectHolderSize: Int
    val intArrayHolderSize: Int
    val longArrayHolderSize: Int
    val stringArrayHolderSize: Int
    val objectArrayHolderSize: Int
}
