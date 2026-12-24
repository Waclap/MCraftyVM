// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import net.waclap.mcvm.interpreter.CommandFailureKind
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
 * VM の命令 `src_with` / `src_withd` は、[push] の要素のほかに、展開した文脈を順にたどる反復要素を積む。
 * 反復要素も [size] では 1 つと数え、一番上にある間は、その現在の文脈が [peek] と [execute] で使われる
 * （vm-source-instructions 要件 6.2, 6.3）。[pop] では取り除けない（同 6.4）。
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

    /** 各要素の現在の文脈。 */
    private val sources = ArrayDeque<S>()

    /** 各要素の反復。[push] で積んだ要素は null。[sources] と長さが常に等しい。 */
    private val iterations = ArrayDeque<SourceIteration<S>?>()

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
        pushElement(source, null)
    }

    /**
     * 一番上の文脈を取り除いて返す（要件 1.2）。
     *
     * @return 取り除いた文脈。
     * @throws IllegalStateException 文脈が 1 つも積まれていないとき（要件 1.5）、または一番上が反復要素のとき
     *   （vm-source-instructions 要件 6.4）。状態は変わらない。
     */
    fun pop(): S {
        val source = peek() ?: throw IllegalStateException("popSource called without a matching pushSource")
        check(iterations.last() == null) { "popSource called on a source iteration (use src_pop)" }
        removeTop()
        return source
    }

    /**
     * 一番上の文脈を返す（要件 1.3, 1.4）。
     *
     * @return 一番上の文脈。積まれていなければ null。
     */
    fun peek(): S? = sources.lastOrNull()

    /**
     * [source] を積んで [block] を実行し、例外で終わっても必ず取り除く（要件 1.6）。
     *
     * [block] が反復要素を残したときは、それも取り除き、呼び出し前の文脈に戻す（vm-source-instructions 要件 6.5）。
     *
     * @param source 処理の間だけ積む文脈。
     * @param block 実行する処理。
     * @return [block] の結果。
     */
    inline fun <R> withSource(source: S, block: () -> R): R {
        val base = size
        push(source)
        try {
            return block()
        } finally {
            popAbove(base)
        }
    }

    /** [withSource] の後始末。[base] より上に残った反復要素を取り除いてから、一番上の文脈を [pop] で取り除く。 */
    @PublishedApi
    internal fun popAbove(base: Int) {
        dropIterations(base)
        pop()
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
     * 送出する [McvmCommandException] には、内部の区別（[McvmCommandException.kind]）を付ける。
     * 文脈が無い・入れ子の超過は [CommandFailureKind.REJECTED]、処理から出た例外を包んだものは
     * [CommandFailureKind.WRAPPED] にする。[execute] から出るときは [CommandFailureKind.FAILED] に戻る。
     *
     * @param command 実行するコマンド文字列。
     * @param fixed 命令に埋め込まれた固定の文字列かどうか。
     * @return コマンドの実行結果。
     */
    internal fun executeFromVm(command: String, fixed: Boolean): Int {
        val source = peek() ?: throw rejected("no command source: $command")
        val normalized = command.removePrefix("/")
        if (nesting >= maxNesting) {
            throw rejected("command nesting too deep ($maxNesting): $normalized")
        }
        nesting++
        try {
            return if (fixed) runFixed(source, normalized) else runner.run(source, normalized)
        } catch (e: Exception) {
            throw commandFailure(e, normalized, CommandFailureKind.WRAPPED)
        } finally {
            nesting--
        }
    }

    /** コマンドを実行する前に拒否したことを示すコマンド失敗を作る。 */
    private fun rejected(message: String): McvmCommandException =
        McvmCommandException.lightweight(message, kind = CommandFailureKind.REJECTED)

    /**
     * コマンドの実行または展開で起きた [e] を、代わりに投げる例外にする（要件 3.4, 3.5）。
     *
     * [McvmCommandException] と [McvmRuntimeException] はそのまま返し（内部の区別も変えない）、
     * その他は原因を保持したコマンド失敗に包む。
     *
     * @param text 失敗したコマンド、または修飾文字列。
     * @param wrappedKind 包んだコマンド失敗に付ける内部の区別。
     */
    private fun commandFailure(e: Exception, text: String, wrappedKind: CommandFailureKind): Exception = when (e) {
        is McvmCommandException, is McvmRuntimeException -> e
        else -> McvmCommandException.lightweight("command failed: ${e.message ?: e.javaClass.name}: $text", e, wrappedKind)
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

    // --- 反復要素（vm-source-instructions）。VM の内部の契約 VmSourceStack の各操作の実体 ---

    /**
     * [modifiers] を一番上の文脈から展開し、反復要素を積む（vm-source-instructions 要件 1.4, 1.5, 2.6, 2.9）。
     *
     * 最初の [advance] までは、展開の起点にした文脈を現在の文脈とする。一覧ができてから積むため、
     * 失敗したときは何も積まない。展開の途中で積まれたまま残った要素も取り除く。
     * 例外の分類は [executeFromVm] と同じ。
     *
     * @param modifiers `execute` に続けて書く修飾の文字列。
     * @param fixed 命令に埋め込まれた固定の文字列かどうか。
     * @throws McvmCommandException 文脈が無いとき、展開に失敗したとき。
     */
    internal fun expandFromVm(modifiers: String, fixed: Boolean) {
        val origin = peek() ?: throw McvmCommandException.lightweight("no command source: $modifiers")
        val base = size
        val iteration = try {
            SourceIteration(expandSource(origin, modifiers, fixed))
        } catch (e: Throwable) {
            rewind(base)
            throw if (e is Exception) commandFailure(e, modifiers, CommandFailureKind.FAILED) else e
        }
        pushElement(origin, iteration)
    }

    /**
     * [source] に [modifiers] を適用した文脈の一覧を返す（vm-source-instructions 要件 6.8）。
     * 既定では、対応していないことを示すコマンド失敗にする。
     *
     * [runFixed] と同じく `internal` なので、モジュールの外の利用者のサブクラスからは上書きできない。
     * Minecraft の実行器だけが上書きする。
     *
     * @param source 展開の起点の文脈。
     * @param modifiers `execute` に続けて書く修飾の文字列。
     * @param fixed 命令に埋め込まれた固定の文字列かどうか。
     * @return 展開した文脈の一覧（反復する順）。0 件でもよい。
     * @throws McvmCommandException 展開に失敗したとき。
     */
    internal open fun expandSource(source: S, modifiers: String, fixed: Boolean): List<S> =
        throw McvmCommandException.lightweight("command executor does not support source modifiers: $modifiers")

    /** 一番上が、深さ [base] より上の反復要素なら true。 */
    internal fun hasIterationAbove(base: Int): Boolean = size > base && iterations.lastOrNull() != null

    /**
     * 一番上の反復要素を次の文脈へ切り替える（vm-source-instructions 要件 3.3, 3.5, 3.10）。
     * 新しいオブジェクトは確保しない。
     *
     * @return 切り替えたら true。次の文脈が無く、反復要素を取り除いたら false。
     * @throws IllegalStateException 一番上が反復要素でないとき。状態は変わらない。
     */
    internal fun advance(): Boolean {
        val next = topIteration().next()
        if (next == null) {
            removeTop()
            return false
        }
        sources[sources.lastIndex] = next
        return true
    }

    /**
     * 一番上の反復要素を、残りの文脈の有無によらず取り除く。
     *
     * @throws IllegalStateException 一番上が反復要素でないとき。状態は変わらない。
     */
    internal fun popIteration() {
        topIteration()
        removeTop()
    }

    /** 深さが [depth] より深ければ、積んだ方法によらずそこまで取り除く。浅ければ何もしない。例外を投げない。 */
    internal fun rewind(depth: Int) {
        while (size > depth) removeTop()
    }

    /** 深さ [base] より上の反復要素だけを取り除き、[push] で積んだ要素は残す。例外を投げない。 */
    internal fun dropIterations(base: Int) {
        for (index in sources.lastIndex downTo base) {
            if (iterations[index] != null) {
                sources.removeAt(index)
                iterations.removeAt(index)
            }
        }
    }

    private fun topIteration(): SourceIteration<S> =
        checkNotNull(iterations.lastOrNull()) { "no source iteration on top of the source stack" }

    private fun pushElement(source: S, iteration: SourceIteration<S>?) {
        sources.addLast(source)
        iterations.addLast(iteration)
    }

    private fun removeTop() {
        sources.removeLast()
        iterations.removeLast()
    }
}
