// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

/**
 * 文脈スタックの反復要素が持つ、展開した文脈の一覧と次の位置（vm-source-instructions 要件 3.1, 3.6, 3.7）。
 *
 * 一覧は作成時に写し取るので、渡した一覧が後で変わっても反復は変わらない（3.7）。Minecraft に依存しない。
 *
 * @param S 文脈の型。
 * @param sources 展開した文脈の一覧（反復する順）。空でもよい。
 */
internal class SourceIteration<S : Any>(sources: List<S>) {
    private val sources: List<S> = sources.toList()

    /** 次に返す文脈の位置。 */
    private var position = 0

    /**
     * 次の文脈を返し、位置を 1 つ進める。新しいオブジェクトは確保しない（要件 3.10）。
     *
     * @return 次の文脈。無ければ null（位置は変わらない）。
     */
    fun next(): S? = if (position < sources.size) sources[position++] else null
}
