// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import net.waclap.mcvm.interpreter.McvmCommandException
import net.waclap.mcvm.interpreter.McvmCommandExecutor
import net.waclap.mcvm.interpreter.McvmInstructionLimitException
import net.waclap.mcvm.interpreter.McvmRuntimeException

/**
 * VM ごとのコマンド実行文脈のスタックと、最上位の文脈でコマンドを実行する実行器（要件 1.1–1.6, 2.1, 2.6, 3.3–3.5, 5.5）。
 *
 * 文脈は [push] で積み、[pop] で取り除く。コマンドは [execute] で、一番上の文脈を使って [runner] に実行させる。
 * 単一スレッド（サーバースレッド）から使う前提で、同期化しない。Minecraft に依存しない。
 *
 * @param S 文脈の型。
 * @param runner 文脈付きで 1 つのコマンドを実行する契約。
 * @param maxNesting [execute] の入れ子の深さの上限（要件 5.5）。既定は [MAX_COMMAND_NESTING]。テストでは小さい値を渡す。
 */
open class McvmSourceStack<S : Any>(
    private val runner: McvmSourceRunner<S>,
    private val maxNesting: Int = MAX_COMMAND_NESTING,
) : McvmCommandExecutor {
    companion object {
        /** [execute] の入れ子の深さの既定の上限。 */
        const val MAX_COMMAND_NESTING: Int = 32
    }

    private val sources = ArrayDeque<S>()

    /** 実行契約の実行中の [execute] の入れ子の深さ。 */
    private var nesting = 0

    /** 積まれている文脈の数（要件 1.4）。 */
    val size: Int get() = sources.size

    /**
     * [source] を一番上に積み、以後のコマンド実行に使う（要件 1.1, 1.3）。
     *
     * @param source 積む文脈。
     */
    fun push(source: S) {
        sources.addLast(source)
    }

    /**
     * 一番上の文脈を取り除いて返す（要件 1.2）。
     *
     * @return 取り除いた文脈。
     * @throws IllegalStateException 文脈が 1 つも積まれていないとき。状態は変わらない（要件 1.5）。
     */
    fun pop(): S =
        sources.removeLastOrNull() ?: throw IllegalStateException("popSource called without a matching pushSource")

    /**
     * 一番上の文脈を返す（要件 1.3, 1.4）。
     *
     * @return 一番上の文脈。積まれていなければ null。
     */
    fun peek(): S? = sources.lastOrNull()

    /**
     * [source] を積んで [block] を実行し、例外で終わっても必ず取り除く（要件 1.6）。
     *
     * @param source 処理の間だけ積む文脈。
     * @param block 実行する処理。
     * @return [block] の結果。
     */
    inline fun <R> withSource(source: S, block: () -> R): R {
        push(source)
        try {
            return block()
        } finally {
            pop()
        }
    }

    /**
     * 一番上の文脈でコマンドを実行し、結果を返す（要件 2.1, 2.6, 3.3–3.5, 5.5）。
     *
     * - 先頭の `/` は 1 つだけ取り除く（2.6）。
     * - 入れ子の深さが [maxNesting] に達していれば、実行契約を呼ばずにコマンド失敗にする（5.5）。
     *   同期実行による VM → コマンド → VM の再帰が `StackOverflowError` になる前に、捕捉できる失敗として止める。
     * - [McvmCommandException] と [McvmRuntimeException]（[McvmInstructionLimitException] を含む）はそのまま送出する（3.4）。
     * - その他の [Exception]（検査例外を含む）は、原因を保持した [McvmCommandException] に包む（3.5）。
     * - [Error] は捕捉しない。
     *
     * 文脈スタックは変更しない。例外で抜けても入れ子の深さは呼び出し前の値に戻る。
     *
     * @param command 実行するコマンド文字列。
     * @return コマンドの実行結果。
     * 送出する [McvmCommandException] は常にスタックトレースを持つ。
     *
     * @throws McvmCommandException 文脈が無いとき（3.3）、入れ子が深すぎるとき、実行に失敗したとき。
     */
    final override fun execute(command: String): Int =
        try {
            executeFromVm(command, fixed = false)
        } catch (e: McvmCommandException) {
            throw e.withStackTrace()
        }

    /**
     * VM の命令から呼ばれる実行（`Mcvm.commandFromVm`）。規則は [execute] と同じだが、
     * 送出する [McvmCommandException] はスタックトレースを記録していないことがある（メッセージだけが使われるため）。
     *
     * [fixed] が true（`rund` / `evald` / `runall` の固定の文字列）なら [runFixed] を、false なら [runner] を呼ぶ
     * （vm-command-parse-cache 要件 2.2）。文脈が無い・入れ子の上限・例外の分類・`/` の除去の規則は [fixed] によらず同じ。
     *
     * @param command 実行するコマンド文字列。
     * @param fixed 命令に埋め込まれた固定の文字列かどうか。
     * @return コマンドの実行結果。
     */
    internal fun executeFromVm(command: String, fixed: Boolean): Int {
        val source = peek() ?: throw McvmCommandException.lightweight("no command source: $command")
        val normalized = command.removePrefix("/")
        if (nesting >= maxNesting) {
            throw McvmCommandException.lightweight("command nesting too deep ($maxNesting): $normalized")
        }
        nesting++
        try {
            return if (fixed) runFixed(source, normalized) else runner.run(source, normalized)
        } catch (e: McvmCommandException) {
            throw e
        } catch (e: McvmRuntimeException) {
            throw e
        } catch (e: Exception) {
            throw McvmCommandException.lightweight("command failed: ${e.message ?: e.javaClass.name}: $normalized", e)
        } finally {
            nesting--
        }
    }

    /**
     * 固定の文字列のコマンドを実行する（vm-command-parse-cache 要件 2.2, 2.3）。既定では [runner] の `run` を呼ぶ。
     *
     * `internal` なので、モジュールの外の利用者のサブクラスからは見えず、上書きもできない。
     * 利用者の実行契約は常に `run` で呼ばれる（2.3）。[MinecraftCommandExecutor] だけが上書きし、
     * 保持した解析結果で実行する。
     *
     * @param source 一番上の文脈。
     * @param command 正規化済み（先頭の `/` を除去済み）のコマンド文字列。
     * @return コマンドの実行結果。
     */
    internal open fun runFixed(source: S, command: String): Int = runner.run(source, command)
}
