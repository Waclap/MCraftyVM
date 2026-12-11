// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 20 個の型変換命令（要件 4.1–4.6）。Float は Int スタック、Double は Long スタック上のビット列として渡す（要件 4.6）。
 */
class ConversionInstructionTest {
    private val ops = NumericOpKit(
        listOf(I.Z2I, I.C2I, I.B2I, I.S2I, I.I2Z, I.I2C, I.I2B, I.I2S, I.I2L, I.I2F, I.I2D, I.F2I, I.F2L, I.F2D)
            .associateWith { 1 to 0 } +
            listOf(I.L2I, I.L2F, I.L2D, I.D2I, I.D2L, I.D2F).associateWith { 0 to 1 },
    )

    private fun int(op: Int, value: Int) = ops.int(op, ints = intArrayOf(value))
    private fun long(op: Int, value: Int) = ops.long(op, ints = intArrayOf(value))
    private fun intOfLong(op: Int, value: Long) = ops.int(op, longs = longArrayOf(value))
    private fun longOfLong(op: Int, value: Long) = ops.long(op, longs = longArrayOf(value))

    private fun f2(op: Int, value: Float) = int(op, value.toBits())
    private fun f2l(op: Int, value: Float) = long(op, value.toBits())
    private fun d2(op: Int, value: Double) = intOfLong(op, value.toBits())
    private fun d2l(op: Int, value: Double) = longOfLong(op, value.toBits())

    private val intSamples = listOf(0, 1, -1, 0x7F, 0x80, 0xFF, 0x100, 0x7FFF, 0x8000, 0xFFFF, 0x10000, 0x12345678,
        Int.MAX_VALUE, Int.MIN_VALUE, -0x80, -0x81, -0x8000, -0x8001)

    // ---- z2i / c2i / b2i / s2i（要件 4.1） ----

    @Test
    fun `widening to int leaves the value unchanged`() {
        for (op in listOf(I.Z2I, I.C2I, I.B2I, I.S2I)) {
            for (v in intSamples) assertEquals(v, int(op, v), "${McvmInstructionSet.nameOf(op)} $v")
        }
    }

    // ---- i2z / i2c / i2b / i2s（要件 4.2） ----

    @Test
    fun `i2z takes the lowest bit`() {
        assertEquals(0, int(I.I2Z, 0))
        assertEquals(1, int(I.I2Z, 1))
        assertEquals(0, int(I.I2Z, 2))
        assertEquals(1, int(I.I2Z, 3))
        assertEquals(1, int(I.I2Z, -1))
        assertEquals(0, int(I.I2Z, Int.MIN_VALUE))
        assertEquals(1, int(I.I2Z, Int.MAX_VALUE))
    }

    @Test
    fun `i2c takes the low 16 bits unsigned`() {
        assertEquals(0xFFFF, int(I.I2C, -1))
        assertEquals(0x8000, int(I.I2C, 0x8000))
        assertEquals(0, int(I.I2C, 0x10000))
        assertEquals(0x5678, int(I.I2C, 0x12345678))
        assertEquals(0, int(I.I2C, Int.MIN_VALUE))
        assertEquals(0x41, int(I.I2C, 0x41))
    }

    @Test
    fun `i2b takes the low 8 bits sign extended`() {
        assertEquals(-128, int(I.I2B, 0x80))
        assertEquals(127, int(I.I2B, 0x7F))
        assertEquals(-1, int(I.I2B, 0xFF))
        assertEquals(0, int(I.I2B, 0x100))
        assertEquals(0x78, int(I.I2B, 0x12345678))
        assertEquals(127, int(I.I2B, -0x81))
    }

    @Test
    fun `i2s takes the low 16 bits sign extended`() {
        assertEquals(-32768, int(I.I2S, 0x8000))
        assertEquals(32767, int(I.I2S, 0x7FFF))
        assertEquals(-1, int(I.I2S, 0xFFFF))
        assertEquals(0, int(I.I2S, 0x10000))
        assertEquals(0x5678, int(I.I2S, 0x12345678))
        assertEquals(32767, int(I.I2S, -0x8001))
    }

    // ---- l2i / i2l（要件 4.3） ----

    @Test
    fun `l2i takes the low 32 bits`() {
        assertEquals(-1, intOfLong(I.L2I, Long.MAX_VALUE))
        assertEquals(0, intOfLong(I.L2I, Long.MIN_VALUE))
        assertEquals(Int.MIN_VALUE, intOfLong(I.L2I, Int.MAX_VALUE.toLong() + 1))
        assertEquals(0x9ABCDEF0.toInt(), intOfLong(I.L2I, 0x123456789ABCDEF0L))
        assertEquals(-5, intOfLong(I.L2I, -5L))
    }

    @Test
    fun `i2l sign extends`() {
        assertEquals(-1L, long(I.I2L, -1))
        assertEquals(Int.MIN_VALUE.toLong(), long(I.I2L, Int.MIN_VALUE))
        assertEquals(Int.MAX_VALUE.toLong(), long(I.I2L, Int.MAX_VALUE))
        assertEquals(0L, long(I.I2L, 0))
    }

    // ---- i2f / i2d / l2f / l2d / f2d / d2f（要件 4.4） ----

    @Test
    fun `int and long to floating point round to nearest`() {
        assertEquals(1.0f.toBits(), int(I.I2F, 1))
        assertEquals((-3.0f).toBits(), int(I.I2F, -3))
        // 2^24 + 1 は Float で表せず、最近接偶数丸めで 2^24 になる
        assertEquals(16_777_216.0f.toBits(), int(I.I2F, 16_777_217))
        assertEquals(16_777_220.0f.toBits(), int(I.I2F, 16_777_219))
        assertEquals(2.14748365E9f.toBits(), int(I.I2F, Int.MAX_VALUE))
        assertEquals(Int.MIN_VALUE.toDouble().toBits(), long(I.I2D, Int.MIN_VALUE))
        assertEquals(Int.MAX_VALUE.toDouble().toBits(), long(I.I2D, Int.MAX_VALUE))
        assertEquals(9.223372E18f.toBits(), intOfLong(I.L2F, Long.MAX_VALUE))
        assertEquals((-9.223372E18f).toBits(), intOfLong(I.L2F, Long.MIN_VALUE))
        assertEquals(9.223372036854775807E18.toBits(), longOfLong(I.L2D, Long.MAX_VALUE))
        // 2^53 + 1 は Double で表せず 2^53 になる
        assertEquals(9_007_199_254_740_992.0.toBits(), longOfLong(I.L2D, 9_007_199_254_740_993L))
        assertEquals(0.0.toBits(), longOfLong(I.L2D, 0L))
    }

    @Test
    fun `f2d widens exactly and keeps special values`() {
        assertEquals(0.1f.toDouble().toBits(), f2l(I.F2D, 0.1f))
        assertEquals((-0.0).toBits(), f2l(I.F2D, -0.0f))
        assertEquals(Double.POSITIVE_INFINITY.toBits(), f2l(I.F2D, Float.POSITIVE_INFINITY))
        assertEquals(Double.NEGATIVE_INFINITY.toBits(), f2l(I.F2D, Float.NEGATIVE_INFINITY))
        assertTrue(Double.fromBits(f2l(I.F2D, Float.NaN)).isNaN())
        assertEquals(Float.MIN_VALUE.toDouble().toBits(), f2l(I.F2D, Float.MIN_VALUE))
    }

    @Test
    fun `d2f rounds to nearest and overflows to infinity`() {
        assertEquals(0.1f.toBits(), d2(I.D2F, 0.1))
        assertEquals(Float.POSITIVE_INFINITY.toBits(), d2(I.D2F, 1e300))
        assertEquals(Float.NEGATIVE_INFINITY.toBits(), d2(I.D2F, -1e300))
        assertEquals(0.0f.toBits(), d2(I.D2F, 1e-300))
        assertEquals((-0.0f).toBits(), d2(I.D2F, -1e-300))
        assertTrue(Float.fromBits(d2(I.D2F, Double.NaN)).isNaN())
        assertEquals(Float.POSITIVE_INFINITY.toBits(), d2(I.D2F, Double.POSITIVE_INFINITY))
    }

    // ---- f2i / f2l / d2i / d2l（要件 4.5） ----

    @Test
    fun `float to integer truncates toward zero`() {
        assertEquals(1, f2(I.F2I, 1.9f))
        assertEquals(-1, f2(I.F2I, -1.9f))
        assertEquals(0, f2(I.F2I, -0.5f))
        assertEquals(123L, f2l(I.F2L, 123.75f))
        assertEquals(-123L, f2l(I.F2L, -123.75f))
        assertEquals(2, d2(I.D2I, 2.999))
        assertEquals(-2, d2(I.D2I, -2.999))
        assertEquals(10_000_000_000L, d2l(I.D2L, 10_000_000_000.5))
        assertEquals(-10_000_000_000L, d2l(I.D2L, -10_000_000_000.5))
    }

    @Test
    fun `nan converts to zero`() {
        assertEquals(0, f2(I.F2I, Float.NaN))
        assertEquals(0L, f2l(I.F2L, Float.NaN))
        assertEquals(0, d2(I.D2I, Double.NaN))
        assertEquals(0L, d2l(I.D2L, Double.NaN))
    }

    @Test
    fun `out of range values saturate`() {
        assertEquals(Int.MAX_VALUE, f2(I.F2I, 1e10f))
        assertEquals(Int.MIN_VALUE, f2(I.F2I, -1e10f))
        assertEquals(Int.MAX_VALUE, f2(I.F2I, Float.POSITIVE_INFINITY))
        assertEquals(Long.MAX_VALUE, f2l(I.F2L, 1e30f))
        assertEquals(Long.MIN_VALUE, f2l(I.F2L, Float.NEGATIVE_INFINITY))
        assertEquals(Int.MAX_VALUE, d2(I.D2I, 1e10))
        assertEquals(Int.MIN_VALUE, d2(I.D2I, Double.NEGATIVE_INFINITY))
        assertEquals(Long.MAX_VALUE, d2l(I.D2L, Double.POSITIVE_INFINITY))
        assertEquals(Long.MIN_VALUE, d2l(I.D2L, Double.NEGATIVE_INFINITY))
        assertEquals(Long.MIN_VALUE, d2l(I.D2L, -1e300))
    }

    // ---- 空のスタック（要件 2.6） ----

    @Test
    fun `conversion without an operand is invalid code`() {
        val kit = BytecodeTestKit()
        kit.function { append(I.I2L, I.RET) }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "STACK_UNDERFLOW")
        assertEquals(0, e.originPc)
        kit.assertDepths()
    }
}
