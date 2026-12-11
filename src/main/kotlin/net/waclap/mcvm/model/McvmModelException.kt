// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * 実行時の操作で起きる異常を種類と関係する値つきで通知する例外（要件 13.1, 13.3）。
 *
 * 捕捉コストを抑えるためスタックトレースを生成しない。組み込み例外への変換は行わず、vm-interpreter に委ねる（要件 13.5）。
 *
 * @property fault 異常の種類。
 * @property mcvmClass 対象クラス（オブジェクトの実行時クラス・探索開始クラスなど）。該当なしは null。
 * @property signature 関係するメソッドシグネチャ（[ModelFault.METHOD_NOT_FOUND] のとき）。該当なしは null。
 * @property index フィールド番号・メンバー番号（該当なしは -1）。
 * @property target キャスト先のクラス（[ModelFault.CLASS_CAST] のとき）。該当なしは null。
 */
class McvmModelException(
    val fault: ModelFault,
    val mcvmClass: McvmClass?,
    val signature: MethodSignature?,
    val index: Int,
    val target: McvmClass? = null,
) : RuntimeException(describe(fault, mcvmClass, signature, index, target), null, false, false) {
    private companion object {
        fun describe(
            fault: ModelFault,
            mcvmClass: McvmClass?,
            signature: MethodSignature?,
            index: Int,
            target: McvmClass?,
        ): String =
            "$fault (class=${mcvmClass?.name ?: "none"}, signature=${signature ?: "none"}, " +
                "index=$index, target=${target?.name ?: "none"})"
    }
}
