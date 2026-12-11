// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

/**
 * [FixedCommandCache] に差し込む、解析・権限レベルの取得・使用可否の判定・コマンドツリーの取得（要件 7.3）。
 *
 * Minecraft の実装と、テスト用の偽物を差し替えられるようにするための契約。
 *
 * @param S 文脈の型。
 * @param L 権限レベルの型。
 * @param C 解析結果の型。
 */
internal interface FixedCommandParsing<S : Any, L : Any, C : Any> {
    /**
     * [source] の文脈のコマンドツリーを返す。同一性（`===`）で置き換えを検出する（要件 5.1）。
     *
     * @param source 現在の文脈。
     * @return コマンドツリー。
     */
    fun treeOf(source: S): Any

    /**
     * 再利用に使う権限レベルを返す。
     *
     * @param source 現在の文脈。
     * @return 権限レベル。段階的な権限レベルで表されなければ null。
     */
    fun levelOf(source: S): L?

    /**
     * 実行者に依存しないコンパイル用の文脈で解析する（要件 3.5）。
     *
     * @param tree [treeOf] が返したコマンドツリー。
     * @param level 解析に使う権限レベル。
     * @param command 解析するコマンド文字列。
     * @return 解析結果。解析できなければ null。
     */
    fun parseForCache(tree: Any, level: L, command: String): C?

    /**
     * [parsed] がたどる各段階が [source] で使用を許されているかを判定する（要件 3.3）。
     *
     * @param parsed 保持している解析結果。
     * @param source 現在の文脈。
     * @return すべての段階が許可されていれば true。
     */
    fun isUsableBy(parsed: C, source: S): Boolean

    /**
     * 現状と同じ通常の解析を行う。
     *
     * @param source 現在の文脈。
     * @param command 解析するコマンド文字列。
     * @return 解析結果。
     * @throws net.waclap.mcvm.interpreter.McvmCommandException 解析に失敗したとき。
     */
    fun parse(source: S, command: String): C
}

/**
 * 保持のキー。同じコマンド文字列でも、権限レベルが違えば別の項目になる（要件 3.1）。
 *
 * @property command コマンド文字列。
 * @property level 権限レベル。
 */
internal data class FixedCommandKey<L : Any>(val command: String, val level: L)

/** 保持する値。解析結果か「キャッシュ不可」のどちらか（要件 3.5, 4.1）。 */
private sealed interface FixedCommandEntry<out C : Any> {
    /** コンパイル用の文脈で解析できた結果。 */
    class Parsed<C : Any>(val value: C) : FixedCommandEntry<C>

    /** コンパイル用の文脈で解析できなかったことの記録。以後は通常の解析だけを行う。 */
    data object Uncacheable : FixedCommandEntry<Nothing>
}

/**
 * 固定コマンドの解析結果を権限レベルごとに保持し、再利用するかどうかを決める
 * （要件 1.1, 3.1, 3.3, 3.5, 4.1, 4.3, 5.1, 5.4–5.6, 6.2, 7.3）。
 *
 * Minecraft に依存しない。サーバースレッドだけから使う前提で、同期化しない。
 * 件数は [capacity] 以下に保ち、超えるときは最も長く使われていない項目から破棄する。
 * 通常の解析の失敗は保持しない。
 *
 * @param S 文脈の型。
 * @param L 権限レベルの型。
 * @param C 解析結果の型。
 * @param parsing 差し込む解析などの処理。
 * @property capacity 保持する項目の上限（1 以上。既定 4,096）。
 */
internal class FixedCommandCache<S : Any, L : Any, C : Any>(
    private val parsing: FixedCommandParsing<S, L, C>,
    val capacity: Int = DEFAULT_CAPACITY,
) {
    init {
        require(capacity >= 1) { "capacity must be at least 1: $capacity" }
    }

    private val entries =
        object : LinkedHashMap<FixedCommandKey<L>, FixedCommandEntry<C>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<FixedCommandKey<L>, FixedCommandEntry<C>>): Boolean =
                size > capacity
        }

    /** 前回の解決に使ったコマンドツリー。置き換えの検出に使う。 */
    private var tree: Any? = null

    /** 保持している項目の数（テスト用）。 */
    val size: Int
        get() = entries.size

    /**
     * 実行に使う解析結果を返す。
     *
     * - 権限レベルが無ければ、保持を読み書きせずに通常の解析の結果を返す（要件 6.2）。
     * - コマンドツリーが前回と異なれば、全件を破棄してから進む（要件 5.1）。
     * - 保持が無ければコンパイル用の文脈で解析し、失敗（null・例外）なら「キャッシュ不可」を記録する（要件 3.5）。
     * - 「キャッシュ不可」なら通常の解析の結果を返す（要件 4.1, 4.3, 6.2）。
     * - 解析結果は、現在の文脈で使用を許されていれば返す。不許可・例外なら通常の解析の結果を返し、保持は変えない（要件 1.1, 3.3）。
     *
     * @param source 現在の文脈。
     * @param command コマンド文字列。
     * @return 実行に使う解析結果。
     * @throws net.waclap.mcvm.interpreter.McvmCommandException 通常の解析に失敗したとき（そのまま伝える）。
     */
    fun resolve(source: S, command: String): C {
        val level = parsing.levelOf(source) ?: return parsing.parse(source, command)
        val currentTree = parsing.treeOf(source)
        if (currentTree !== tree) {
            entries.clear()
            tree = currentTree
        }
        val key = FixedCommandKey(command, level)
        val entry = entries[key] ?: compile(currentTree, key).also { entries[key] = it }
        val cached = (entry as? FixedCommandEntry.Parsed<C>)?.value
        return if (cached != null && cached isUsableBy source) cached else parsing.parse(source, command)
    }

    /** 保持しているすべての項目を破棄する（要件 5.6）。 */
    fun clear() {
        entries.clear()
        tree = null
    }

    /** コンパイル用の文脈で解析し、保持する値にする。失敗は「キャッシュ不可」にする（要件 3.5）。 */
    private fun compile(tree: Any, key: FixedCommandKey<L>): FixedCommandEntry<C> {
        val parsed = try {
            parsing.parseForCache(tree, key.level, key.command)
        } catch (_: RuntimeException) {
            null
        }
        return parsed?.let { FixedCommandEntry.Parsed(it) } ?: FixedCommandEntry.Uncacheable
    }

    /** 使用可否の判定。判定の例外は不許可として扱う（要件 3.3）。 */
    private infix fun C.isUsableBy(source: S): Boolean =
        try {
            parsing.isUsableBy(this, source)
        } catch (_: RuntimeException) {
            false
        }

    companion object {
        /** 保持する項目の上限の既定値。 */
        const val DEFAULT_CAPACITY: Int = 4096
    }
}
