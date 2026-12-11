// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.PackedBooleanArray
import net.waclap.mcvm.memory.PackedByteArray
import net.waclap.mcvm.memory.PackedCharArray
import net.waclap.mcvm.memory.PackedShortArray
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 配列命令（作成・要素の読み書き・サイズ。0x6F〜0x8E）を実行する（要件 8.1–8.10）。
 *
 * 主ループの第 1 段の `when` から委ねられる第 2 段。要素型は 8 種（パック形式の Z・C・B・S、Int、Long、String、Object）で、
 * Float / Double の配列は Int / Long の配列で表す。
 *
 * - 取り出し順は memo どおり: `aget` は番号 → 配列、`aset` は番号 → 配列 → 値（要件 8.5, 8.6）。
 * - パック形式（IntArray スタックの実体）は vm-memory の `PackedXxxArray` で読み書きする。読み出しは Z が 0 / 1、
 *   C が符号なし、B と S が符号拡張した Int。書き込みは Z が最下位 1 ビット、B が下位 8 ビット、C と S が下位 16 ビット（要件 8.5, 8.6）。
 *   範囲外・負サイズ・不正な実体は vm-memory の異常を主ループで変換表に従って組み込み例外にする（要件 8.4, 8.8, 8.10）。
 * - 素の配列は範囲・サイズを先に検査して組み込み例外にする（JVM の例外に頼らない）（要件 8.4, 8.8）。
 * - null の配列は null 参照の組み込み例外（要件 8.9）。範囲外・null では配列の内容を変えない（要件 8.8）。
 *
 * `aget` / `aset` / `asize` はオブジェクトを確保しない（要件 2.8）。`anew` は配列そのものを確保する。
 *
 * @param op 実行する命令の opcode。
 * @param function 実行中の関数（発生位置の記録に使う）。
 * @param instrStart 命令の先頭位置（発生位置の記録に使う）。
 * @throws VmThrow 命令が例外で終了したとき。
 */
internal fun Mcvm.execArray(op: Int, function: FrameImage, instrStart: Int) {
    when (op) {
        // Boolean（要件 8.1, 8.5–8.7）
        I.ANEW_Z -> pushIntArray(PackedBooleanArray.create(popInt()).raw)
        I.AGET_Z -> {
            val index = popInt()
            val array = popIntArray() ?: throw nullArray(function, instrStart)
            pushInt(if (PackedBooleanArray(array)[index]) 1 else 0)
        }
        I.ASET_Z -> {
            val index = popInt()
            val array = popIntArray()
            val value = popInt()
            PackedBooleanArray(array ?: throw nullArray(function, instrStart))[index] = (value and 1) != 0
        }
        I.ASIZE_Z -> pushInt(PackedBooleanArray(popIntArray() ?: throw nullArray(function, instrStart)).size)

        // Char（要件 8.1, 8.5–8.7）
        I.ANEW_C -> pushIntArray(PackedCharArray.create(popInt()).raw)
        I.AGET_C -> {
            val index = popInt()
            val array = popIntArray() ?: throw nullArray(function, instrStart)
            pushInt(PackedCharArray(array)[index].code)
        }
        I.ASET_C -> {
            val index = popInt()
            val array = popIntArray()
            val value = popInt()
            PackedCharArray(array ?: throw nullArray(function, instrStart))[index] = value.toChar()
        }
        I.ASIZE_C -> pushInt(PackedCharArray(popIntArray() ?: throw nullArray(function, instrStart)).size)

        // Byte（要件 8.1, 8.5–8.7）
        I.ANEW_B -> pushIntArray(PackedByteArray.create(popInt()).raw)
        I.AGET_B -> {
            val index = popInt()
            val array = popIntArray() ?: throw nullArray(function, instrStart)
            pushInt(PackedByteArray(array)[index].toInt())
        }
        I.ASET_B -> {
            val index = popInt()
            val array = popIntArray()
            val value = popInt()
            PackedByteArray(array ?: throw nullArray(function, instrStart))[index] = value.toByte()
        }
        I.ASIZE_B -> pushInt(PackedByteArray(popIntArray() ?: throw nullArray(function, instrStart)).size)

        // Short（要件 8.1, 8.5–8.7）
        I.ANEW_S -> pushIntArray(PackedShortArray.create(popInt()).raw)
        I.AGET_S -> {
            val index = popInt()
            val array = popIntArray() ?: throw nullArray(function, instrStart)
            pushInt(PackedShortArray(array)[index].toInt())
        }
        I.ASET_S -> {
            val index = popInt()
            val array = popIntArray()
            val value = popInt()
            PackedShortArray(array ?: throw nullArray(function, instrStart))[index] = value.toShort()
        }
        I.ASIZE_S -> pushInt(PackedShortArray(popIntArray() ?: throw nullArray(function, instrStart)).size)

        // Int（要件 8.2, 8.5–8.7）
        I.ANEW_I -> pushIntArray(IntArray(checkedSize(popInt(), function, instrStart)))
        I.AGET_I -> {
            val index = popInt()
            val array = popIntArray() ?: throw nullArray(function, instrStart)
            pushInt(array[checkedIndex(index, array.size, function, instrStart)])
        }
        I.ASET_I -> {
            val index = popInt()
            val array = popIntArray()
            val value = popInt()
            val target = array ?: throw nullArray(function, instrStart)
            target[checkedIndex(index, target.size, function, instrStart)] = value
        }
        I.ASIZE_I -> pushInt((popIntArray() ?: throw nullArray(function, instrStart)).size)

        // Long（要件 8.2, 8.5–8.7）
        I.ANEW_L -> pushLongArray(LongArray(checkedSize(popInt(), function, instrStart)))
        I.AGET_L -> {
            val index = popInt()
            val array = popLongArray() ?: throw nullArray(function, instrStart)
            pushLong(array[checkedIndex(index, array.size, function, instrStart)])
        }
        I.ASET_L -> {
            val index = popInt()
            val array = popLongArray()
            val value = popLong()
            val target = array ?: throw nullArray(function, instrStart)
            target[checkedIndex(index, target.size, function, instrStart)] = value
        }
        I.ASIZE_L -> pushInt((popLongArray() ?: throw nullArray(function, instrStart)).size)

        // String（要件 8.3, 8.5–8.7）
        I.ANEW_T -> pushStringArray(arrayOfNulls(checkedSize(popInt(), function, instrStart)))
        I.AGET_T -> {
            val index = popInt()
            val array = popStringArray() ?: throw nullArray(function, instrStart)
            pushString(array[checkedIndex(index, array.size, function, instrStart)])
        }
        I.ASET_T -> {
            val index = popInt()
            val array = popStringArray()
            val value = popString()
            val target = array ?: throw nullArray(function, instrStart)
            target[checkedIndex(index, target.size, function, instrStart)] = value
        }
        I.ASIZE_T -> pushInt((popStringArray() ?: throw nullArray(function, instrStart)).size)

        // Object（要件 8.3, 8.5–8.7）
        I.ANEW_O -> pushObjectArray(arrayOfNulls(checkedSize(popInt(), function, instrStart)))
        I.AGET_O -> {
            val index = popInt()
            val array = popObjectArray() ?: throw nullArray(function, instrStart)
            pushObject(array[checkedIndex(index, array.size, function, instrStart)])
        }
        I.ASET_O -> {
            val index = popInt()
            val array = popObjectArray()
            val value = popObject()
            val target = array ?: throw nullArray(function, instrStart)
            target[checkedIndex(index, target.size, function, instrStart)] = value
        }
        I.ASIZE_O -> pushInt((popObjectArray() ?: throw nullArray(function, instrStart)).size)

        else -> error("not an array instruction: $op") // 主ループは配列命令だけを委ねるので到達しない
    }
}

/** 素の配列の要素数 [size] を検査して返す。負なら負の配列サイズの組み込み例外（要件 8.4）。 */
private fun Mcvm.checkedSize(size: Int, function: FrameImage, instrStart: Int): Int {
    if (size < 0) {
        throw VmThrow(newException(BuiltinExceptionKind.NEGATIVE_ARRAY_SIZE, "negative array size: $size", function, instrStart))
    }
    return size
}

/** 素の配列の番号 [index] を要素数 [size] に対して検査して返す。範囲外なら範囲外アクセスの組み込み例外（要件 8.8）。 */
private fun Mcvm.checkedIndex(index: Int, size: Int, function: FrameImage, instrStart: Int): Int {
    if (index !in 0 until size) {
        throw VmThrow(
            newException(
                BuiltinExceptionKind.INDEX_OUT_OF_BOUNDS,
                "index $index out of bounds for length $size",
                function,
                instrStart,
            ),
        )
    }
    return index
}

/** null の配列への操作の null 参照の組み込み例外（要件 8.9）。 */
private fun Mcvm.nullArray(function: FrameImage, instrStart: Int): VmThrow =
    VmThrow(newException(BuiltinExceptionKind.NULL_POINTER, "array is null", function, instrStart))
