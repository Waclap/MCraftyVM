// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * スタック位置の記録を指す目印。値は記録領域内の記録番号。
 *
 * ボックス化を避けるため `StackMark?` の代わりに番兵 [NONE] で「記録なし」を表す（要件 8.10）。
 */
@JvmInline
value class StackMark internal constructor(val id: Int) {
    /** 「記録なし」の番兵なら true。 */
    val isNone: Boolean
        get() = id == NONE_ID

    companion object {
        private const val NONE_ID = -1

        /** 「記録なし」を表す番兵（id = -1）。 */
        val NONE: StackMark = StackMark(NONE_ID)
    }
}
