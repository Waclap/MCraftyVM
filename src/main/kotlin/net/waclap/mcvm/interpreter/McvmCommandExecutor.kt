// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

/**
 * コマンド実行インターフェース（要件 13.1）。Minecraft の型を含まない。
 *
 * vm-minecraft-integration が実装し、VM ごとに 1 つ設定する（要件 13.2）。
 * 実装の中から同じ VM の関数を呼んでもよい（再入）。
 */
fun interface McvmCommandExecutor {
    /**
     * コマンドを実行し結果を返す。
     *
     * 失敗（構文エラー・実行文脈の未設定・実行時エラーなど）は [McvmCommandException] で通知する（要件 13.7）。
     *
     * @param command 実行するコマンド文字列。
     * @return コマンドの実行結果。
     * @throws McvmCommandException コマンドの実行に失敗したとき。
     */
    fun execute(command: String): Int
}
