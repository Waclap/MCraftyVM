// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import com.mojang.brigadier.context.ContextChain
import com.mojang.brigadier.exceptions.CommandSyntaxException
import net.minecraft.commands.CommandResultCallback
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.execution.ExecutionContext
import net.minecraft.commands.execution.TraceCallbacks
import net.minecraft.resources.Identifier
import net.minecraft.util.profiling.Profiler
import net.minecraft.world.level.gamerules.GameRules
import net.waclap.mcvm.interpreter.CommandFailureKind
import net.waclap.mcvm.interpreter.McvmCommandException

/**
 * Minecraft のコマンドを解析し、新しい [ExecutionContext] で同期実行して結果を返すランナー
 * （要件 2.1, 2.5, 2.7, 2.8, 3.1, 3.2）。
 *
 * vanilla が新しい実行を始めるときと同じ手順を常に行うため、実行中のコマンドや関数の中から呼ばれても、
 * 外側の実行キューに積まれずにその場で実行を終える（2.7）。関数呼び出しを含むコマンドも動く（2.5）。
 * 呼び出し元の文脈オブジェクトは変更しない（要件 2.8 の「文脈は変更せず」はこの意味）。
 * 実行には、文脈の結果コールバックだけを集計用のものに置き換えた新しい文脈（`withCallback`）を使う。
 * 位置・実行者・権限・出力の抑止などは元の文脈と同じため、成功・失敗の表示は vanilla と同じ規則に従う（2.8）。
 * 最終結果は [CommandOutcome] の集計規則で決める。
 *
 * 結果の受け取り方（research.md Decision 1 Follow-up。ゲーム内確認 M1 / M3 / M4 / M9 で判明）:
 * - 各コマンドの結果（フォークした各実行対象・関数呼び出しの戻り値を含む）は、文脈の結果コールバック
 *   （`source.callback()`）にだけ報告される。そのため集計用のコールバックは文脈に付けて渡す。
 * - 最上位フレームの戻り値コールバックには `return` の値しか届かず、`return` はその値を文脈の
 *   結果コールバックにも報告する。二重に数えないよう、vanilla と同じく [CommandResultCallback.EMPTY] を渡す。
 * - 元の文脈に付いていたコールバックとは連結せず置き換える。VM 内部で実行したコマンドの結果を、
 *   VM を呼び出した外側のコマンド（`execute store` など）に届けないためである。
 *
 * 固定コマンドの解析結果の再利用（vm-command-parse-cache 要件 5.2, 7.1, 7.2）:
 * - `rund` / `evald` / `runall` の固定のコマンド文字列は [runFixed] で実行し、解析結果を権限レベルごとに再利用する。
 *   解析はバニラのデータパックの関数と同じく、実行者に依存しないコンパイル用の文脈で 1 回だけ行う。
 *   再利用のときは、各ノードの `requires` を実行時の文脈で確かめ直す。
 *   保持はコマンドツリーの置き換え（`/reload`）とサーバーの停止（[clearFixedCommands]）で破棄し、
 *   件数は上限を超えると最も長く使われていないものから破棄する。
 * - `run` / `eval`・Kotlin からの `run`・この object の [run] は、これまでどおり毎回解析する。
 *   段階的な権限レベル（`LevelBasedPermissionSet`）を持たない文脈と、コンパイル用の文脈では解析できない
 *   コマンド（キャッシュ不可として記録する）も、毎回解析する。
 * - 次の場合は、毎回解析するときと挙動が変わりうる。いずれも、バニラのデータパックの関数の中で
 *   同じコマンドを使ったときと同じ扱いである（7.2）。
 *   1. mod の引数が、解析時に権限以外の文脈の情報を読む場合（実行者に依存しないコンパイル用の文脈で解析される）。
 *   2. 同じ文字列が 2 通りに解釈でき、mod の権限以外の条件で枝が分かれる場合。
 *   3. 解析結果のオブジェクトを実行中に書き換える mod のコマンド（解析結果は実行の間で共有される）。
 *   4. コマンドツリーを置き換えずにコマンドを登録し直す mod（置き換え前の解析結果が残りうる）。
 *
 * 前提条件: サーバースレッドから呼ばれる。
 */
internal object MinecraftCommandRunner : McvmSourceRunner<CommandSourceStack> {
    /** 固定コマンドの解析結果の保持。object のフィールドなので、同じ JVM の全 VM で共有される（vm-command-parse-cache 要件 1.5）。 */
    private val fixedCommands = FixedCommandCache(MinecraftFixedCommandParsing)

    /**
     * [source] の文脈で [command] を解析・実行し、結果を返す。
     *
     * @param source コマンドを実行する文脈。このオブジェクト自体は変更しない。
     * @param command 正規化済み（先頭の `/` を除去済み）のコマンド文字列。
     * @return 集計した最終結果（[CommandOutcome.result]）。
     * @throws McvmCommandException 解析に失敗したとき（Minecraft のメッセージ。文脈には表示しない。3.1）、
     *   実行チェーンにできないとき（`unknown command: <command>`。3.1）、
     *   成功が無くエラーが報告されたとき（3.2）。
     */
    override fun run(source: CommandSourceStack, command: String): Int =
        execute(source, command, parse(source, command).chain)

    /**
     * 固定の文字列の [command] を、保持した解析結果（なければ解析して保持したもの）で実行し、結果を返す
     * （vm-command-parse-cache 要件 1.1, 1.3, 1.4, 1.5）。
     *
     * 実行は [run] と同じ手順なので、結果の集計・表示・失敗の通知は同じになる（1.4）。
     * 実行には [source]（実行時の文脈）を使うため、権限以外の文脈は実行時のものになる（1.3）。
     * 毎回解析するときと挙動が変わりうる場合は、この object の説明を参照（7.1, 7.2）。
     *
     * @param source コマンドを実行する文脈。このオブジェクト自体は変更しない。
     * @param command 正規化済み（先頭の `/` を除去済み）のコマンド文字列。
     * @return 集計した最終結果（[CommandOutcome.result]）。
     * @throws McvmCommandException [run] と同じ。
     */
    fun runFixed(source: CommandSourceStack, command: String): Int =
        execute(source, command, fixedCommands.resolve(source, command).chain)

    /**
     * 保持している固定コマンドの解析結果をすべて破棄する（vm-command-parse-cache 要件 5.2）。
     *
     * サーバーの停止時に呼ばれ、停止したサーバーのコマンドツリーを保持し続けないようにする。
     */
    fun clearFixedCommands() {
        fixedCommands.clear()
    }

    /**
     * 文脈のサーバーのディスパッチャーで [command] を解析し、実行チェーンにする（要件 3.1, 4.2）。
     *
     * 解析エラーは文脈に表示せず、Minecraft のメッセージを持つ [McvmCommandException] にする。
     * 固定コマンドの通常の解析（[MinecraftFixedCommandParsing.parse]）もこれを使うため、失敗のメッセージは同じになる。
     * どちらの失敗にも、実行前の拒否を示す内部の区別（[CommandFailureKind.REJECTED]）を付ける。
     *
     * @param source 解析に使う文脈。
     * @param command 解析するコマンド文字列。
     * @return 実行チェーンと、最上位の文脈の組。
     * @throws McvmCommandException 解析に失敗したとき、または実行チェーンにできないとき。
     */
    internal fun parse(source: CommandSourceStack, command: String): ParsedCommand {
        val parse = source.server.commands.dispatcher.parse(command, source)
        try {
            Commands.validateParseResults(parse)
        } catch (e: CommandSyntaxException) {
            throw McvmCommandException.lightweight(e.message ?: command, e, CommandFailureKind.REJECTED)
        }
        val context = parse.context.build(command)
        val chain = ContextChain.tryFlatten(context).orElse(null)
            ?: throw McvmCommandException.lightweight("unknown command: $command", kind = CommandFailureKind.REJECTED)
        return ParsedCommand(chain, context)
    }

    /**
     * [chain] を [source] の文脈で新しい [ExecutionContext] で同期実行し、集計した結果を返す（要件 2.7, 2.8, 3.2）。
     *
     * @param source コマンドを実行する文脈。このオブジェクト自体は変更しない。
     * @param command 実行するコマンド文字列（追跡と失敗のメッセージに使う）。
     * @param chain 実行する実行チェーン。
     * @return 集計した最終結果（[CommandOutcome.result]）。
     * @throws McvmCommandException 成功が無くエラーが報告されたとき（3.2）。
     */
    private fun execute(source: CommandSourceStack, command: String, chain: ContextChain<CommandSourceStack>): Int {
        val outcome = CommandOutcome()
        val callback = CommandResultCallback { success, value -> outcome.onResult(success, value) }
        val rules = source.level.gameRules
        val commandLimit = maxOf(1, rules.get(GameRules.MAX_COMMAND_SEQUENCE_LENGTH))
        val forkLimit = rules.get(GameRules.MAX_COMMAND_FORKS)
        ExecutionContext<CommandSourceStack>(commandLimit, forkLimit, Profiler.get()).use { context ->
            context.tracer(OutcomeTracer(outcome))
            ExecutionContext.queueInitialCommandExecution(
                context,
                command,
                chain,
                source.withCallback(callback),
                CommandResultCallback.EMPTY,
            )
            context.runCommandQueue()
        }
        return outcome.result(command)
    }

    /**
     * 実行中に報告されたエラーメッセージだけを [outcome] に渡す追跡（要件 3.2）。
     *
     * その他の追跡情報は使わない。
     *
     * @param outcome エラーを渡す集計。
     */
    private class OutcomeTracer(private val outcome: CommandOutcome) : TraceCallbacks {
        override fun onCommand(depth: Int, command: String) {}

        override fun onReturn(depth: Int, command: String, value: Int) {}

        override fun onError(message: String) {
            outcome.onError(message)
        }

        override fun onCall(depth: Int, function: Identifier, size: Int) {}

        override fun close() {}
    }
}
