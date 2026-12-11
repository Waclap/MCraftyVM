// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.McvmObject

/**
 * クラスのインスタンス。Object 型アンカー [McvmObject] の唯一の具象（要件 4.1, 4.7）。
 *
 * 生成は [McvmClass.newInstance] だけが行う。フィールドは継承分を含むフィールド総数
 * （[McvmClass.instanceFieldSize]）ぶんの番号を持ち、親クラスのフィールドが小さい番号を占める（要件 4.2）。
 * 読み書きは [McvmObject] への拡張（`McvmObjectExtensions.kt`）から行う。
 *
 * @property mcvmClass 実行時クラス。
 */
class McvmInstance internal constructor(val mcvmClass: McvmClass) : McvmObject() {
    /** フィールドの Long セル。Int と Long を置く。初期値 0（要件 4.4）。 */
    internal val fieldLongs: LongArray = newLongCells(mcvmClass.instanceFieldSize)

    /** フィールドの参照セル。参照型 6 種を置く。初期値 null（要件 4.4）。 */
    internal val fieldRefs: Array<Any?> = newRefCells(mcvmClass.instanceFieldSize)
}
