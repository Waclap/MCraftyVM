// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.math.absoluteValue
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 数値命令（型変換・整数演算・浮動小数点演算・比較。0x15〜0x6A）を実行する（要件 2.5, 4.x, 5.x, 6.x, 7.1–7.4）。
 *
 * 主ループの第 1 段の `when` から委ねられる第 2 段。2 つのオペランドを取る命令は、先に取り出した値を右辺 `a`、
 * 次に取り出した値を左辺 `b` として `b 演算 a` を積む（要件 2.5）。値はスタックの間で直接受け渡し、オブジェクトを確保しない（要件 2.8）。
 *
 * - 型変換（要件 4.1–4.6）: Float は Int スタック、Double は Long スタック上のビット列として扱う。
 *   整数の縮小は下位ビットの取り出し、浮動小数点への変換は IEEE 754 の最近接丸め、整数への変換は 0 方向への切り捨て
 *   （NaN は 0、範囲外は飽和）で、いずれも Kotlin の変換と同じ。
 * - 整数演算（要件 5.1–5.9）: 桁あふれは 2 の補数のラップ。除数 0 と、負の指数で底 0 の累乗は算術例外。
 *   シフト量は Int スタックから取り出し、Kotlin の `shl` / `shr` と同じく Int は下位 5 ビット、Long は下位 6 ビットだけを使う。
 *
 * - 浮動小数点演算（要件 6.1–6.6）: IEEE 754 のとおりで、0 除算も例外にせず無限大・NaN を積む。累乗は `Math.pow`、整数乗（指数は Int）は底と同じ型での繰り返し二乗法、
 *   min / max は `Math.min` / `Math.max`（NaN の伝播、-0.0 < 0.0）。絶対値・符号反転は符号ビットだけを変える
 *   （NaN の内容も保つためビット列のまま演算する）。特殊値の判定は 1 / 0 を Int スタックに積む。
 * - 比較（要件 7.1–7.4）: 結果は Int スタックに -1・0・1 で積み、Float / Double でどちらかが NaN なら [UNORDERED]。
 *   `fg`〜`fle` は比較結果を取り出し、[UNORDERED] なら `fne` だけ 1、それ以外は 0 と比べた真偽を 1 / 0 で積む。
 *
 * @param op 実行する命令の opcode。
 * @param function 実行中の関数（発生位置の記録に使う）。
 * @param instrStart 命令の先頭位置（発生位置の記録に使う）。
 * @throws VmThrow 命令が例外で終了したとき。
 */
internal fun Mcvm.execNumeric(op: Int, function: FrameImage, instrStart: Int) {
    when (op) {
        // Int への拡大（要件 4.1）: 値は既に Int スタック上の Int なので変更しない（空なら不正コードにするため取り出して積み直す）
        I.Z2I, I.C2I, I.B2I, I.S2I -> pushInt(popInt())

        // Int からの縮小（要件 4.2）
        I.I2Z -> pushInt(popInt() and 1)
        I.I2C -> pushInt(popInt() and 0xFFFF)
        I.I2B -> pushInt(popInt().toByte().toInt())
        I.I2S -> pushInt(popInt().toShort().toInt())

        // Int ⇔ Long（要件 4.3）
        I.L2I -> pushInt(popLong().toInt())
        I.I2L -> pushLong(popInt().toLong())

        // 浮動小数点への変換（要件 4.4, 4.6）
        I.I2F -> pushInt(popInt().toFloat().toBits())
        I.I2D -> pushLong(popInt().toDouble().toBits())
        I.L2F -> pushInt(popLong().toFloat().toBits())
        I.L2D -> pushLong(popLong().toDouble().toBits())
        I.F2D -> pushLong(Float.fromBits(popInt()).toDouble().toBits())
        I.D2F -> pushInt(Double.fromBits(popLong()).toFloat().toBits())

        // 整数への変換（要件 4.5, 4.6）
        I.F2I -> pushInt(Float.fromBits(popInt()).toInt())
        I.F2L -> pushLong(Float.fromBits(popInt()).toLong())
        I.D2I -> pushInt(Double.fromBits(popLong()).toInt())
        I.D2L -> pushLong(Double.fromBits(popLong()).toLong())

        // Int の演算（要件 5.1–5.9）
        I.IADD -> { val a = popInt(); val b = popInt(); pushInt(b + a) }
        I.ISUB -> { val a = popInt(); val b = popInt(); pushInt(b - a) }
        I.IMUL -> { val a = popInt(); val b = popInt(); pushInt(b * a) }
        I.IDIV -> {
            val a = popInt(); val b = popInt()
            if (a == 0) throw divisionByZero(function, instrStart)
            pushInt(b / a)
        }
        I.IREM -> {
            val a = popInt(); val b = popInt()
            if (a == 0) throw divisionByZero(function, instrStart)
            pushInt(b % a)
        }
        I.IPOW -> {
            val a = popInt(); val b = popInt()
            if (a < 0 && b == 0) throw zeroToNegativePower(function, instrStart)
            pushInt(intPow(b, a))
        }
        I.IMIN -> { val a = popInt(); val b = popInt(); pushInt(min(b, a)) }
        I.IMAX -> { val a = popInt(); val b = popInt(); pushInt(max(b, a)) }
        I.IABS -> pushInt(popInt().absoluteValue)
        I.INEG -> pushInt(-popInt())
        I.IAND -> { val a = popInt(); val b = popInt(); pushInt(b and a) }
        I.IOR -> { val a = popInt(); val b = popInt(); pushInt(b or a) }
        I.IXOR -> { val a = popInt(); val b = popInt(); pushInt(b xor a) }
        I.ISHL -> { val a = popInt(); val b = popInt(); pushInt(b shl a) }
        I.ISHR -> { val a = popInt(); val b = popInt(); pushInt(b shr a) }
        I.IINV -> pushInt(popInt().inv())

        // Long の演算（要件 5.1–5.9）
        I.LADD -> { val a = popLong(); val b = popLong(); pushLong(b + a) }
        I.LSUB -> { val a = popLong(); val b = popLong(); pushLong(b - a) }
        I.LMUL -> { val a = popLong(); val b = popLong(); pushLong(b * a) }
        I.LDIV -> {
            val a = popLong(); val b = popLong()
            if (a == 0L) throw divisionByZero(function, instrStart)
            pushLong(b / a)
        }
        I.LREM -> {
            val a = popLong(); val b = popLong()
            if (a == 0L) throw divisionByZero(function, instrStart)
            pushLong(b % a)
        }
        I.LPOW -> {
            val a = popLong(); val b = popLong()
            if (a < 0L && b == 0L) throw zeroToNegativePower(function, instrStart)
            pushLong(longPow(b, a))
        }
        I.LMIN -> { val a = popLong(); val b = popLong(); pushLong(min(b, a)) }
        I.LMAX -> { val a = popLong(); val b = popLong(); pushLong(max(b, a)) }
        I.LABS -> pushLong(popLong().absoluteValue)
        I.LNEG -> pushLong(-popLong())
        I.LAND -> { val a = popLong(); val b = popLong(); pushLong(b and a) }
        I.LOR -> { val a = popLong(); val b = popLong(); pushLong(b or a) }
        I.LXOR -> { val a = popLong(); val b = popLong(); pushLong(b xor a) }
        // シフト量 a は Int スタックから取り出す（要件 5.6）
        I.LSHL -> { val a = popInt(); val b = popLong(); pushLong(b shl a) }
        I.LSHR -> { val a = popInt(); val b = popLong(); pushLong(b shr a) }
        I.LINV -> pushLong(popLong().inv())

        // Int / Long の比較（要件 7.1）
        I.ICMP -> { val a = popInt(); val b = popInt(); pushInt(intCmp(b, a)) }
        I.LCMP -> { val a = popLong(); val b = popLong(); pushInt(longCmp(b, a)) }

        // Float の演算（要件 6.1–6.6, 7.2, 7.3）
        I.FADD -> { val a = popFloat(); val b = popFloat(); pushFloat(b + a) }
        I.FSUB -> { val a = popFloat(); val b = popFloat(); pushFloat(b - a) }
        I.FMUL -> { val a = popFloat(); val b = popFloat(); pushFloat(b * a) }
        I.FDIV -> { val a = popFloat(); val b = popFloat(); pushFloat(b / a) }
        I.FPOW -> { val a = popFloat(); val b = popFloat(); pushFloat(b.pow(a)) }
        // 整数乗（要件 6.6）: 指数は Int、底と同じ型での繰り返し二乗法
        I.FPOWI -> { val a = popInt(); val b = popFloat(); pushFloat(floatPowi(b, a)) }
        I.FMIN -> { val a = popFloat(); val b = popFloat(); pushFloat(min(b, a)) }
        I.FMAX -> { val a = popFloat(); val b = popFloat(); pushFloat(max(b, a)) }
        I.FABS -> pushInt(popInt() and FLOAT_MAGNITUDE_MASK)
        I.FNEG -> pushInt(popInt() xor Int.MIN_VALUE)
        I.FCMP -> { val a = popFloat(); val b = popFloat(); pushInt(floatCmp(b, a)) }
        I.FISNAN -> pushInt(popFloat().isNaN().toInt())
        I.FISPINF -> pushInt((popFloat() == Float.POSITIVE_INFINITY).toInt())
        I.FISNINF -> pushInt((popFloat() == Float.NEGATIVE_INFINITY).toInt())

        // Double の演算（要件 6.1–6.6, 7.2, 7.3）
        I.DADD -> { val a = popDouble(); val b = popDouble(); pushDouble(b + a) }
        I.DSUB -> { val a = popDouble(); val b = popDouble(); pushDouble(b - a) }
        I.DMUL -> { val a = popDouble(); val b = popDouble(); pushDouble(b * a) }
        I.DDIV -> { val a = popDouble(); val b = popDouble(); pushDouble(b / a) }
        I.DPOW -> { val a = popDouble(); val b = popDouble(); pushDouble(b.pow(a)) }
        I.DPOWI -> { val a = popInt(); val b = popDouble(); pushDouble(doublePowi(b, a)) }
        I.DMIN -> { val a = popDouble(); val b = popDouble(); pushDouble(min(b, a)) }
        I.DMAX -> { val a = popDouble(); val b = popDouble(); pushDouble(max(b, a)) }
        I.DABS -> pushLong(popLong() and DOUBLE_MAGNITUDE_MASK)
        I.DNEG -> pushLong(popLong() xor Long.MIN_VALUE)
        I.DCMP -> { val a = popDouble(); val b = popDouble(); pushInt(doubleCmp(b, a)) }
        I.DISNAN -> pushInt(popDouble().isNaN().toInt())
        I.DISPINF -> pushInt((popDouble() == Double.POSITIVE_INFINITY).toInt())
        I.DISNINF -> pushInt((popDouble() == Double.NEGATIVE_INFINITY).toInt())

        // 比較結果の判定（要件 7.4）: UNORDERED は fne だけ真
        I.FG -> { val a = popInt(); pushInt((a != UNORDERED && a > 0).toInt()) }
        I.FGE -> { val a = popInt(); pushInt((a != UNORDERED && a >= 0).toInt()) }
        I.FE -> { val a = popInt(); pushInt((a != UNORDERED && a == 0).toInt()) }
        I.FNE -> { val a = popInt(); pushInt((a == UNORDERED || a != 0).toInt()) }
        I.FL -> { val a = popInt(); pushInt((a != UNORDERED && a < 0).toInt()) }
        I.FLE -> { val a = popInt(); pushInt((a != UNORDERED && a <= 0).toInt()) }

        // 第 1 段が数値命令以外の opcode を渡すことはない（念のため不正コードにする）
        else -> error("not a numeric instruction: $op") // 主ループは数値命令だけを委ねるので到達しない
    }
}

/**
 * Int の `b` の `a` 乗（要件 5.7, 5.8）。
 *
 * `a` が 0 以上なら 2 乗の繰り返しで桁あふれを含めて計算する（`a == 0` は `b` にかかわらず 1）。
 * `a` が負なら整数の切り捨て除算と整合させ、`b` が 1 なら 1、-1 なら `a` の偶奇で 1 / -1、それ以外の 0 でない `b` なら 0。
 *
 * @throws ArithmeticException `a` が負で `b` が 0 のとき。命令の実行では呼び出し側が先に検査して算術例外にする（要件 5.9）。
 */
internal fun intPow(b: Int, a: Int): Int {
    if (a < 0) {
        return when (b) {
            1 -> 1
            -1 -> if ((a and 1) == 0) 1 else -1
            0 -> throw ArithmeticException(ZERO_TO_NEGATIVE_POWER)
            else -> 0
        }
    }
    var result = 1
    var base = b
    var exponent = a
    while (exponent != 0) {
        if ((exponent and 1) != 0) result *= base
        base *= base
        exponent = exponent ushr 1
    }
    return result
}

/**
 * Long の `b` の `a` 乗（要件 5.7, 5.8）。規則は [intPow] と同じ。
 *
 * @throws ArithmeticException `a` が負で `b` が 0 のとき。命令の実行では呼び出し側が先に検査して算術例外にする（要件 5.9）。
 */
internal fun longPow(b: Long, a: Long): Long {
    if (a < 0L) {
        return when (b) {
            1L -> 1L
            -1L -> if ((a and 1L) == 0L) 1L else -1L
            0L -> throw ArithmeticException(ZERO_TO_NEGATIVE_POWER)
            else -> 0L
        }
    }
    var result = 1L
    var base = b
    var exponent = a
    while (exponent != 0L) {
        if ((exponent and 1L) != 0L) result *= base
        base *= base
        exponent = exponent ushr 1
    }
    return result
}

/**
 * Float の `b` の `a` 乗（要件 6.6）。[intPow] と同じ繰り返し二乗法で `b` の `|a|` 乗を Float の乗算だけで求め、
 * `a` が負ならその逆数を返す。`a` が 0 なら `b` にかかわらず 1。例外は投げない（0 の負の乗は ±無限大）。
 *
 * `a` が [Int.MIN_VALUE] のとき `-a` は [Int.MIN_VALUE] のままだが、`ushr` で符号なしの 2^31 として扱われる。
 */
internal fun floatPowi(b: Float, a: Int): Float {
    var result = 1f
    var base = b
    var exponent = if (a < 0) -a else a
    while (exponent != 0) {
        if ((exponent and 1) != 0) result *= base
        base *= base
        exponent = exponent ushr 1
    }
    return if (a < 0) 1f / result else result
}

/**
 * Double の `b` の `a` 乗（要件 6.6）。規則は [floatPowi] と同じで、乗算は Double だけで行う。
 */
internal fun doublePowi(b: Double, a: Int): Double {
    var result = 1.0
    var base = b
    var exponent = if (a < 0) -a else a
    while (exponent != 0) {
        if ((exponent and 1) != 0) result *= base
        base *= base
        exponent = exponent ushr 1
    }
    return if (a < 0) 1.0 / result else result
}

/**
 * Int の `b` と `a` の比較（要件 7.1）。`b` が小さければ -1、等しければ 0、大きければ 1。
 */
internal fun intCmp(b: Int, a: Int): Int = if (b < a) -1 else if (b > a) 1 else 0

/**
 * Long の `b` と `a` の比較（要件 7.1）。規則は [intCmp] と同じ。
 */
internal fun longCmp(b: Long, a: Long): Int = if (b < a) -1 else if (b > a) 1 else 0

/**
 * Float の `b` と `a` の比較（要件 7.2, 7.3）。
 *
 * どちらかが NaN なら [UNORDERED]、そうでなければ IEEE 754 の数値比較で -1・0・1（-0.0 と 0.0 は等しい）。
 * Kotlin の `Float.compareTo`（全順序で -0.0 < 0.0）とは異なる。
 */
internal fun floatCmp(b: Float, a: Float): Int =
    if (b.isNaN() || a.isNaN()) UNORDERED else if (b < a) -1 else if (b > a) 1 else 0

/**
 * Double の `b` と `a` の比較（要件 7.2, 7.3）。規則は [floatCmp] と同じ。
 */
internal fun doubleCmp(b: Double, a: Double): Int =
    if (b.isNaN() || a.isNaN()) UNORDERED else if (b < a) -1 else if (b > a) 1 else 0

/** Float のビット列から符号ビットを除くマスク（要件 6.4）。 */
private const val FLOAT_MAGNITUDE_MASK: Int = Int.MAX_VALUE

/** Double のビット列から符号ビットを除くマスク（要件 6.4）。 */
private const val DOUBLE_MAGNITUDE_MASK: Long = Long.MAX_VALUE

/** 真偽を Int スタックに積む 1 / 0 にする（要件 6.5, 7.4）。 */
@Suppress("NOTHING_TO_INLINE")
private inline fun Boolean.toInt(): Int = if (this) 1 else 0

/** Int スタックから Float（ビット列）を取り出す。 */
@Suppress("NOTHING_TO_INLINE")
private inline fun Mcvm.popFloat(): Float = Float.fromBits(popInt())

/** Float をビット列として Int スタックに積む。 */
@Suppress("NOTHING_TO_INLINE")
private inline fun Mcvm.pushFloat(value: Float) = pushInt(value.toBits())

/** Long スタックから Double（ビット列）を取り出す。 */
@Suppress("NOTHING_TO_INLINE")
private inline fun Mcvm.popDouble(): Double = Double.fromBits(popLong())

/** Double をビット列として Long スタックに積む。 */
@Suppress("NOTHING_TO_INLINE")
private inline fun Mcvm.pushDouble(value: Double) = pushLong(value.toBits())

/** `fcmp` / `dcmp` でどちらかが NaN のときの比較結果（要件 7.2）。-1・0・1 のどれとも異なる。 */
internal const val UNORDERED: Int = Int.MIN_VALUE

private const val ZERO_TO_NEGATIVE_POWER = "zero to a negative power"

/** 除数 0 の算術例外（要件 5.3）。 */
private fun Mcvm.divisionByZero(function: FrameImage, instrStart: Int): VmThrow =
    VmThrow(newException(BuiltinExceptionKind.ARITHMETIC, "division by zero", function, instrStart))

/** 負の指数で底 0 の累乗の算術例外（要件 5.9）。 */
private fun Mcvm.zeroToNegativePower(function: FrameImage, instrStart: Int): VmThrow =
    VmThrow(newException(BuiltinExceptionKind.ARITHMETIC, ZERO_TO_NEGATIVE_POWER, function, instrStart))
