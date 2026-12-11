// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import net.waclap.mcvm.model.NativeProcess

/**
 * 読み込むネイティブ関数・ネイティブの初期化子に結び付ける処理の対応付け（要件 5.1, 5.2, 9.6）。
 *
 * バイト列はネイティブ関数の処理を持たないため、読み込み時にクラス名とシグネチャから処理を問い合わせる。
 */
fun interface NativeBinder {
    /**
     * [className] のクラスの [signature] に結び付ける処理を返す。無ければ null。
     *
     * @param signature メソッドシグネチャの正規化文字列（例: `max(I;I)I`）。ネイティブの初期化子では [CLASS_INITIALIZER]。
     */
    fun bind(className: String, signature: String): NativeProcess?

    companion object {
        /**
         * ネイティブのクラス初期化子を表す予約名。クラスモデルの予約シグネチャの正規化文字列と同じ。
         *
         * `(` を欠くため、利用者定義のシグネチャの正規化文字列とは衝突しない。
         */
        const val CLASS_INITIALIZER: String = "<clinit>"

        /** 常に処理を返さない対応付け。 */
        val NONE: NativeBinder = NativeBinder { _, _ -> null }

        /**
         * 「クラス名 to シグネチャ」の組から処理への対応表で対応付けを作る。
         *
         * 対応表は作成時に複製するため、その後の変更は反映されない。
         * 例: `fromMap(mapOf(("Cls" to NativeBinder.CLASS_INITIALIZER) to process))`
         */
        fun fromMap(processes: Map<Pair<String, String>, NativeProcess>): NativeBinder {
            val table = processes.toMap()
            return NativeBinder { className, signature -> table[className to signature] }
        }
    }
}
