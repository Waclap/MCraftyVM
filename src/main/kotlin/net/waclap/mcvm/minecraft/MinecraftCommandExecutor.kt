// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import net.minecraft.commands.CommandSourceStack

/**
 * [CommandSourceStack] を文脈とし、[MinecraftCommandRunner] でコマンドを実行する VM の実行器（要件 1.9, 2.1）。
 *
 * 利用者が直接作る必要はない（`vm.pushSource` が初回に設置する）。
 * 型として公開するのは、`vm.commandExecutor` の判別と、テスト・診断のため。
 * VM ごとに 1 つ設置されるため、文脈スタックは VM ごとに独立する（1.9）。
 *
 * 命令 `src_with` / `src_withd` による修飾の展開にも対応する（vm-source-instructions 要件 1.1, 1.2）。
 * ただし、対応するのは `vm.pushSource` が設置した状態の間だけである。`vm.commandExecutor` に値を代入すると、
 * 取り出しておいたこの実行器を元に戻す場合でも対応が解除される。その後もコマンドは実行できるが、
 * `src_with` / `src_withd` はコマンド失敗になり、例外時の文脈スタックの巻き戻しも行われない。
 * 再び対応させるには、`vm.commandExecutor` を null にしてから `vm.pushSource` で新しい実行器を設置する
 * （積んでいた文脈は引き継がれない）。
 */
class MinecraftCommandExecutor internal constructor() :
    McvmSourceStack<CommandSourceStack>(MinecraftCommandRunner) {
    /** 固定の文字列のコマンドは、保持した解析結果を使って実行する（vm-command-parse-cache 要件 1.1, 2.2）。 */
    override fun runFixed(source: CommandSourceStack, command: String): Int =
        MinecraftCommandRunner.runFixed(source, command)

    /** 修飾を `execute` と同じ規則で展開する。固定の修飾文字列は、保持した解析結果を使う（vm-source-instructions 要件 1.3, 7.1）。 */
    override fun expandSource(
        source: CommandSourceStack,
        modifiers: String,
        fixed: Boolean,
    ): List<CommandSourceStack> = MinecraftSourceExpander.expand(source, modifiers, fixed)
}
