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
 */
class MinecraftCommandExecutor internal constructor() :
    McvmSourceStack<CommandSourceStack>(MinecraftCommandRunner) {
    /** 固定の文字列のコマンドは、保持した解析結果を使って実行する（vm-command-parse-cache 要件 1.1, 2.2）。 */
    override fun runFixed(source: CommandSourceStack, command: String): Int =
        MinecraftCommandRunner.runFixed(source, command)
}
