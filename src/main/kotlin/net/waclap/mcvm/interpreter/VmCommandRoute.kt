// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

/**
 * VM の命令からのコマンド実行を、固定の文字列かどうかの情報とともに実行器へ渡す内部の経路（要件 1.2, 2.1, 2.3）。
 *
 * [Mcvm.commandFromVm] の型。[Mcvm.installCommandExecutor] でだけ設定され、公開の [Mcvm.commandExecutor] を
 * 設定し直すと null に戻る。経路が無い場合（利用者独自の実行器）は、公開の [McvmCommandExecutor.execute] が呼ばれる。
 * Minecraft の型を含まない。
 */
internal fun interface VmCommandRoute {
    /**
     * [command] を実行し、結果を返す。
     *
     * 結果と失敗の例外のメッセージは、設置した実行器の `execute` と同じであること。
     * 失敗の例外のメッセージだけが使われるため、スタックトレースを記録しない [McvmCommandException] で通知してよい。
     *
     * @param command 実行するコマンド文字列。
     * @param fixed バイトコードに固定の文字列として書かれたコマンド（rund / evald / runall）なら true。
     *   `run` / `eval` と Kotlin の `run(command)` では false（要件 1.2, 2.1）。
     * @return コマンドの実行結果。
     * @throws McvmCommandException コマンドの実行に失敗したとき。
     */
    fun execute(command: String, fixed: Boolean): Int
}
