// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import com.mojang.brigadier.ResultConsumer
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.context.ContextChain
import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.brigadier.tree.LiteralCommandNode
import net.waclap.mcvm.interpreter.McvmCommandException

/**
 * 検査済みの修飾（`execute` の `as @a at @s` など）と、その展開（vm-source-instructions 要件 1.3, 1.4, 2.2–2.5, 2.10）。
 *
 * 解析結果だけを持ち、文脈は持たないので、別の文脈から何度でも展開できる。
 * Brigadier だけに依存し、Minecraft に依存しない。
 *
 * @param S 文脈の型。
 * @property stages 修飾 1 つごとの段階（適用する順）。[of] で検査したものを渡す。
 */
internal class SourceModifiers<S : Any>(val stages: List<CommandContext<S>>) {
    /**
     * [source] を起点に修飾を左から順に適用し、文脈の一覧を返す（要件 1.3, 1.4）。
     *
     * 各段階を、前の段階で得たすべての文脈へ順に適用する。`execute` と違い、分かれた後の個別の失敗も飛ばさない（2.4）。
     * 件数は `execute` と同じく、1 つの文脈の結果を加えるたびに段階ごとに判定する。[forkLimit] に等しい件数も失敗になる（2.5）。
     * 失敗は文脈へ表示しない（2.10）。修飾が投げた実行時例外は、変換せずにそのまま伝える。
     *
     * @param source 展開の起点の文脈。
     * @param forkLimit 件数の上限。
     * @return 展開した文脈の一覧。0 件でもよい。
     * @throws McvmCommandException 修飾の適用に失敗したとき（元のエラー文を持つ）、件数が上限に達したとき。
     */
    fun expand(source: S, forkLimit: Int): List<S> =
        stages.fold(listOf(source)) { sources, stage -> stage.applyToAll(sources, forkLimit) }

    private fun CommandContext<S>.applyToAll(sources: List<S>, forkLimit: Int): List<S> {
        val results = mutableListOf<S>()
        for (source in sources) {
            val added = applyTo(source)
            if (results.size + added.size >= forkLimit) {
                throw McvmCommandException.lightweight("too many command sources (limit: $forkLimit)")
            }
            results += added
        }
        return results
    }

    private fun CommandContext<S>.applyTo(source: S): Collection<S> =
        try {
            ContextChain.runModifier(this, source, ResultConsumer { _, _, _ -> }, false)
        } catch (e: CommandSyntaxException) {
            throw McvmCommandException.lightweight(e.message.orEmpty(), e)
        }

    companion object {
        /**
         * 解析した文脈の全段階を検査する（要件 2.2, 2.3）。修飾は 1 つも適用しない。
         *
         * 修飾として完結した段階だけが、修飾の処理（`redirectModifier`）を持つ。`run` と、途中で終わった段階は持たない。
         * `if entity @a` のように、コマンドとしても実行できる段階は、修飾の処理を持つので受け付ける。
         *
         * @param context 解析で作った最上位の文脈。`child` をたどると各段階の文脈になる。
         * @param modifiers 修飾文字列（エラー文に使う）。
         * @param isSupported 修飾の処理を持つ段階が、展開の対象かどうか。
         * @throws McvmCommandException `run` を含むとき、修飾が途中で終わっているとき、対象外の修飾を含むとき。
         */
        fun <S : Any> of(
            context: CommandContext<S>,
            modifiers: String,
            isSupported: (CommandContext<S>) -> Boolean,
        ): SourceModifiers<S> {
            val stages = generateSequence(context) { it.child }.toList()
            for (stage in stages) {
                val problem = when {
                    stage.redirectModifier == null ->
                        if (stage hasLiteral "run") "source modifiers must not contain 'run'" else "incomplete source modifiers"
                    !isSupported(stage) -> "unsupported source modifier"
                    else -> continue
                }
                throw McvmCommandException.lightweight("$problem: $modifiers")
            }
            return SourceModifiers(stages)
        }

        /** 固定の語 [literal]（`run` など）のノードを通った段階か。引数の名前や値が同じものは含めない。 */
        internal infix fun CommandContext<*>.hasLiteral(literal: String): Boolean =
            nodes.any { (it.node as? LiteralCommandNode<*>)?.literal == literal }
    }
}
