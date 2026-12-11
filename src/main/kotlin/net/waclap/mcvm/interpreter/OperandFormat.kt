// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

/**
 * 命令のオペランド形式（要件 19.2）。`docs/instruction-set.md` のオペランド欄の表記に対応する。
 */
enum class OperandFormat {
    /** オペランドなし。 */
    NONE,

    /** 1 バイト定数（`#0`）。符号なしで Int にする。 */
    CONST1,

    /** 2 バイト定数（`#0$2`）。ビッグエンディアン。 */
    CONST2,

    /** 4 バイト定数（`#0$4`）。ビッグエンディアンで符号ビットを含む。 */
    CONST4,

    /** 可変長インデックス 1 個（`$0`）。 */
    INDEX,

    /** 可変長インデックス 2 個（`$0 $1`）。 */
    INDEX2,

    /** 1 バイト定数（`#0`。型インデックス）と可変長インデックス 1 個（`$1`）。 */
    CONST1_INDEX,
}
