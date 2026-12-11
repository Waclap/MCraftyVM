// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.AllocationMeter
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * Int / Long の算術・ビット演算・シフト・min / max・累乗（要件 5.1–5.9）と、`b 演算 a` のオペランド順（要件 2.5）。
 */
class IntegerArithmeticTest {
    private val intBinary = listOf(
        I.IADD, I.ISUB, I.IMUL, I.IDIV, I.IPOW, I.IMIN, I.IMAX, I.IREM, I.IAND, I.IOR, I.IXOR, I.ISHL, I.ISHR,
    )
    private val longBinary = listOf(
        I.LADD, I.LSUB, I.LMUL, I.LDIV, I.LPOW, I.LMIN, I.LMAX, I.LREM, I.LAND, I.LOR, I.LXOR,
    )
    private val ops = NumericOpKit(
        intBinary.associateWith { 2 to 0 } +
            listOf(I.IABS, I.INEG, I.IINV).associateWith { 1 to 0 } +
            longBinary.associateWith { 0 to 2 } +
            listOf(I.LABS, I.LNEG, I.LINV).associateWith { 0 to 1 } +
            listOf(I.LSHL, I.LSHR).associateWith { 1 to 1 },
    )

    /** `b op a`（b を先に積む）。 */
    private fun i(op: Int, b: Int, a: Int) = ops.int(op, ints = intArrayOf(b, a))
    private fun i(op: Int, a: Int) = ops.int(op, ints = intArrayOf(a))
    private fun l(op: Int, b: Long, a: Long) = ops.long(op, longs = longArrayOf(b, a))
    private fun l(op: Int, a: Long) = ops.long(op, longs = longArrayOf(a))
    private fun shift(op: Int, b: Long, a: Int) = ops.long(op, ints = intArrayOf(a), longs = longArrayOf(b))

    // ---- オペランドの順（要件 2.5） ----

    @Test
    fun `binary operations compute b op a with a popped first`() {
        assertEquals(7, i(I.ISUB, 10, 3))
        assertEquals(3, i(I.IDIV, 10, 3))
        assertEquals(1, i(I.IREM, 10, 3))
        assertEquals(1000, i(I.IPOW, 10, 3))
        assertEquals(40, i(I.ISHL, 10, 2))
        assertEquals(2, i(I.ISHR, 10, 2))
        assertEquals(7L, l(I.LSUB, 10L, 3L))
        assertEquals(3L, l(I.LDIV, 10L, 3L))
        assertEquals(1L, l(I.LREM, 10L, 3L))
        assertEquals(1000L, l(I.LPOW, 10L, 3L))
        assertEquals(40L, shift(I.LSHL, 10L, 2))
        assertEquals(2L, shift(I.LSHR, 10L, 2))
    }

    // ---- 加減乗算・符号反転・絶対値（要件 5.1） ----

    @Test
    fun `int arithmetic wraps around`() {
        assertEquals(5, i(I.IADD, 2, 3))
        assertEquals(Int.MIN_VALUE, i(I.IADD, Int.MAX_VALUE, 1))
        assertEquals(Int.MAX_VALUE, i(I.ISUB, Int.MIN_VALUE, 1))
        assertEquals(-6, i(I.IMUL, 2, -3))
        assertEquals(-2, i(I.IMUL, Int.MAX_VALUE, 2))
        assertEquals(Int.MIN_VALUE, i(I.IMUL, Int.MIN_VALUE, -1))
        assertEquals(-5, i(I.INEG, 5))
        assertEquals(Int.MIN_VALUE, i(I.INEG, Int.MIN_VALUE))
        assertEquals(5, i(I.IABS, -5))
        assertEquals(5, i(I.IABS, 5))
        assertEquals(Int.MIN_VALUE, i(I.IABS, Int.MIN_VALUE))
    }

    @Test
    fun `long arithmetic wraps around`() {
        assertEquals(5L, l(I.LADD, 2L, 3L))
        assertEquals(Long.MIN_VALUE, l(I.LADD, Long.MAX_VALUE, 1L))
        assertEquals(Long.MAX_VALUE, l(I.LSUB, Long.MIN_VALUE, 1L))
        assertEquals(-6L, l(I.LMUL, 2L, -3L))
        assertEquals(-2L, l(I.LMUL, Long.MAX_VALUE, 2L))
        assertEquals(-5L, l(I.LNEG, 5L))
        assertEquals(Long.MIN_VALUE, l(I.LNEG, Long.MIN_VALUE))
        assertEquals(5L, l(I.LABS, -5L))
        assertEquals(Long.MIN_VALUE, l(I.LABS, Long.MIN_VALUE))
    }

    // ---- 除算・剰余（要件 5.2, 5.3） ----

    @Test
    fun `division truncates toward zero and remainder has the dividend sign`() {
        assertEquals(-3, i(I.IDIV, -7, 2))
        assertEquals(-3, i(I.IDIV, 7, -2))
        assertEquals(3, i(I.IDIV, -7, -2))
        assertEquals(1, i(I.IREM, 7, -2))
        assertEquals(-1, i(I.IREM, -7, 2))
        assertEquals(-1, i(I.IREM, -7, -2))
        assertEquals(-3L, l(I.LDIV, -7L, 2L))
        assertEquals(3L, l(I.LDIV, -7L, -2L))
        assertEquals(1L, l(I.LREM, 7L, -2L))
        assertEquals(-1L, l(I.LREM, -7L, 2L))
    }

    @Test
    fun `min divided by minus one is min and the remainder is zero`() {
        assertEquals(Int.MIN_VALUE, i(I.IDIV, Int.MIN_VALUE, -1))
        assertEquals(0, i(I.IREM, Int.MIN_VALUE, -1))
        assertEquals(Long.MIN_VALUE, l(I.LDIV, Long.MIN_VALUE, -1L))
        assertEquals(0L, l(I.LREM, Long.MIN_VALUE, -1L))
    }

    @Test
    fun `division by zero is an arithmetic exception`() {
        for (op in listOf(I.IDIV, I.IREM)) {
            for (b in listOf(0, 1, Int.MIN_VALUE)) {
                ops.assertFails(op, BuiltinExceptionKind.ARITHMETIC, ints = intArrayOf(b, 0), parts = arrayOf("zero"))
            }
        }
        for (op in listOf(I.LDIV, I.LREM)) {
            for (b in listOf(0L, 1L, Long.MIN_VALUE)) {
                ops.assertFails(op, BuiltinExceptionKind.ARITHMETIC, longs = longArrayOf(b, 0L), parts = arrayOf("zero"))
            }
        }
    }

    // ---- min / max（要件 5.4） ----

    @Test
    fun `min and max pick the smaller and the larger`() {
        assertEquals(-3, i(I.IMIN, 2, -3))
        assertEquals(-3, i(I.IMIN, -3, 2))
        assertEquals(2, i(I.IMAX, 2, -3))
        assertEquals(Int.MIN_VALUE, i(I.IMIN, Int.MIN_VALUE, Int.MAX_VALUE))
        assertEquals(Int.MAX_VALUE, i(I.IMAX, Int.MIN_VALUE, Int.MAX_VALUE))
        assertEquals(-3L, l(I.LMIN, 2L, -3L))
        assertEquals(2L, l(I.LMAX, -3L, 2L))
        assertEquals(Long.MIN_VALUE, l(I.LMIN, Long.MAX_VALUE, Long.MIN_VALUE))
        assertEquals(Long.MAX_VALUE, l(I.LMAX, Long.MAX_VALUE, Long.MIN_VALUE))
    }

    // ---- ビット演算（要件 5.5） ----

    @Test
    fun `bitwise operations`() {
        assertEquals(0b1000, i(I.IAND, 0b1100, 0b1010))
        assertEquals(0b1110, i(I.IOR, 0b1100, 0b1010))
        assertEquals(0b0110, i(I.IXOR, 0b1100, 0b1010))
        assertEquals(-1, i(I.IINV, 0))
        assertEquals(Int.MIN_VALUE, i(I.IINV, Int.MAX_VALUE))
        assertEquals(0x0F00_0000_0000_0000L, l(I.LAND, 0x0FF0_0000_0000_0000L, 0x0F0F_0000_0000_0000L))
        assertEquals(0x0FFF_0000_0000_0001L, l(I.LOR, 0x0FF0_0000_0000_0000L, 0x0F0F_0000_0000_0001L))
        assertEquals(0x00FF_0000_0000_0000L, l(I.LXOR, 0x0FF0_0000_0000_0000L, 0x0F0F_0000_0000_0000L))
        assertEquals(-1L, l(I.LINV, 0L))
        assertEquals(Long.MIN_VALUE, l(I.LINV, Long.MAX_VALUE))
    }

    // ---- シフト（要件 5.6） ----

    @Test
    fun `int shifts use the low 5 bits of the amount`() {
        assertEquals(1, i(I.ISHL, 1, 32))
        assertEquals(Int.MIN_VALUE, i(I.ISHL, 1, -1))
        assertEquals(2, i(I.ISHL, 1, 33))
        assertEquals(Int.MIN_VALUE, i(I.ISHL, 1, 31))
        assertEquals(-8, i(I.ISHR, -8, 32))
        assertEquals(-1, i(I.ISHR, -8, -1))
        assertEquals(-4, i(I.ISHR, -8, 1))
        assertEquals(0, i(I.ISHR, Int.MAX_VALUE, 31))
        assertEquals(-1, i(I.ISHR, Int.MIN_VALUE, 31))
    }

    @Test
    fun `long shifts take the amount from the int stack and use the low 6 bits`() {
        assertEquals(1L shl 32, shift(I.LSHL, 1L, 32))
        assertEquals(1L, shift(I.LSHL, 1L, 64))
        assertEquals(Long.MIN_VALUE, shift(I.LSHL, 1L, -1))
        assertEquals(Long.MIN_VALUE, shift(I.LSHL, 1L, 63))
        assertEquals(-8L, shift(I.LSHR, -8L, 64))
        assertEquals(-1L, shift(I.LSHR, -8L, -1))
        assertEquals(-4L, shift(I.LSHR, -8L, 1))
        assertEquals(1L, shift(I.LSHR, 1L shl 32, 32))
        assertEquals(-1L, shift(I.LSHR, Long.MIN_VALUE, 63))
    }

    // ---- 累乗（要件 5.7–5.9） ----

    @Test
    fun `pow with a non negative exponent wraps around`() {
        assertEquals(1, i(I.IPOW, 0, 0))
        assertEquals(1, i(I.IPOW, 7, 0))
        assertEquals(1, i(I.IPOW, Int.MIN_VALUE, 0))
        assertEquals(0, i(I.IPOW, 0, 5))
        assertEquals(7, i(I.IPOW, 7, 1))
        assertEquals(1 shl 30, i(I.IPOW, 2, 30))
        assertEquals(Int.MIN_VALUE, i(I.IPOW, 2, 31))
        assertEquals(0, i(I.IPOW, 2, 32))
        assertEquals(-27, i(I.IPOW, -3, 3))
        assertEquals(81, i(I.IPOW, -3, 4))
        assertEquals(wrappedIntPow(3, 100), i(I.IPOW, 3, 100))
        assertEquals(1, i(I.IPOW, 1, Int.MAX_VALUE))
        assertEquals(-1, i(I.IPOW, -1, Int.MAX_VALUE))
        assertEquals(1L, l(I.LPOW, 0L, 0L))
        assertEquals(Long.MIN_VALUE, l(I.LPOW, 2L, 63L))
        assertEquals(0L, l(I.LPOW, 2L, 64L))
        assertEquals(1L shl 31, l(I.LPOW, 2L, 31L))
        assertEquals(wrappedLongPow(3L, 100L), l(I.LPOW, 3L, 100L))
        assertEquals(-1L, l(I.LPOW, -1L, Long.MAX_VALUE))
    }

    @Test
    fun `pow with a negative exponent follows the four branches`() {
        // b == 1
        assertEquals(1, i(I.IPOW, 1, -1))
        assertEquals(1, i(I.IPOW, 1, Int.MIN_VALUE))
        assertEquals(1L, l(I.LPOW, 1L, -7L))
        // b == -1: 偶数で 1・奇数で -1
        assertEquals(1, i(I.IPOW, -1, -2))
        assertEquals(-1, i(I.IPOW, -1, -3))
        assertEquals(1, i(I.IPOW, -1, Int.MIN_VALUE))
        assertEquals(1L, l(I.LPOW, -1L, Long.MIN_VALUE))
        assertEquals(-1L, l(I.LPOW, -1L, -1L))
        // その他の 0 でない b
        assertEquals(0, i(I.IPOW, 2, -1))
        assertEquals(0, i(I.IPOW, -2, -1))
        assertEquals(0, i(I.IPOW, Int.MIN_VALUE, -1))
        assertEquals(0L, l(I.LPOW, 2L, -1L))
        assertEquals(0L, l(I.LPOW, Long.MAX_VALUE, Long.MIN_VALUE))
    }

    @Test
    fun `zero to a negative power is an arithmetic exception`() {
        for (a in listOf(-1, -2, Int.MIN_VALUE)) {
            ops.assertFails(I.IPOW, BuiltinExceptionKind.ARITHMETIC, ints = intArrayOf(0, a))
        }
        for (a in listOf(-1L, Long.MIN_VALUE)) {
            ops.assertFails(I.LPOW, BuiltinExceptionKind.ARITHMETIC, longs = longArrayOf(0L, a))
        }
    }

    @Test
    fun `pow functions match the instructions`() {
        assertEquals(1, intPow(0, 0))
        assertEquals(Int.MIN_VALUE, intPow(2, 31))
        assertEquals(-1, intPow(-1, -3))
        assertEquals(0, intPow(5, -1))
        assertEquals(Long.MIN_VALUE, longPow(2L, 63L))
        assertEquals(1L, longPow(-1L, -2L))
    }

    // ---- 空のスタック（要件 2.6） ----

    @Test
    fun `binary operation with one operand is invalid code`() {
        val kit = BytecodeTestKit()
        kit.function("test(I)") { append(I.IADD, I.RET) }
        val e = kit.runFailing("test(I)") { int(1) }
        kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "STACK_UNDERFLOW")
        kit.assertDepths()
    }

    // ---- 確保なし（要件 2.8） ----

    @Test
    fun `integer and conversion instructions do not allocate`() {
        // 1 回の呼び出しの中で isub のカウントダウンにより本体を n 回繰り返す（入口の呼び出しの確保を計測に含めないため）
        val kit = BytecodeTestKit(Mcvm.create(maxInstruction = Int.MAX_VALUE))
        kit.function("test(I)") {
            val loop = createAnchor()
            val end = createAnchor()
            placeAnchor(loop)
            append(I.DUP_I, I.SETF)
            append(I.JEL); appendIndex(end)
            append(I.PUSH_1, 3, I.PUSH_1, 4, I.IADD, I.DUP_I, I.IMUL, I.PUSH_1, 3, I.IDIV, I.PUSH_1, 2, I.IPOW)
            append(I.I2L, I.DUP_L, I.LADD, I.DUP_L, I.LMUL, I.PUSH_1, 5, I.LSHR, I.L2I, I.I2F, I.F2D, I.D2I, I.DROP_I)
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

    private fun wrappedIntPow(b: Int, a: Int): Int {
        var r = 1
        repeat(a) { r *= b }
        return r
    }

    private fun wrappedLongPow(b: Long, a: Long): Long {
        var r = 1L
        repeat(a.toInt()) { r *= b }
        return r
    }
}
