// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

/**
 * コマンドの失敗（[McvmCommandException]）の内部の区別。
 *
 * 失敗を作る側が「何が起きたか」だけを示す。利用者が作る例外は、常に [FAILED] になる。
 */
internal enum class CommandFailureKind {
    /** 実行の失敗、または区別が分からない失敗。既定値。 */
    FAILED,

    /** コマンドを実行する前に拒否した（解析の失敗、文脈なし、入れ子の超過）。 */
    REJECTED,

    /** コマンドの処理から出た例外を包んだもの。元の例外は [Throwable.cause] にある。 */
    WRAPPED,
}
