// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

/**
 * 現在の tick 番号を返す取得手段（要件 16.5）。
 *
 * 最も外側の呼び出しの開始時にだけ参照され、前回と異なれば命令数を 0 に戻す。
 * vm-minecraft-integration がサーバーの tick 数を返す実装を設定する。
 */
fun interface McvmTickClock {
    /** 現在の tick 番号を返す。 */
    fun currentTick(): Long
}
