// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

// 変数リストとホルダー 7 種の operator get/set アクセサ（要件 5.2–5.5, 7.3）。
// 8 個とも同形の小さな value class なので 1 ファイルにまとめる（design.md の File Structure に記録済みの例外）。
//
// どのアクセサも次の規則に従い、検査を通ってから読み書きする（異常時は領域の内容を変えない）:
// - 現在フレームが無い → [MemoryFault.NO_FRAME]（type = null、index = -1、limit = -1。要件 5.4）
// - index が `0 until 現在フレームの該当サイズ` の外 → [MemoryFault.LOCAL_INDEX_OUT_OF_RANGE]
//   （type = 該当種別、index = 指定番号、limit = サイズ。要件 5.3）
// - 実際の位置は「現在フレームのその領域のベース + index」（要件 5.2）
// value class は実行時に [McvmMemory] そのものとして扱われるため、アクセスごとの確保は発生しない（要件 7.3）。

/** 変数リスト（Int）。`vm.vars[n]` で現在フレームの n 番目を読み書きする。 */
@JvmInline
value class VarList internal constructor(private val memory: McvmMemory) {
    operator fun get(index: Int): Int = memory.varList[slot(index)]

    operator fun set(index: Int, value: Int) {
        memory.varList[slot(index)] = value
    }

    private fun slot(index: Int): Int =
        localSlot(StackType.INT, index, memory.varListBase, memory.frameOrFault().varListSize)
}

/** Long ホルダー。`vm.longHolder[n]` で現在フレームの n 番目を読み書きする。 */
@JvmInline
value class LongHolder internal constructor(private val memory: McvmMemory) {
    operator fun get(index: Int): Long = memory.longHolders[slot(index)]

    operator fun set(index: Int, value: Long) {
        memory.longHolders[slot(index)] = value
    }

    private fun slot(index: Int): Int =
        localSlot(StackType.LONG, index, memory.longHolderBase, memory.frameOrFault().longHolderSize)
}

/** String ホルダー。null も格納できる（要件 5.5）。 */
@JvmInline
value class StringHolder internal constructor(private val memory: McvmMemory) {
    operator fun get(index: Int): String? = memory.stringHolders[slot(index)]

    operator fun set(index: Int, value: String?) {
        memory.stringHolders[slot(index)] = value
    }

    private fun slot(index: Int): Int =
        localSlot(StackType.STRING, index, memory.stringHolderBase, memory.frameOrFault().stringHolderSize)
}

/** Object ホルダー。null も格納できる（要件 5.5）。 */
@JvmInline
value class ObjectHolder internal constructor(private val memory: McvmMemory) {
    operator fun get(index: Int): McvmObject? = memory.objectHolders[slot(index)]

    operator fun set(index: Int, value: McvmObject?) {
        memory.objectHolders[slot(index)] = value
    }

    private fun slot(index: Int): Int =
        localSlot(StackType.OBJECT, index, memory.objectHolderBase, memory.frameOrFault().objectHolderSize)
}

/** IntArray ホルダー。null も格納できる（要件 5.5）。 */
@JvmInline
value class IntArrayHolder internal constructor(private val memory: McvmMemory) {
    operator fun get(index: Int): IntArray? = memory.intArrayHolders[slot(index)]

    operator fun set(index: Int, value: IntArray?) {
        memory.intArrayHolders[slot(index)] = value
    }

    private fun slot(index: Int): Int =
        localSlot(StackType.INT_ARRAY, index, memory.intArrayHolderBase, memory.frameOrFault().intArrayHolderSize)
}

/** LongArray ホルダー。null も格納できる（要件 5.5）。 */
@JvmInline
value class LongArrayHolder internal constructor(private val memory: McvmMemory) {
    operator fun get(index: Int): LongArray? = memory.longArrayHolders[slot(index)]

    operator fun set(index: Int, value: LongArray?) {
        memory.longArrayHolders[slot(index)] = value
    }

    private fun slot(index: Int): Int =
        localSlot(StackType.LONG_ARRAY, index, memory.longArrayHolderBase, memory.frameOrFault().longArrayHolderSize)
}

/** StringArray ホルダー。null も格納できる（要件 5.5）。 */
@JvmInline
value class StringArrayHolder internal constructor(private val memory: McvmMemory) {
    operator fun get(index: Int): StringArray? = memory.stringArrayHolders[slot(index)]

    operator fun set(index: Int, value: StringArray?) {
        memory.stringArrayHolders[slot(index)] = value
    }

    private fun slot(index: Int): Int = localSlot(
        StackType.STRING_ARRAY, index, memory.stringArrayHolderBase, memory.frameOrFault().stringArrayHolderSize,
    )
}

/** ObjectArray ホルダー。null も格納できる（要件 5.5）。 */
@JvmInline
value class ObjectArrayHolder internal constructor(private val memory: McvmMemory) {
    operator fun get(index: Int): McvmObjectArray? = memory.objectArrayHolders[slot(index)]

    operator fun set(index: Int, value: McvmObjectArray?) {
        memory.objectArrayHolders[slot(index)] = value
    }

    private fun slot(index: Int): Int = localSlot(
        StackType.OBJECT_ARRAY, index, memory.objectArrayHolderBase, memory.frameOrFault().objectArrayHolderSize,
    )
}

/** 現在のフレーム。無ければ [MemoryFault.NO_FRAME]（要件 5.4）。 */
private fun McvmMemory.frameOrFault(): Frame =
    currentFrame ?: throw McvmMemoryException(MemoryFault.NO_FRAME, null, -1, -1)

/**
 * [type] の領域で、ベース [base]・サイズ [size] の現在フレームの [index] 番目の実際の位置を返す。
 * 範囲外なら [MemoryFault.LOCAL_INDEX_OUT_OF_RANGE]（index = 指定番号、limit = サイズ。要件 5.3）。
 */
private fun localSlot(type: StackType, index: Int, base: Int, size: Int): Int {
    if (index < 0 || index >= size) {
        throw McvmMemoryException(MemoryFault.LOCAL_INDEX_OUT_OF_RANGE, type, index, size)
    }
    return base + index
}
