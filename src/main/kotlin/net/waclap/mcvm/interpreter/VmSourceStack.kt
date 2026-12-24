// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

/**
 * VM の命令と例外処理から source スタックを操作する内部の契約（要件 6.7, 6.8）。
 *
 * [Mcvm.sourceStack] の型。[Mcvm.installCommandExecutor] でだけ設定され、公開の [Mcvm.commandExecutor] を
 * 設定し直すと null に戻る。利用者独自の実行器では null のままで、展開には対応しない。
 * Minecraft の型を含まない。
 *
 * [advance] と [popIteration] は、[hasIterationAbove] が true のときだけ呼ぶこと。
 * [expand] 以外の操作は、新しいオブジェクトを確保しないこと。
 */
internal interface VmSourceStack {
    /** 積まれている要素の数（反復要素も 1 つと数える）。 */
    val depth: Int

    /**
     * 修飾を現在の source から展開して、反復要素を積む。失敗したら何も積まない。
     *
     * @param modifiers `execute` に続けて書く修飾の文字列。
     * @param fixed バイトコードに固定の文字列として書かれた修飾なら true。
     * @throws McvmCommandException 展開に失敗したとき。
     */
    fun expand(modifiers: String, fixed: Boolean)

    /** 一番上が [base] より上の反復要素なら true。 */
    fun hasIterationAbove(base: Int): Boolean

    /** 次の source へ切り替えて true を返す。無ければ反復要素を取り除いて false を返す。 */
    fun advance(): Boolean

    /** 一番上の反復要素を、残りの source の有無によらず取り除く。 */
    fun popIteration()

    /** 深さが [depth] より深ければ、積んだ方法によらずそこまで取り除く。浅ければ何もしない。 */
    fun rewind(depth: Int)

    /** [base] より上の反復要素だけを取り除く。反復ではない要素は残す。 */
    fun dropIterations(base: Int)
}
