// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.McvmObjectArray
import net.waclap.mcvm.memory.StringArray

/*
 * フィールドとクラスメンバーに共通する型別スロットの読み書き（要件 4.3–4.6, 5.2, 5.4, 5.5, 14.1）。
 *
 * 1 つの番号は Long セル（LongArray の要素）と参照セル（Array<Any?> の要素）を 1 つずつ持つ。
 * Int は Long セルの下位 32 ビットに置き、参照型 6 種は参照セルに置く。プリミティブと参照のセルは独立している。
 * どの操作も番号の検査を最初に行い、範囲外なら何も変更せずに異常を通知する（要件 13.4）。
 * 参照の読み出しは実行時の型を検査し、null はどの参照型でも null として返す。
 * 正常な経路ではオブジェクトを確保しない（ボクシングを含む。要件 14.1）。
 */

/**
 * スロットの用途と、その用途で通知する異常の種類の組。
 *
 * @property indexOutOfRange 番号が範囲外のときの異常。
 * @property typeMismatch 参照型の読み出しで型が合わないときの異常。
 */
internal enum class SlotKind(val indexOutOfRange: ModelFault, val typeMismatch: ModelFault) {
    /** クラスメンバー（要件 5.4, 5.5）。 */
    MEMBER(ModelFault.MEMBER_INDEX_OUT_OF_RANGE, ModelFault.MEMBER_TYPE_MISMATCH),

    /** オブジェクトのフィールド（要件 4.5, 4.6）。 */
    FIELD(ModelFault.FIELD_INDEX_OUT_OF_RANGE, ModelFault.FIELD_TYPE_MISMATCH),
}

/** 要素数 0 のときに共有する Long セル（確保を避ける）。 */
private val EMPTY_LONG_CELLS = LongArray(0)

/** 要素数 0 のときに共有する参照セル（確保を避ける）。 */
private val EMPTY_REF_CELLS = arrayOfNulls<Any?>(0)

/** [size] 個の Long セル（初期値 0）を作る。0 個なら共有の空配列を返す（要件 4.4, 5.1）。 */
internal fun newLongCells(size: Int): LongArray = if (size == 0) EMPTY_LONG_CELLS else LongArray(size)

/** [size] 個の参照セル（初期値 null）を作る。0 個なら共有の空配列を返す（要件 4.4, 5.1）。 */
internal fun newRefCells(size: Int): Array<Any?> = if (size == 0) EMPTY_REF_CELLS else arrayOfNulls(size)

/** [index] がセルの範囲外なら [kind] の範囲外の異常を通知する。 */
private fun checkIndex(size: Int, index: Int, kind: SlotKind, owner: McvmClass) {
    if (index !in 0 until size) throw McvmModelException(kind.indexOutOfRange, owner, null, index)
}

/** [kind] の型不一致の異常を作る。 */
private fun mismatch(index: Int, kind: SlotKind, owner: McvmClass): McvmModelException =
    McvmModelException(kind.typeMismatch, owner, null, index)

/** Long セルの下位 32 ビットを Int として読む。 */
internal fun LongArray.readInt(index: Int, kind: SlotKind, owner: McvmClass): Int {
    checkIndex(size, index, kind, owner)
    return this[index].toInt()
}

/** Long セルを読む。 */
internal fun LongArray.readLong(index: Int, kind: SlotKind, owner: McvmClass): Long {
    checkIndex(size, index, kind, owner)
    return this[index]
}

/** Int を Long セルに書く。範囲外なら何も変更しない。 */
internal fun LongArray.writeInt(index: Int, value: Int, kind: SlotKind, owner: McvmClass) {
    checkIndex(size, index, kind, owner)
    this[index] = value.toLong()
}

/** Long を Long セルに書く。範囲外なら何も変更しない。 */
internal fun LongArray.writeLong(index: Int, value: Long, kind: SlotKind, owner: McvmClass) {
    checkIndex(size, index, kind, owner)
    this[index] = value
}

/** 参照セルに参照型の値（null を含む）を書く。範囲外なら何も変更しない。 */
internal fun Array<Any?>.writeRef(index: Int, value: Any?, kind: SlotKind, owner: McvmClass) {
    checkIndex(size, index, kind, owner)
    this[index] = value
}

/** 参照セルを String として読む。 */
internal fun Array<Any?>.readString(index: Int, kind: SlotKind, owner: McvmClass): String? {
    checkIndex(size, index, kind, owner)
    return when (val value = this[index]) {
        null -> null
        is String -> value
        else -> throw mismatch(index, kind, owner)
    }
}

/** 参照セルを Object として読む。 */
internal fun Array<Any?>.readObject(index: Int, kind: SlotKind, owner: McvmClass): McvmObject? {
    checkIndex(size, index, kind, owner)
    return when (val value = this[index]) {
        null -> null
        is McvmObject -> value
        else -> throw mismatch(index, kind, owner)
    }
}

/** 参照セルを IntArray として読む。 */
internal fun Array<Any?>.readIntArray(index: Int, kind: SlotKind, owner: McvmClass): IntArray? {
    checkIndex(size, index, kind, owner)
    return when (val value = this[index]) {
        null -> null
        is IntArray -> value
        else -> throw mismatch(index, kind, owner)
    }
}

/** 参照セルを LongArray として読む。 */
internal fun Array<Any?>.readLongArray(index: Int, kind: SlotKind, owner: McvmClass): LongArray? {
    checkIndex(size, index, kind, owner)
    return when (val value = this[index]) {
        null -> null
        is LongArray -> value
        else -> throw mismatch(index, kind, owner)
    }
}

/** 参照セルを StringArray として読む。要素型が String の配列だけを受け付け、ObjectArray とは区別する。 */
internal fun Array<Any?>.readStringArray(index: Int, kind: SlotKind, owner: McvmClass): StringArray? {
    checkIndex(size, index, kind, owner)
    val value = this[index] ?: return null
    if (value is Array<*> && value.isArrayOf<String>()) {
        @Suppress("UNCHECKED_CAST")
        return value as StringArray
    }
    throw mismatch(index, kind, owner)
}

/** 参照セルを ObjectArray として読む。要素型が McvmObject の配列だけを受け付け、StringArray とは区別する。 */
internal fun Array<Any?>.readObjectArray(index: Int, kind: SlotKind, owner: McvmClass): McvmObjectArray? {
    checkIndex(size, index, kind, owner)
    val value = this[index] ?: return null
    if (value is Array<*> && value.isArrayOf<McvmObject>()) {
        @Suppress("UNCHECKED_CAST")
        return value as McvmObjectArray
    }
    throw mismatch(index, kind, owner)
}
