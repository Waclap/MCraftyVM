// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.context.ContextChain
import net.minecraft.commands.CommandSourceStack

/**
 * 解析したコマンドの実行チェーンと、その元になった最上位の [CommandContext] の組（要件 3.2）。
 *
 * [context] は、保持した解析結果を再利用する前に、各段階の使用可否（`canUse`）を
 * 現在の文脈で判定し直すために使う。
 *
 * @property chain 実行に使う実行チェーン。
 * @property context 解析で作った最上位の文脈。`child` をたどると各段階の文脈になる。
 */
internal class ParsedCommand(
    val chain: ContextChain<CommandSourceStack>,
    val context: CommandContext<CommandSourceStack>,
)
