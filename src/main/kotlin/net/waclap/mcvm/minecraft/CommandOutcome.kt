// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import net.waclap.mcvm.interpreter.McvmCommandException

/**
 * 1 回のコマンド実行で報告された結果とエラーを集計し、最終結果を決める（要件 2.2–2.4, 3.2）。
 *
 * コマンド 1 回ごとに新しく作り、実行中の報告を [onResult]・[onError] で受け取ってから [result] を呼ぶ。
 * Minecraft に依存しない。
 */
internal class CommandOutcome {
    private var successCount = 0
    private var successSum = 0
    private val errors = mutableListOf<String>()

    /**
     * 実行対象 1 つ分の結果を受け取る。
     *
     * 成功なら [value] を合計に加え、成功数を増やす。失敗は最終結果に影響しない。
     *
     * @param success 成功として報告されたか。
     * @param value 報告された値。
     */
    fun onResult(success: Boolean, value: Int) {
        if (success) {
            successCount++
            successSum += value
        }
    }

    /**
     * 実行中に報告されたエラーメッセージを、報告順に保持する。
     *
     * @param message 報告されたメッセージ（空文字列を含む）。
     */
    fun onError(message: String) {
        errors += message
    }

    /**
     * 集計から最終結果を決める。
     *
     * - 成功が 1 つ以上: 成功値の合計（`Int` の加算。要件 2.2, 2.3）。
     * - 成功が無くエラーがある: 空でないメッセージを "; " で連結した [McvmCommandException] を投げる。
     *   空でないメッセージが無ければ `command failed: <command>` を使う（要件 3.2）。
     * - どちらも無い: 0（エラーを伴わない失敗の報告を含む。要件 2.4）。
     *
     * @param command 実行したコマンド文字列（エラーメッセージが空のときに使う）。
     * @return 最終結果。
     * @throws McvmCommandException 成功が無くエラーが報告されたとき。
     */
    fun result(command: String): Int {
        if (successCount > 0) return successSum
        if (errors.isEmpty()) return 0
        val message = errors.filter { it.isNotEmpty() }.joinToString("; ")
        throw McvmCommandException.lightweight(message.ifEmpty { "command failed: $command" })
    }
}
