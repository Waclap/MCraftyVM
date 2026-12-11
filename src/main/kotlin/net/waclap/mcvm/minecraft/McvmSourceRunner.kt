// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import net.waclap.mcvm.interpreter.McvmCommandException

/**
 * 文脈付きで 1 つのコマンドを実行する契約（要件 2.1, 7.1）。
 *
 * [McvmSourceStack] は最上位の文脈とコマンド文字列をこの契約に渡して実行する。
 * Minecraft に依存しないため、単体テストでは文字列などを文脈とする偽の実装を使える。
 *
 * @param S 文脈の型。
 */
fun interface McvmSourceRunner<S : Any> {
    /**
     * [source] の文脈で [command] を実行し、結果を返す。
     *
     * @param source コマンドを実行する文脈。
     * @param command 正規化済み（先頭の `/` を除去済み）のコマンド文字列。
     * @return コマンドの実行結果。
     * @throws McvmCommandException コマンドの実行に失敗したとき。
     */
    fun run(source: S, command: String): Int
}
