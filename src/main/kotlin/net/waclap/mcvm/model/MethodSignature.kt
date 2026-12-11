// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.StackType

/**
 * 解析済みのメソッドシグネチャ（要件 1.5, 1.6, 1.8, 1.10, 1.11, 15.7）。
 *
 * 同一 VM 内では同じ正規化文字列のものは 1 個だけ存在するため、等価性は同一性のまま、ハッシュ値は通し番号とする。
 * 型別の引数・戻り値の個数は生成時に前計算し、問い合わせは配列の番号アクセスだけで行う（要件 14.1）。
 *
 * @property id VM 内の通し番号（intern 順）。
 * @property name 関数名。コンストラクターは空文字列。
 * @property params 引数の型。
 * @property returns 戻り値の型。コンストラクターは空。
 * @property text 正規化文字列（解析した入力と同一。要件 1.8）。
 * @property isClassInitializer VM の初期化子用の予約シグネチャのときのみ true（要件 15.7）。
 */
class MethodSignature internal constructor(
    val id: Int,
    val name: String,
    val params: List<TypeSignature>,
    val returns: List<TypeSignature>,
    val text: String,
    val isClassInitializer: Boolean = false,
) {
    private val argCounts: IntArray = countByStackType(params)
    private val returnCounts: IntArray = countByStackType(returns)

    /** コンストラクター形式（関数名が空）なら true。 */
    val isConstructor: Boolean get() = name.isEmpty()

    /** 引数のうち [type] で受け渡すものの個数（要件 1.10）。 */
    fun argCount(type: StackType): Int = argCounts[type.ordinal]

    /** 戻り値のうち [type] で受け渡すものの個数（要件 1.10）。 */
    fun returnCount(type: StackType): Int = returnCounts[type.ordinal]

    /** Object で受け渡す引数の個数。method のレシーバー位置の計算に使う。 */
    val objectArgCount: Int = argCounts[StackType.OBJECT.ordinal]

    override fun hashCode(): Int = id

    override fun toString(): String = text

    private companion object {
        fun countByStackType(types: List<TypeSignature>): IntArray {
            val counts = IntArray(StackType.entries.size)
            for (type in types) counts[type.stackType.ordinal]++
            return counts
        }
    }
}
