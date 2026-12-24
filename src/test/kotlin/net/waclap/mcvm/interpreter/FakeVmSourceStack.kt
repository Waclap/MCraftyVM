// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

/**
 * 文字列を source とする、テスト用の [VmSourceStack]。
 *
 * [expansions] に登録した修飾文字列だけを展開できる。展開の失敗は [expandFailure] で起こす。
 * 反復ではない要素（`pushSource` に相当）は [push] で積む。契約の規則は本物と同じに守る。
 */
internal class FakeVmSourceStack : VmSourceStack {
    /** 修飾文字列ごとの展開の結果。登録の無い修飾文字列の展開は [McvmCommandException] になる。 */
    val expansions = HashMap<String, List<String>>()

    /** null でなければ、[expand] は何も積まずにこれを投げる。例外の変換のテストのため、種類は限定しない。 */
    var expandFailure: Throwable? = null

    /** 呼び出しを [calls] に記録するなら true。false の間の [advance] は確保しない。 */
    var recording: Boolean = true

    /** 状態を変える操作の呼び出し（呼ばれた順。例: `expand(as @a, fixed=true)`・`advance`・`rewind(1)`）。 */
    val calls = ArrayList<String>()

    /** 各要素の現在の source。[iterations] と長さが常に等しい。 */
    private val sources = ArrayList<String>()

    /** 各要素の反復。[push] で積んだ要素は null。 */
    private val iterations = ArrayList<Iteration?>()

    /** 展開した一覧と、次に使う位置。 */
    private class Iteration(val expanded: List<String>) {
        var position = 0
    }

    /** 一番上の要素の現在の source。積まれていなければ null。 */
    val currentSource: String? get() = if (sources.isEmpty()) null else sources[sources.size - 1]

    override val depth: Int get() = sources.size

    /** 反復ではない要素を積む。 */
    fun push(source: String) {
        sources.add(source)
        iterations.add(null)
    }

    override fun expand(modifiers: String, fixed: Boolean) {
        record { "expand($modifiers, fixed=$fixed)" }
        val source = currentSource ?: throw McvmCommandException("no command source: $modifiers")
        expandFailure?.let { throw it }
        val expanded = expansions[modifiers] ?: throw McvmCommandException("unknown modifiers: $modifiers")
        // 最初の advance までは、展開の起点の source を現在の source とする
        sources.add(source)
        iterations.add(Iteration(expanded.toList()))
    }

    override fun hasIterationAbove(base: Int): Boolean = depth > base && topIteration() != null

    override fun advance(): Boolean {
        record { "advance" }
        val iteration = checkNotNull(topIteration()) { "advance called without a source iteration" }
        if (iteration.position == iteration.expanded.size) {
            removeAt(sources.size - 1)
            return false
        }
        sources[sources.size - 1] = iteration.expanded[iteration.position++]
        return true
    }

    override fun popIteration() {
        record { "popIteration" }
        checkNotNull(topIteration()) { "popIteration called without a source iteration" }
        removeAt(sources.size - 1)
    }

    override fun rewind(depth: Int) {
        record { "rewind($depth)" }
        while (sources.size > depth) removeAt(sources.size - 1)
    }

    override fun dropIterations(base: Int) {
        record { "dropIterations($base)" }
        for (index in sources.size - 1 downTo base) {
            if (iterations[index] != null) removeAt(index)
        }
    }

    private fun topIteration(): Iteration? = if (iterations.isEmpty()) null else iterations[iterations.size - 1]

    private fun removeAt(index: Int) {
        sources.removeAt(index)
        iterations.removeAt(index)
    }

    /** 記録が有効なときだけ [call] を組み立てて記録する。 */
    private inline fun record(call: () -> String) {
        if (recording) calls += call()
    }
}
