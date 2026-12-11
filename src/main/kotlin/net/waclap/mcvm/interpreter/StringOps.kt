// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.math.sign
import net.waclap.mcvm.memory.PackedByteArray
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 文字列命令（0xC5〜0xD0）を実行する（要件 12.1–12.12）。
 *
 * 主ループの第 1 段の `when` から委ねられる第 2 段。取り出し順は memo どおり:
 * - `tadd` / `tcmp` は `a` → `b` の順に取り出し、`b + a` / `b` と `a` の比較（要件 12.1, 12.10）。
 * - `getc` は文字列 → 番号、`substr` は文字列 → 終了位置 → 開始位置（要件 12.5, 12.6）。
 *
 * 文字列・配列が null なら null 参照、`getc` / `substr` の範囲外は範囲を先に検査して範囲外アクセスの組み込み例外にする
 * （JVM の例外に頼らない）（要件 12.11, 12.12）。
 * UTF-8 との相互変換は vm-memory の [PackedByteArray] を介し、不正なバイト列は置換文字（U+FFFD）にする（要件 12.8, 12.9）。
 * パック形式の実体が不正な場合は vm-memory の異常を主ループで変換表に従って組み込み例外にする。
 *
 * 文字列命令は新しい文字列・配列を作るため、確保なしの要件の対象外とする。
 *
 * @param op 実行する命令の opcode。
 * @param function 実行中の関数（発生位置の記録に使う）。
 * @param instrStart 命令の先頭位置（発生位置の記録に使う）。
 * @throws VmThrow 命令が例外で終了したとき。
 */
internal fun Mcvm.execString(op: Int, function: FrameImage, instrStart: Int) {
    when (op) {
        I.TADD -> {
            val a = popString()
            val b = popString()
            if (a == null || b == null) throw nullString(function, instrStart)
            pushString(b + a)
        }
        // 下位 16 ビットを UTF-16 のコード単位にする（要件 12.2）
        I.C2T -> pushString((popInt() and 0xFFFF).toChar().toString())
        I.I2T -> pushString(popInt().toString())
        I.L2T -> pushString(popLong().toString())
        // Kotlin（JVM）の標準の表記（NaN・Infinity・-0.0・1.0E10 など）（要件 12.4）
        I.F2T -> pushString(Float.fromBits(popInt()).toString())
        I.D2T -> pushString(Double.fromBits(popLong()).toString())
        I.GETC -> {
            val str = popString()
            val index = popInt()
            val text = str ?: throw nullString(function, instrStart)
            if (index < 0 || index >= text.length) {
                throw outOfBounds("index $index out of bounds for length ${text.length}", function, instrStart)
            }
            pushInt(text[index].code)
        }
        I.SUBSTR -> {
            val str = popString()
            val to = popInt()
            val from = popInt()
            val text = str ?: throw nullString(function, instrStart)
            if (from < 0 || to > text.length || from > to) {
                throw outOfBounds("range [$from, $to) out of bounds for length ${text.length}", function, instrStart)
            }
            pushString(text.substring(from, to))
        }
        I.STRLEN -> pushInt((popString() ?: throw nullString(function, instrStart)).length)
        I.STR2ARRAY -> pushIntArray((popString() ?: throw nullString(function, instrStart)).toPackedUtf8().raw)
        I.ARRAY2STR -> {
            val raw = popIntArray() ?: throw nullArray(function, instrStart)
            pushString(PackedByteArray(raw).decodeUtf8())
        }
        I.TCMP -> {
            val a = popString()
            val b = popString()
            if (a == null || b == null) throw nullString(function, instrStart)
            // UTF-16 コード単位の辞書順を -1・0・1 に正規化する（要件 12.10）
            pushInt(b.compareTo(a).sign)
        }
        else -> error("not a string instruction: $op") // 主ループは文字列命令だけを委ねるので到達しない
    }
}

/** 文字列を UTF-8 でエンコードしたパック形式のバイト配列（要件 12.8）。 */
private fun String.toPackedUtf8(): PackedByteArray {
    val bytes = encodeToByteArray()
    val packed = PackedByteArray.create(bytes.size)
    for (i in bytes.indices) packed[i] = bytes[i]
    return packed
}

/** パック形式のバイト配列を UTF-8 としてデコードした文字列。不正なバイト列は U+FFFD にする（要件 12.9）。 */
private fun PackedByteArray.decodeUtf8(): String {
    val bytes = ByteArray(size)
    for (i in bytes.indices) bytes[i] = this[i]
    return bytes.decodeToString()
}

/** null の文字列への操作の null 参照の組み込み例外（要件 12.11）。 */
private fun Mcvm.nullString(function: FrameImage, instrStart: Int): VmThrow =
    VmThrow(newException(BuiltinExceptionKind.NULL_POINTER, "string is null", function, instrStart))

/** null の配列への操作の null 参照の組み込み例外（要件 12.11）。 */
private fun Mcvm.nullArray(function: FrameImage, instrStart: Int): VmThrow =
    VmThrow(newException(BuiltinExceptionKind.NULL_POINTER, "array is null", function, instrStart))

/** 範囲外アクセスの組み込み例外（要件 12.12）。 */
private fun Mcvm.outOfBounds(message: String, function: FrameImage, instrStart: Int): VmThrow =
    VmThrow(newException(BuiltinExceptionKind.INDEX_OUT_OF_BOUNDS, message, function, instrStart))
