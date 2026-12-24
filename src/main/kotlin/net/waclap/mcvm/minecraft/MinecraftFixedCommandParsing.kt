// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.context.ContextChain
import com.mojang.brigadier.exceptions.CommandSyntaxException
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.minecraft.server.permissions.PermissionLevel

/**
 * [FixedCommandParsing] の Minecraft 実装（要件 2.4, 3.2, 3.4, 5.3）。
 *
 * - 権限レベルは、文脈の権限が段階的な権限レベル（[LevelBasedPermissionSet]）で表されるときだけ返す（2.4）。
 * - 保持用の解析は、実行者に依存しないコンパイル用の文脈（[Commands.createCompilationContext]）で行う。
 *   そのため結果は実行の順序に依存せず（3.4）、ワールド・エンティティ・サーバーを参照しない（5.3）。
 * - 再利用の前に、解析結果がたどる各段階の使用可否を現在の文脈で判定し直す（3.2）。
 * - 通常の解析は [MinecraftCommandRunner.parse] と同じで、失敗も同じエラーになる（4.2）。
 *
 * 状態を持たない。前提条件: サーバースレッドから呼ばれる。
 */
internal object MinecraftFixedCommandParsing :
    FixedCommandParsing<CommandSourceStack, PermissionLevel, ParsedCommand> {
    override fun treeOf(source: CommandSourceStack): Any = source.server.commands.dispatcher

    override fun levelOf(source: CommandSourceStack): PermissionLevel? =
        (source.permissions() as? LevelBasedPermissionSet)?.level()

    /**
     * [level] の権限だけを持つコンパイル用の文脈で、[tree] を使って [command] を解析する（要件 3.4, 5.3）。
     *
     * @return 解析結果。[tree] がディスパッチャーでないとき、解析に失敗したとき、
     *   実行チェーンにできないときは null。
     */
    override fun parseForCache(tree: Any, level: PermissionLevel, command: String): ParsedCommand? {
        @Suppress("UNCHECKED_CAST")
        val dispatcher = tree as? CommandDispatcher<CommandSourceStack> ?: return null
        val compilationSource = Commands.createCompilationContext(LevelBasedPermissionSet.forLevel(level))
        val parse = dispatcher.parse(command, compilationSource)
        try {
            Commands.validateParseResults(parse)
        } catch (_: CommandSyntaxException) {
            return null
        }
        val context = parse.context.build(command)
        val chain = ContextChain.tryFlatten(context).orElse(null) ?: return null
        return ParsedCommand(chain, context)
    }

    /** 最上位の文脈から `child` をたどり、すべての段階のノードが [source] で使用を許されているか（要件 3.2）。 */
    override fun isUsableBy(parsed: ParsedCommand, source: CommandSourceStack): Boolean =
        generateSequence(parsed.context) { it.child }
            .all { context -> context allowsUseBy source }

    override fun parse(source: CommandSourceStack, command: String): ParsedCommand =
        MinecraftCommandRunner.parse(source, command)

    /** この文脈でたどったノードがすべて [source] で使用を許されているか。 */
    internal infix fun CommandContext<CommandSourceStack>.allowsUseBy(source: CommandSourceStack): Boolean =
        nodes.all { parsedNode -> parsedNode.node.canUse(source) }
}
