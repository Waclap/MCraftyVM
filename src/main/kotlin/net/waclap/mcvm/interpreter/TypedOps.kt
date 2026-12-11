// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/** 型インデックス（`jeq`〜`jle`・`inc`・`dec` の 1 バイト目のオペランド `#0`）: Int。 */
internal const val TYPE_INT: Int = 0

/** 型インデックス: Long。 */
internal const val TYPE_LONG: Int = 1

/** 型インデックス: Float（Int スタック・変数リスト上のビット列）。 */
internal const val TYPE_FLOAT: Int = 2

/** 型インデックス: Double（Long スタック・Long ホルダー上のビット列）。 */
internal const val TYPE_DOUBLE: Int = 3

/**
 * 比較分岐命令 [op]（`jeq`〜`jle`）の型 [type] の値を 2 つ取り出し（後に積んだ a、先に積んだ b）、分岐するなら true を返す。
 *
 * Int / Float は Int スタック、Long / Double は Long スタックから取り出す。比較は `icmp` / `lcmp` / `fcmp` / `dcmp` と同じで、
 * Float / Double のどちらかが NaN なら `jne` だけが成り立つ（`fne` と同じ規則。-0.0 と 0.0 は等しい）。
 * 主ループのバイトコード長を抑えるため、ここへ分ける。
 *
 * @throws VmThrow [type] が 0〜3 以外のとき（不正コード。値は取り出さない）、値が足りないとき。
 */
internal fun Mcvm.typedBranchTaken(op: Int, type: Int, function: McvmFunction, instrStart: Int): Boolean {
    val order = when (type) {
        TYPE_INT -> {
            val a = popInt()
            intCmp(popInt(), a)
        }
        TYPE_LONG -> {
            val a = popLong()
            longCmp(popLong(), a)
        }
        TYPE_FLOAT -> {
            val a = Float.fromBits(popInt())
            floatCmp(Float.fromBits(popInt()), a)
        }
        TYPE_DOUBLE -> {
            val a = Double.fromBits(popLong())
            doubleCmp(Double.fromBits(popLong()), a)
        }
        else -> throw invalidTypeIndex(type, function, instrStart)
    }
    if (order == UNORDERED) return op == I.JNE
    return when (op) {
        I.JEQ -> order == 0
        I.JNE -> order != 0
        I.JLT -> order < 0
        I.JGE -> order >= 0
        I.JGT -> order > 0
        else -> order <= 0 // I.JLE
    }
}

/**
 * `inc` / `dec`（[op]）で、変数 [index] の型 [type] の値を 1 増減する。スタックは使わない。
 *
 * - Int: `Var[index]`（桁あふれは循環する）
 * - Long: `lH[Var[index]]`（`push_l` と同じく、変数リストの値をホルダーの番号として読む。桁あふれは循環する）
 * - Float: `Var[index]` のビット列を Float として 1 増減する
 * - Double: `lH[Var[index]]` のビット列を Double として 1 増減する
 *
 * @throws VmThrow [type] が 0〜3 以外のとき（不正コード）。変数リスト・ホルダーの範囲外は vm-memory のアクセサが通知する。
 */
internal fun Mcvm.stepVariable(op: Int, type: Int, index: Int, function: McvmFunction, instrStart: Int) {
    val delta = if (op == I.INC) 1 else -1
    when (type) {
        TYPE_INT -> vars[index] = vars[index] + delta
        TYPE_LONG -> {
            val holder = vars[index]
            longHolder[holder] = longHolder[holder] + delta
        }
        TYPE_FLOAT -> vars[index] = (Float.fromBits(vars[index]) + delta).toBits()
        TYPE_DOUBLE -> {
            val holder = vars[index]
            longHolder[holder] = (Double.fromBits(longHolder[holder]) + delta).toBits()
        }
        else -> throw invalidTypeIndex(type, function, instrStart)
    }
}

/** 型インデックスが 0〜3 以外のときの不正コード例外。 */
private fun Mcvm.invalidTypeIndex(type: Int, function: McvmFunction, instrStart: Int): VmThrow = VmThrow(
    newException(
        BuiltinExceptionKind.INVALID_CODE,
        "type index $type out of range (0=Int, 1=Long, 2=Float, 3=Double)",
        function,
        instrStart,
    ),
)
