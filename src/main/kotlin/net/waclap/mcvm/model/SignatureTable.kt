// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * VM ごとのメソッドシグネチャ intern 表（要件 1.11, 13.4, 15.7）。
 *
 * 同じ正規化文字列のシグネチャは同一オブジェクトとして 1 個だけ登録し、比較を同一性で行えるようにする（要件 1.11）。
 * 登録・組み立て時にのみ呼ばれ、実行時の命令経路では呼ばれない（要件 14.2）。
 */
internal class SignatureTable {
    private val byText = HashMap<String, MethodSignature>()

    /**
     * クラス初期化子用の予約シグネチャ（要件 15.7）。
     *
     * 表の作成時に通し番号 0 で生成する。正規化文字列 `<clinit>` は `(` を欠くため文法に合わず、
     * 文字列による検索の対象にもしないため、どのシグネチャ文字列からも指定できない。
     */
    val classInitializer: MethodSignature =
        MethodSignature(0, CLASS_INITIALIZER_TEXT, emptyList(), emptyList(), CLASS_INITIALIZER_TEXT, isClassInitializer = true)

    /** 予約シグネチャを含む登録済みの個数（作成直後は 1）。 */
    val size: Int get() = byText.size + 1

    /**
     * [text] のシグネチャを返す。未登録なら解析して次の通し番号で登録する（要件 1.11）。
     *
     * 解析に失敗したときは表を変えずに定義エラーを通知する（要件 13.4）。
     *
     * @throws McvmDefinitionException [text] がメソッドシグネチャの文法に合わないとき（[DefinitionError.INVALID_SIGNATURE]）。
     */
    fun intern(text: String): MethodSignature =
        byText[text] ?: SignatureParser.parseMethod(text, size).also { byText[text] = it }

    private companion object {
        const val CLASS_INITIALIZER_TEXT = "<clinit>"
    }
}
