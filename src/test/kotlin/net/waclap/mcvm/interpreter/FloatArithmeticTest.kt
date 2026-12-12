// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.AllocationMeter
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * Float / Double の四則・累乗・整数乗・min / max・絶対値・符号反転・特殊値の判定（要件 6.1–6.6）と、`b 演算 a` のオペランド順（要件 2.5）。
 *
 * -0.0 と 0.0 を区別するため、結果はビット列で比較する（NaN の内容は演算では規定しないので `toBits` で正規化して比べる）。
 */
class FloatArithmeticTest {
    private val floatBinary = listOf(I.FADD, I.FSUB, I.FMUL, I.FDIV, I.FPOW, I.FMIN, I.FMAX)
    private val doubleBinary = listOf(I.DADD, I.DSUB, I.DMUL, I.DDIV, I.DPOW, I.DMIN, I.DMAX)
    private val floatUnary = listOf(I.FABS, I.FNEG, I.FISNAN, I.FISPINF, I.FISNINF)
    private val doubleUnary = listOf(I.DABS, I.DNEG, I.DISNAN, I.DISPINF, I.DISNINF)
    private val ops = NumericOpKit(
        floatBinary.associateWith { 2 to 0 } +
            floatUnary.associateWith { 1 to 0 } +
            doubleBinary.associateWith { 0 to 2 } +
            doubleUnary.associateWith { 0 to 1 } +
            mapOf(I.FPOWI to (2 to 0), I.DPOWI to (1 to 1)),
    )

    /** `b op a`（b を先に積む）の Float の結果。 */
    private fun f(op: Int, b: Float, a: Float): Float =
        Float.fromBits(ops.int(op, ints = intArrayOf(b.toBits(), a.toBits())))
    private fun f(op: Int, a: Float): Float = Float.fromBits(ops.int(op, ints = intArrayOf(a.toBits())))
    private fun d(op: Int, b: Double, a: Double): Double =
        Double.fromBits(ops.long(op, longs = longArrayOf(b.toBits(), a.toBits())))
    private fun d(op: Int, a: Double): Double = Double.fromBits(ops.long(op, longs = longArrayOf(a.toBits())))

    /** `fpowi` / `dpowi`: 底 [b] を先に、整数の指数 [a] を後に積んだ結果。 */
    private fun fi(b: Float, a: Int): Float = Float.fromBits(ops.int(I.FPOWI, ints = intArrayOf(b.toBits(), a)))
    private fun di(b: Double, a: Int): Double =
        Double.fromBits(ops.long(I.DPOWI, ints = intArrayOf(a), longs = longArrayOf(b.toBits())))

    /** 特殊値の判定（Int を積む）。 */
    private fun fIs(op: Int, a: Float): Int = ops.int(op, ints = intArrayOf(a.toBits()))
    private fun dIs(op: Int, a: Double): Int = ops.int(op, longs = longArrayOf(a.toBits()))

    private fun assertBits(expected: Float, actual: Float) =
        assertEquals(expected.toBits(), actual.toBits(), "expected $expected but was $actual")
    private fun assertBits(expected: Double, actual: Double) =
        assertEquals(expected.toBits(), actual.toBits(), "expected $expected but was $actual")

    // ---- オペランドの順（要件 2.5） ----

    @Test
    fun `binary operations compute b op a with a popped first`() {
        assertBits(7f, f(I.FSUB, 10f, 3f))
        assertBits(2.5f, f(I.FDIV, 10f, 4f))
        assertBits(1000f, f(I.FPOW, 10f, 3f))
        assertBits(7.0, d(I.DSUB, 10.0, 3.0))
        assertBits(2.5, d(I.DDIV, 10.0, 4.0))
        assertBits(1000.0, d(I.DPOW, 10.0, 3.0))
        assertBits(1000f, fi(10f, 3))
        assertBits(0.25, di(2.0, -2))
    }

    // ---- 四則（要件 6.1） ----

    @Test
    fun `float arithmetic follows ieee 754`() {
        assertBits(0.1f + 0.2f, f(I.FADD, 0.1f, 0.2f))
        assertBits(-6f, f(I.FMUL, 2f, -3f))
        assertBits(Float.POSITIVE_INFINITY, f(I.FMUL, Float.MAX_VALUE, 2f))
        assertBits(Float.POSITIVE_INFINITY, f(I.FADD, Float.POSITIVE_INFINITY, 1f))
        assertTrue(f(I.FSUB, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY).isNaN())
        assertTrue(f(I.FMUL, 0f, Float.POSITIVE_INFINITY).isNaN())
        assertTrue(f(I.FADD, Float.NaN, 1f).isNaN())
        assertBits(-0f, f(I.FMUL, -1f, 0f))
        assertBits(0f, f(I.FADD, -0f, 0f))
        assertBits(-0f, f(I.FADD, -0f, -0f))
    }

    @Test
    fun `double arithmetic follows ieee 754`() {
        assertBits(0.1 + 0.2, d(I.DADD, 0.1, 0.2))
        assertBits(-6.0, d(I.DMUL, 2.0, -3.0))
        assertBits(Double.POSITIVE_INFINITY, d(I.DMUL, Double.MAX_VALUE, 2.0))
        assertTrue(d(I.DSUB, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY).isNaN())
        assertTrue(d(I.DMUL, 0.0, Double.NEGATIVE_INFINITY).isNaN())
        assertTrue(d(I.DADD, Double.NaN, 1.0).isNaN())
        assertBits(-0.0, d(I.DMUL, -1.0, 0.0))
        assertBits(0.0, d(I.DADD, -0.0, 0.0))
    }

    @Test
    fun `division by zero yields infinity or nan without an exception`() {
        assertBits(Float.POSITIVE_INFINITY, f(I.FDIV, 1f, 0f))
        assertBits(Float.NEGATIVE_INFINITY, f(I.FDIV, 1f, -0f))
        assertBits(Float.NEGATIVE_INFINITY, f(I.FDIV, -1f, 0f))
        assertTrue(f(I.FDIV, 0f, 0f).isNaN())
        assertBits(Double.POSITIVE_INFINITY, d(I.DDIV, 1.0, 0.0))
        assertBits(Double.NEGATIVE_INFINITY, d(I.DDIV, 1.0, -0.0))
        assertBits(Double.NEGATIVE_INFINITY, d(I.DDIV, -1.0, 0.0))
        assertTrue(d(I.DDIV, 0.0, 0.0).isNaN())
    }

    // ---- 累乗（要件 6.2） ----

    @Test
    fun `pow follows Math pow`() {
        val doubles = listOf(
            0.0, -0.0, 1.0, -1.0, 2.0, -2.0, 0.5, -0.5, 3.0, -3.0, 1e300, -1e300,
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
        )
        for (b in doubles) for (a in doubles) {
            assertBits(Math.pow(b, a), d(I.DPOW, b, a))
        }
        val floats = doubles.map { it.toFloat() }
        for (b in floats) for (a in floats) {
            assertBits(b.pow(a), f(I.FPOW, b, a))
            assertBits(Math.pow(b.toDouble(), a.toDouble()).toFloat(), f(I.FPOW, b, a))
        }
        // 0 の 0 乗・NaN の 0 乗は 1、1 の NaN 乗は NaN、0 の負の乗は無限大（例外にしない）
        assertBits(1.0, d(I.DPOW, 0.0, 0.0))
        assertBits(1.0, d(I.DPOW, Double.NaN, 0.0))
        assertTrue(d(I.DPOW, 1.0, Double.NaN).isNaN())
        assertBits(Double.POSITIVE_INFINITY, d(I.DPOW, 0.0, -1.0))
        assertBits(Double.NEGATIVE_INFINITY, d(I.DPOW, -0.0, -1.0))
        assertBits(Float.POSITIVE_INFINITY, f(I.FPOW, 0f, -1f))
        assertBits(0.25f, f(I.FPOW, 2f, -2f))
    }

    // ---- 整数乗（要件 6.6）: 底と同じ型での繰り返し二乗法、負の指数は最後に逆数 ----

    @Test
    fun `powi matches Math pow when every step is exact`() {
        // 2 の累乗は途中も結果も正確なので、計算の順によらず Math.pow と一致する
        for (b in listOf(2.0, -2.0, 0.5, -0.5)) for (a in -1022..1022) {
            assertBits(Math.pow(b, a.toDouble()), di(b, a))
        }
        for (b in listOf(2f, -2f, 0.5f, -0.5f)) for (a in -126..126) {
            assertBits(Math.pow(b.toDouble(), a.toDouble()).toFloat(), fi(b, a))
        }
        // 3 の累乗は Double で 3^33、Float で 3^15 まで正確。負の指数は正確な累乗の逆数（丸めは 1 回）
        for (b in listOf(3.0, -3.0)) for (n in 0..33) {
            val exact = Math.pow(b, n.toDouble())
            assertBits(exact, di(b, n))
            assertBits(1.0 / exact, di(b, -n))
        }
        for (b in listOf(3f, -3f)) for (n in 0..15) {
            val exact = Math.pow(b.toDouble(), n.toDouble()).toFloat()
            assertBits(exact, fi(b, n))
            assertBits(1f / exact, fi(b, -n))
        }
    }

    @Test
    fun `powi of special values does not throw`() {
        // 指数 0 は底にかかわらず 1
        for (b in listOf(0.0, -0.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 5.0)) {
            assertBits(1.0, di(b, 0))
            assertBits(1f, fi(b.toFloat(), 0))
        }
        assertTrue(di(Double.NaN, 1).isNaN())
        assertTrue(di(Double.NaN, -1).isNaN())
        assertTrue(fi(Float.NaN, Int.MIN_VALUE).isNaN())
        // 0 の負の乗は 1 / ±0 で ±無限大（例外にしない）
        assertBits(Double.POSITIVE_INFINITY, di(0.0, -1))
        assertBits(Double.NEGATIVE_INFINITY, di(-0.0, -1))
        assertBits(Double.POSITIVE_INFINITY, di(-0.0, -2))
        assertBits(Float.POSITIVE_INFINITY, fi(0f, -1))
        assertBits(Float.NEGATIVE_INFINITY, fi(-0f, -1))
        assertBits(-0f, fi(-0f, 3))
        assertBits(0f, fi(-0f, 2))
        // 無限大
        assertBits(Double.POSITIVE_INFINITY, di(Double.POSITIVE_INFINITY, 2))
        assertBits(Double.NEGATIVE_INFINITY, di(Double.NEGATIVE_INFINITY, 3))
        assertBits(Double.POSITIVE_INFINITY, di(Double.NEGATIVE_INFINITY, 2))
        assertBits(0.0, di(Double.POSITIVE_INFINITY, -1))
        assertBits(-0.0, di(Double.NEGATIVE_INFINITY, -1))
        assertBits(-0f, fi(Float.NEGATIVE_INFINITY, -3))
    }

    @Test
    fun `powi handles extreme exponents with the sign of odd powers`() {
        // Int.MIN_VALUE の |a| は 2^31（偶数）、Int.MAX_VALUE は奇数
        assertBits(1.0, di(1.0, Int.MIN_VALUE))
        assertBits(1.0, di(-1.0, Int.MIN_VALUE))
        assertBits(-1.0, di(-1.0, Int.MAX_VALUE))
        assertBits(1.0, di(-1.0, Int.MAX_VALUE - 1))
        assertBits(0.0, di(2.0, Int.MIN_VALUE))
        assertBits(Double.POSITIVE_INFINITY, di(0.5, Int.MIN_VALUE))
        assertBits(Double.POSITIVE_INFINITY, di(2.0, Int.MAX_VALUE))
        assertBits(Double.NEGATIVE_INFINITY, di(-2.0, Int.MAX_VALUE))
        assertBits(-0.0, di(-2.0, Int.MIN_VALUE + 1))
        // Float にすると偶数の 2^31 に丸まる Int.MAX_VALUE でも、fpowi は奇数の指数として符号を保つ
        assertBits(-1f, fi(-1f, Int.MAX_VALUE))
        assertBits(1f, f(I.FPOW, -1f, Int.MAX_VALUE.toFloat()))
        assertBits(1f, fi(-1f, Int.MIN_VALUE))
        assertBits(0f, fi(2f, Int.MIN_VALUE))
    }

    @Test
    fun `powi multiplies only in the type of the base`() {
        // 1e20f の 2 乗は Float で無限大になるので、その逆数は 0（Double で計算すれば 1e-40 で 0 にならない）
        assertBits(0f, fi(1e20f, -2))
        assertTrue(Math.pow(1e20, -2.0).toFloat() != 0f)
        // Double でも同じく、1e160 の 2 乗が無限大になり 0（Math.pow なら非正規化数の 1e-320）
        assertBits(0.0, di(1e160, -2))
        assertTrue(Math.pow(1e160, -2.0) != 0.0)
    }

    // ---- min / max（要件 6.3） ----

    @Test
    fun `min and max propagate nan`() {
        assertTrue(f(I.FMIN, Float.NaN, 1f).isNaN())
        assertTrue(f(I.FMIN, 1f, Float.NaN).isNaN())
        assertTrue(f(I.FMAX, Float.NaN, 1f).isNaN())
        assertTrue(f(I.FMAX, Float.NEGATIVE_INFINITY, Float.NaN).isNaN())
        assertTrue(d(I.DMIN, Double.NaN, 1.0).isNaN())
        assertTrue(d(I.DMIN, 1.0, Double.NaN).isNaN())
        assertTrue(d(I.DMAX, Double.NaN, 1.0).isNaN())
        assertTrue(d(I.DMAX, Double.POSITIVE_INFINITY, Double.NaN).isNaN())
    }

    @Test
    fun `min and max treat negative zero as smaller than zero`() {
        assertBits(-0f, f(I.FMIN, -0f, 0f))
        assertBits(-0f, f(I.FMIN, 0f, -0f))
        assertBits(0f, f(I.FMAX, -0f, 0f))
        assertBits(0f, f(I.FMAX, 0f, -0f))
        assertBits(-0.0, d(I.DMIN, -0.0, 0.0))
        assertBits(-0.0, d(I.DMIN, 0.0, -0.0))
        assertBits(0.0, d(I.DMAX, -0.0, 0.0))
        assertBits(0.0, d(I.DMAX, 0.0, -0.0))
    }

    @Test
    fun `min and max pick the smaller and the larger`() {
        assertBits(-3f, f(I.FMIN, 2f, -3f))
        assertBits(2f, f(I.FMAX, 2f, -3f))
        assertBits(Float.NEGATIVE_INFINITY, f(I.FMIN, Float.NEGATIVE_INFINITY, -Float.MAX_VALUE))
        assertBits(Float.POSITIVE_INFINITY, f(I.FMAX, Float.MAX_VALUE, Float.POSITIVE_INFINITY))
        assertBits(-3.0, d(I.DMIN, -3.0, 2.0))
        assertBits(2.0, d(I.DMAX, -3.0, 2.0))
        assertBits(Double.NEGATIVE_INFINITY, d(I.DMIN, -Double.MAX_VALUE, Double.NEGATIVE_INFINITY))
        assertBits(Double.POSITIVE_INFINITY, d(I.DMAX, Double.POSITIVE_INFINITY, Double.MAX_VALUE))
    }

    // ---- 絶対値・符号反転（要件 6.4） ----

    @Test
    fun `abs and neg change only the sign bit`() {
        assertBits(3f, f(I.FABS, -3f))
        assertBits(3f, f(I.FABS, 3f))
        assertBits(0f, f(I.FABS, -0f))
        assertBits(Float.POSITIVE_INFINITY, f(I.FABS, Float.NEGATIVE_INFINITY))
        assertBits(-3f, f(I.FNEG, 3f))
        assertBits(3f, f(I.FNEG, -3f))
        assertBits(-0f, f(I.FNEG, 0f))
        assertBits(0f, f(I.FNEG, -0f))
        assertBits(Float.NEGATIVE_INFINITY, f(I.FNEG, Float.POSITIVE_INFINITY))
        assertBits(3.0, d(I.DABS, -3.0))
        assertBits(0.0, d(I.DABS, -0.0))
        assertBits(Double.POSITIVE_INFINITY, d(I.DABS, Double.NEGATIVE_INFINITY))
        assertBits(-3.0, d(I.DNEG, 3.0))
        assertBits(-0.0, d(I.DNEG, 0.0))
        assertBits(0.0, d(I.DNEG, -0.0))
        assertBits(Double.POSITIVE_INFINITY, d(I.DNEG, Double.NEGATIVE_INFINITY))
    }

    @Test
    fun `abs and neg of nan change only the sign bit`() {
        val nan = 0x7FC0_0001
        val negativeNan = nan or Int.MIN_VALUE
        assertEquals(negativeNan, ops.int(I.FNEG, ints = intArrayOf(nan)))
        assertEquals(nan, ops.int(I.FNEG, ints = intArrayOf(negativeNan)))
        assertEquals(nan, ops.int(I.FABS, ints = intArrayOf(negativeNan)))
        assertEquals(nan, ops.int(I.FABS, ints = intArrayOf(nan)))
        val dNan = 0x7FF8_0000_0000_0001L
        val dNegativeNan = dNan or Long.MIN_VALUE
        assertEquals(dNegativeNan, ops.long(I.DNEG, longs = longArrayOf(dNan)))
        assertEquals(dNan, ops.long(I.DNEG, longs = longArrayOf(dNegativeNan)))
        assertEquals(dNan, ops.long(I.DABS, longs = longArrayOf(dNegativeNan)))
        assertEquals(dNan, ops.long(I.DABS, longs = longArrayOf(dNan)))
    }

    // ---- 特殊値の判定（要件 6.5） ----

    @Test
    fun `special value checks push 1 or 0 on the int stack`() {
        val floats = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -0f, 1f, Float.MAX_VALUE)
        for (x in floats) {
            assertEquals(if (x.isNaN()) 1 else 0, fIs(I.FISNAN, x), "fisnan $x")
            assertEquals(if (x == Float.POSITIVE_INFINITY) 1 else 0, fIs(I.FISPINF, x), "fispinf $x")
            assertEquals(if (x == Float.NEGATIVE_INFINITY) 1 else 0, fIs(I.FISNINF, x), "fisninf $x")
        }
        assertEquals(1, ops.int(I.FISNAN, ints = intArrayOf(0xFFC0_0001.toInt())))
        val doubles = listOf(
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.0, -0.0, 1.0, Double.MAX_VALUE,
        )
        for (x in doubles) {
            assertEquals(if (x.isNaN()) 1 else 0, dIs(I.DISNAN, x), "disnan $x")
            assertEquals(if (x == Double.POSITIVE_INFINITY) 1 else 0, dIs(I.DISPINF, x), "dispinf $x")
            assertEquals(if (x == Double.NEGATIVE_INFINITY) 1 else 0, dIs(I.DISNINF, x), "disninf $x")
        }
        assertEquals(1, ops.int(I.DISNAN, longs = longArrayOf(0x7FF0_0000_0000_0001L)))
    }

    // ---- 空のスタック（要件 2.6） ----

    @Test
    fun `binary operation with one operand is invalid code`() {
        val kit = BytecodeTestKit()
        kit.function("test(L)") { append(I.DADD, I.RET) }
        val e = kit.runFailing("test(L)") { long(1L) }
        kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "STACK_UNDERFLOW")
        kit.assertDepths()
    }

    // ---- 確保なし（要件 2.8） ----

    @Test
    fun `floating point and compare instructions do not allocate`() {
        // 1 回の呼び出しの中で isub のカウントダウンにより本体を n 回繰り返す（入口の呼び出しの確保を計測に含めないため）
        val kit = BytecodeTestKit(Mcvm.create(maxInstruction = Int.MAX_VALUE))
        kit.function("test(I)") {
            val loop = createAnchor()
            val end = createAnchor()
            placeAnchor(loop)
            append(I.DUP_I, I.SETF)
            append(I.JEL); appendIndex(end)
            // Float: (i + 3) * 2 / 4 の累乗・min・max・abs・neg・比較・判定
            append(I.DUP_I, I.I2F, I.PUSH_1, 3, I.I2F, I.FADD, I.PUSH_1, 2, I.I2F, I.FMUL, I.PUSH_1, 4, I.I2F, I.FDIV)
            append(I.DUP_I, I.PUSH_1, 2, I.I2F, I.FPOW, I.FMIN, I.DUP_I, I.FMAX, I.FABS, I.FNEG, I.DUP_I, I.FSUB)
            append(I.DUP_I, I.PUSH_1, 3, I.FPOWI, I.FMIN)
            append(I.DUP_I, I.FISNAN, I.DROP_I, I.DUP_I, I.FISPINF, I.DROP_I, I.DUP_I, I.FISNINF, I.DROP_I)
            append(I.DUP_I, I.FCMP, I.FG, I.FGE, I.FE, I.FNE, I.FL, I.FLE, I.DROP_I)
            // Double: 同様
            append(I.DUP_I, I.I2D, I.PUSH_1, 3, I.I2D, I.DADD, I.PUSH_1, 2, I.I2D, I.DMUL, I.PUSH_1, 4, I.I2D, I.DDIV)
            append(I.DUP_L, I.PUSH_1, 2, I.I2D, I.DPOW, I.DMIN, I.DUP_L, I.DMAX, I.DABS, I.DNEG, I.DUP_L, I.DSUB)
            append(I.DUP_L, I.PUSH_1, 3, I.DPOWI, I.DMIN)
            append(I.DUP_L, I.DISNAN, I.DROP_I, I.DUP_L, I.DISPINF, I.DROP_I, I.DUP_L, I.DISNINF, I.DROP_I)
            append(I.DUP_L, I.DCMP, I.DROP_I)
            // 整数の比較
            append(I.DUP_I, I.DUP_I, I.ICMP, I.DROP_I, I.DUP_I, I.I2L, I.DUP_L, I.LCMP, I.DROP_I)
            append(I.PUSH_1, 1, I.ISUB)
            append(I.JMP); appendIndex(loop)
            placeAnchor(end)
            append(I.DROP_I, I.RET)
        }
        kit.confirm()
        val vm = kit.vm
        val bytes = AllocationMeter.allocatedBytes(iterations = 1, warmup = 20) {
            vm.pushInt(100_000)
            kit.testClass("test(I)")
        }
        kit.assertDepths()
        assertTrue(bytes <= 4096, "allocated $bytes bytes")
    }
}
