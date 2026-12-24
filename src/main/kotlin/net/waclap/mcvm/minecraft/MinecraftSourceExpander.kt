// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.ParseResults
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.exceptions.CommandSyntaxException
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.execution.CustomModifierExecutor
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.minecraft.server.permissions.PermissionLevel
import net.minecraft.world.level.gamerules.GameRules
import net.waclap.mcvm.interpreter.McvmCommandException
import net.waclap.mcvm.minecraft.MinecraftFixedCommandParsing.allowsUseBy
import net.waclap.mcvm.minecraft.SourceModifiers.Companion.hasLiteral

/**
 * Minecraft の `execute` のコマンドツリーで修飾文字列を解析し、文脈の一覧に展開する
 * （vm-source-instructions 要件 1.3, 2.1–2.5, 7.1–7.11）。
 *
 * 固定の修飾文字列の解析結果は、固定コマンドと同じ規則（[FixedCommandCache]）で保持して再利用する。
 * 保持は [MinecraftCommandRunner] のものとは別なので、互いの項目を追い出さない（7.11）。
 * 保持するのは、実行者に依存しないコンパイル用の文脈で解析した段階だけで、展開した一覧は保持しない（7.2, 7.9）。
 * 修飾は、展開のたびに現在の文脈で適用する（[SourceModifiers.expand]）。
 *
 * 前提条件: サーバースレッドから呼ばれる。
 */
internal object MinecraftSourceExpander :
    FixedCommandParsing<CommandSourceStack, PermissionLevel, SourceModifiers<CommandSourceStack>> {
    /** 固定の修飾文字列の解析結果の保持。object のフィールドなので、同じ JVM の全 VM で共有される。 */
    private val fixedModifiers = FixedCommandCache(this)

    /**
     * [source] を起点に [modifiers] を展開する（要件 1.3, 7.1, 7.4）。
     *
     * 件数の上限は、展開のたびに [source] のワールドのゲームルールから読む（2.5）。
     *
     * @param source 展開の起点の文脈。このオブジェクト自体は変更しない。
     * @param modifiers 修飾文字列（`execute` と `run` を含まない）。
     * @param fixed 固定の文字列なら true（解析結果を再利用する）。false なら毎回解析し、保持しない。
     * @return 展開した文脈の一覧。0 件でもよい。
     * @throws McvmCommandException 解析・検査・修飾の適用に失敗したとき、件数が上限に達したとき。
     */
    fun expand(source: CommandSourceStack, modifiers: String, fixed: Boolean): List<CommandSourceStack> {
        val parsed = if (fixed) fixedModifiers.resolve(source, modifiers) else parse(source, modifiers)
        return parsed.expand(source, source.level.gameRules.get(GameRules.MAX_COMMAND_FORKS))
    }

    /** 保持している解析結果をすべて破棄する。サーバーの停止時に呼ばれる（要件 7.8）。 */
    fun clear() {
        fixedModifiers.clear()
    }

    override fun treeOf(source: CommandSourceStack): Any = MinecraftFixedCommandParsing.treeOf(source)

    override fun levelOf(source: CommandSourceStack): PermissionLevel? = MinecraftFixedCommandParsing.levelOf(source)

    /**
     * [level] の権限だけを持つコンパイル用の文脈で解析する（要件 7.5, 7.9）。
     *
     * @return 解析結果。[tree] がディスパッチャーでないとき、解析または検査に失敗したときは null。
     */
    override fun parseForCache(
        tree: Any,
        level: PermissionLevel,
        command: String,
    ): SourceModifiers<CommandSourceStack>? {
        @Suppress("UNCHECKED_CAST")
        val dispatcher = tree as? CommandDispatcher<CommandSourceStack> ?: return null
        val compilationSource = Commands.createCompilationContext(LevelBasedPermissionSet.forLevel(level))
        return try {
            parseModifiers(dispatcher, compilationSource, command)
        } catch (_: McvmCommandException) {
            null
        }
    }

    /** 全段階のノード（最初の段階の `execute` を含む）が [source] で使用を許されているか（要件 7.6）。 */
    override fun isUsableBy(parsed: SourceModifiers<CommandSourceStack>, source: CommandSourceStack): Boolean =
        parsed.stages.all { stage -> stage allowsUseBy source }

    override fun parse(source: CommandSourceStack, command: String): SourceModifiers<CommandSourceStack> =
        parseModifiers(source.server.commands.dispatcher, source, command)

    /**
     * [dispatcher] の `execute` で [modifiers] を解析し、全段階を検査する（要件 2.1–2.3）。修飾は 1 つも適用しない。
     *
     * @param S 文脈の型。
     * @param dispatcher `execute` を持つディスパッチャー。
     * @param source 解析に使う文脈。
     * @param modifiers 修飾文字列。
     * @param validate 解析結果に誤りがあれば [CommandSyntaxException] を投げる検査。既定は Minecraft の検査。
     *   Minecraft を起動しないテストでは [Commands] を使えないため、差し替えられるようにする。
     * @return 検査済みの修飾。
     * @throws McvmCommandException 空・途中で終わる・`run` を含む・対象外の修飾を含むとき（原因と [modifiers] を持つ）、
     *   構文か権限の誤りがあるとき（Minecraft のエラー文を持つ）。
     */
    internal fun <S : Any> parseModifiers(
        dispatcher: CommandDispatcher<S>,
        source: S,
        modifiers: String,
        validate: (ParseResults<S>) -> Unit = { Commands.validateParseResults(it) },
    ): SourceModifiers<S> {
        if (modifiers.isBlank()) throw McvmCommandException.lightweight("empty source modifiers: $modifiers")
        val input = "execute $modifiers"
        val parse = dispatcher.parse(input, source)
        val context = parse.context.build(input)
        try {
            validate(parse)
        } catch (e: CommandSyntaxException) {
            // `run` の後のコマンドの誤りと、末尾の空白だけが残った誤りは、検査に原因を示させる（2.2）
            if (context.reachesRun() || parse.reader.remaining.isBlank()) check(context, modifiers)
            throw McvmCommandException.lightweight(e.message ?: input, e)
        }
        return check(context, modifiers)
    }

    private fun <S : Any> check(context: CommandContext<S>, modifiers: String): SourceModifiers<S> =
        SourceModifiers.of(context, modifiers) { stage -> stage.isSupported() }

    private fun CommandContext<*>.reachesRun(): Boolean =
        generateSequence(this) { it.child }.any { stage -> stage hasLiteral "run" }

    /** `store` と、独自の仕組みで動く修飾（`if function` など）は、修飾だけでは展開できない（要件 2.3）。 */
    private fun CommandContext<*>.isSupported(): Boolean =
        !(this hasLiteral "store") && redirectModifier !is CustomModifierExecutor<*>
}
