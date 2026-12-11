// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 比較と判定の命令（要件 7.1–7.4）、フラグと分岐の命令（要件 7.5–7.8, 2.4）、
 * 型付きの比較分岐（`jeq`〜`jle`）と変数の増減（`inc` / `dec`）。
 */
class CompareBranchTest {
    private val kit = BytecodeTestKit()
    private val vm = kit.vm
    private val judgments = listOf(I.FG, I.FGE, I.FE, I.FNE, I.FL, I.FLE)
    private val cmp = NumericOpKit(
        mapOf(I.ICMP to (2 to 0), I.FCMP to (2 to 0), I.LCMP to (0 to 2), I.DCMP to (0 to 2)) +
            judgments.associateWith { 1 to 0 },
    )

    /** `b` と `a` を比較した結果（b を先に積む）。 */
    private fun icmp(b: Int, a: Int) = cmp.int(I.ICMP, ints = intArrayOf(b, a))
    private fun lcmp(b: Long, a: Long) = cmp.int(I.LCMP, longs = longArrayOf(b, a))
    private fun fcmp(b: Float, a: Float) = cmp.int(I.FCMP, ints = intArrayOf(b.toBits(), a.toBits()))
    private fun dcmp(b: Double, a: Double) = cmp.int(I.DCMP, longs = longArrayOf(b.toBits(), a.toBits()))

    // ---- icmp / lcmp（要件 7.1） ----

    @Test
    fun `icmp and lcmp push -1 0 or 1 comparing b with a`() {
        assertEquals(-1, icmp(1, 2))
        assertEquals(0, icmp(2, 2))
        assertEquals(1, icmp(3, 2))
        assertEquals(-1, icmp(Int.MIN_VALUE, Int.MAX_VALUE))
        assertEquals(1, icmp(Int.MAX_VALUE, Int.MIN_VALUE))
        assertEquals(1, icmp(0, -1))
        assertEquals(-1, lcmp(1L, 2L))
        assertEquals(0, lcmp(2L, 2L))
        assertEquals(1, lcmp(3L, 2L))
        assertEquals(-1, lcmp(Long.MIN_VALUE, Long.MAX_VALUE))
        assertEquals(1, lcmp(Long.MAX_VALUE, Long.MIN_VALUE))
    }

    // ---- fcmp / dcmp（要件 7.2, 7.3） ----

    @Test
    fun `fcmp and dcmp push unordered when either value is nan`() {
        assertEquals(Int.MIN_VALUE, UNORDERED)
        assertEquals(UNORDERED, fcmp(Float.NaN, 1f))
        assertEquals(UNORDERED, fcmp(1f, Float.NaN))
        assertEquals(UNORDERED, fcmp(Float.NaN, Float.NaN))
        assertEquals(UNORDERED, fcmp(Float.POSITIVE_INFINITY, Float.NaN))
        assertEquals(UNORDERED, dcmp(Double.NaN, 1.0))
        assertEquals(UNORDERED, dcmp(1.0, Double.NaN))
        assertEquals(UNORDERED, dcmp(Double.NaN, Double.NaN))
        assertEquals(UNORDERED, dcmp(Double.NEGATIVE_INFINITY, Double.NaN))
    }

    @Test
    fun `fcmp and dcmp compare numerically with negative zero equal to zero`() {
        assertEquals(-1, fcmp(1f, 2f))
        assertEquals(0, fcmp(2f, 2f))
        assertEquals(1, fcmp(3f, 2f))
        assertEquals(0, fcmp(-0f, 0f))
        assertEquals(0, fcmp(0f, -0f))
        assertEquals(-1, fcmp(Float.NEGATIVE_INFINITY, -Float.MAX_VALUE))
        assertEquals(1, fcmp(Float.POSITIVE_INFINITY, Float.MAX_VALUE))
        assertEquals(0, fcmp(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY))
        assertEquals(-1, dcmp(1.0, 2.0))
        assertEquals(0, dcmp(2.0, 2.0))
        assertEquals(1, dcmp(3.0, 2.0))
        assertEquals(0, dcmp(-0.0, 0.0))
        assertEquals(0, dcmp(0.0, -0.0))
        assertEquals(-1, dcmp(Double.NEGATIVE_INFINITY, -Double.MAX_VALUE))
        assertEquals(1, dcmp(Double.POSITIVE_INFINITY, Double.MAX_VALUE))
        assertEquals(1, dcmp(Double.MIN_VALUE, 0.0))
    }

    // ---- fg 〜 fle（要件 7.4） ----

    @Test
    fun `judgment instructions over every comparison result`() {
        // 比較結果 → [fg, fge, fe, fne, fl, fle]
        val expected = mapOf(
            UNORDERED to listOf(0, 0, 0, 1, 0, 0),
            -1 to listOf(0, 0, 0, 1, 1, 1),
            0 to listOf(0, 1, 1, 0, 0, 1),
            1 to listOf(1, 1, 0, 1, 0, 0),
        )
        for ((result, values) in expected) {
            for ((op, value) in judgments.zip(values)) {
                assertEquals(value, cmp.int(op, ints = intArrayOf(result)), "${McvmInstructionSet.nameOf(op)} $result")
            }
        }
    }

    @Test
    fun `fcmp followed by a judgment instruction`() {
        val kit = BytecodeTestKit()
        for (op in judgments) {
            kit.function("${McvmInstructionSet.nameOf(op)}(I;I)") { append(I.FCMP, op, I.RET) }
        }
        kit.confirm()
        fun judge(op: Int, b: Float, a: Float): Int {
            kit.run("${McvmInstructionSet.nameOf(op)}(I;I)") { int(b.toBits(), a.toBits()) }
            val result = kit.popInts()
            kit.assertDepths()
            return result.single()
        }
        // NaN との比較は fne だけが真
        for (op in judgments) {
            assertEquals(if (op == I.FNE) 1 else 0, judge(op, Float.NaN, 1f), McvmInstructionSet.nameOf(op))
        }
        assertEquals(1, judge(I.FE, -0f, 0f))
        assertEquals(1, judge(I.FL, 1f, 2f))
        assertEquals(0, judge(I.FL, 2f, 1f))
    }

    @Test
    fun `compare with a single operand is invalid code`() {
        for (op in listOf(I.ICMP, I.FCMP)) {
            val kit = BytecodeTestKit()
            kit.function("test(I)") { append(op, I.RET) }
            val e = kit.runFailing("test(I)") { int(1) }
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "STACK_UNDERFLOW")
            kit.assertDepths()
        }
    }

    // ---- setf（要件 7.5, 7.8） ----

    @Test
    fun `flag is false when the vm is created`() {
        assertFalse(vm.flag)
    }

    @Test
    fun `setf sets the flag from a popped int`() {
        kit.function("test(I)") { append(I.SETF, I.RET) }
        for ((value, expected) in listOf(0 to false, 1 to true, -1 to true, Int.MIN_VALUE to true, 0 to false)) {
            kit.run("test(I)") { int(value) }
            assertEquals(expected, vm.flag, "setf $value")
            kit.assertDepths()
        }
    }

    @Test
    fun `setf on an empty int stack is invalid code`() {
        val fn = kit.function { append(I.SETF, I.RET) }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE)
        assertSame(fn, e.originFunction)
        assertEquals(0, e.originPc)
    }

    // ---- jmp（要件 7.6） ----

    @Test
    fun `jmp moves to the anchor position and skips code`() {
        kit.function {
            val skip = createAnchor()
            append(I.JMP); appendIndex(skip)
            append(I.PUSH_1, 9)
            placeAnchor(skip)
            append(I.PUSH_1, 7)
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(7), kit.popInts())
    }

    @Test
    fun `jmp can jump backwards`() {
        // 0: jmp forward / 2: push_1 2 / 4: ret / 5: push_1 1 / 7: jmp back
        kit.function {
            val forward = createAnchor()
            val back = createAnchor()
            append(I.JMP); appendIndex(forward)
            placeAnchor(back)
            append(I.PUSH_1, 2)
            append(I.RET)
            placeAnchor(forward)
            append(I.PUSH_1, 1)
            append(I.JMP); appendIndex(back)
        }
        kit.run()
        assertEquals(listOf(1, 2), kit.popInts())
    }

    @Test
    fun `jmp reads a two byte anchor index`() {
        kit.function {
            repeat(0x80) { addAnchor(0) }
            val target = createAnchor()
            append(I.JMP); appendIndex(target)
            append(I.PUSH_1, 9)
            placeAnchor(target)
            append(I.PUSH_1, 7)
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(7), kit.popInts())
    }

    // ---- jif / jel（要件 7.7） ----

    @Test
    fun `jif jumps only when the flag is true`() {
        kit.function("test(I)") {
            val skip = createAnchor()
            append(I.SETF)
            append(I.JIF); appendIndex(skip)
            append(I.PUSH_1, 9)
            placeAnchor(skip)
            append(I.RET)
        }
        kit.run("test(I)") { int(1) }
        assertEquals(emptyList(), kit.popInts())
        kit.run("test(I)") { int(0) }
        assertEquals(listOf(9), kit.popInts())
    }

    @Test
    fun `jel jumps only when the flag is false`() {
        kit.function("test(I)") {
            val skip = createAnchor()
            append(I.SETF)
            append(I.JEL); appendIndex(skip)
            append(I.PUSH_1, 9)
            placeAnchor(skip)
            append(I.RET)
        }
        kit.run("test(I)") { int(0) }
        assertEquals(emptyList(), kit.popInts())
        kit.run("test(I)") { int(5) }
        assertEquals(listOf(9), kit.popInts())
    }

    @Test
    fun `branches do not change the flag`() {
        kit.function("test(I)") {
            val a = createAnchor()
            val b = createAnchor()
            val c = createAnchor()
            append(I.SETF)
            append(I.JMP); appendIndex(a)
            placeAnchor(a)
            append(I.JIF); appendIndex(b)
            placeAnchor(b)
            append(I.JEL); appendIndex(c)
            placeAnchor(c)
            append(I.RET)
        }
        kit.run("test(I)") { int(3) }
        assertTrue(vm.flag)
        kit.run("test(I)") { int(0) }
        assertFalse(vm.flag)
    }

    @Test
    fun `flag is shared by the whole vm and kept across returns`() {
        kit.function("set(I)") { append(I.SETF, I.RET) }
        kit.function {
            val skip = createAnchor()
            append(I.JIF); appendIndex(skip)
            append(I.PUSH_1, 9)
            placeAnchor(skip)
            append(I.RET)
        }
        kit.run("set(I)") { int(1) }
        kit.run()
        assertEquals(emptyList(), kit.popInts())
        kit.run("set(I)") { int(0) }
        kit.run()
        assertEquals(listOf(9), kit.popInts())
    }

    @Test
    fun `countdown loop with jif repeats until a zero is popped`() {
        // loop: long 0（1 回の繰り返しで Long を 1 個積む）; setf; jif loop; ret
        kit.function("test(I;I;I;I;I;I)") {
            addLongPool(42L)
            val loop = createAnchor()
            placeAnchor(loop)
            append(I.LONG); appendIndex(0)
            append(I.SETF)
            append(I.JIF); appendIndex(loop)
            append(I.RET)
        }
        kit.run("test(I;I;I;I;I;I)") { int(0, 1, 2, 3, 4, 5) }
        kit.assertDepths(long = 6)
        assertFalse(vm.flag)
    }

    @Test
    fun `countdown loop with jel and jmp exits on zero`() {
        // loop: setf; jel end; long 0; jmp loop; end: ret（0 が出るまでの値の数だけ Long を積む）
        kit.function("test(I;I;I;I)") {
            addLongPool(1L)
            val loop = createAnchor()
            val end = createAnchor()
            placeAnchor(loop)
            append(I.SETF)
            append(I.JEL); appendIndex(end)
            append(I.LONG); appendIndex(0)
            append(I.JMP); appendIndex(loop)
            placeAnchor(end)
            append(I.RET)
        }
        kit.run("test(I;I;I;I)") { int(0, 7, 8, 9) }
        kit.assertDepths(long = 3)
        assertEquals(listOf(1L, 1L, 1L), kit.popLongs())
        assertFalse(vm.flag)
    }

    @Test
    fun `countdown loop with isub repeats the body n times`() {
        // loop: dup_i; setf; jel end; long 0; push_1 1; isub; jmp loop; end: drop_i; ret
        kit.function("test(I)") {
            addLongPool(1L)
            val loop = createAnchor()
            val end = createAnchor()
            placeAnchor(loop)
            append(I.DUP_I, I.SETF)
            append(I.JEL); appendIndex(end)
            append(I.LONG); appendIndex(0)
            append(I.PUSH_1, 1, I.ISUB)
            append(I.JMP); appendIndex(loop)
            placeAnchor(end)
            append(I.DROP_I, I.RET)
        }
        kit.run("test(I)") { int(5) }
        kit.assertDepths(long = 5)
        assertFalse(vm.flag)
    }

    @Test
    fun `instructions executed by a loop are all counted`() {
        kit.function("test(I;I;I)") {
            val loop = createAnchor()
            placeAnchor(loop)
            append(I.SETF)
            append(I.JIF); appendIndex(loop)
            append(I.RET)
        }
        val before = vm.instructionCount
        kit.run("test(I;I;I)") { int(0, 1, 1) }
        assertEquals(3 * 2 + 1, vm.instructionCount - before)
    }

    // ---- 範囲外のアンカー番号（要件 2.4） ----

    @Test
    fun `out of range anchor index is invalid code for every branch`() {
        for (op in listOf(I.JMP, I.JIF, I.JEL)) {
            for (flagValue in listOf(0, 1)) {
                val kit = BytecodeTestKit()
                val fn = kit.function("test(I)") {
                    addAnchor(0)
                    append(I.SETF)
                    append(op); appendIndex(1)
                    append(I.RET)
                }
                val e = kit.runFailing("test(I)") { int(flagValue) }
                val name = McvmInstructionSet.nameOf(op)
                kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "anchor", "1", "1")
                assertSame(fn, e.originFunction, name)
                assertEquals(1, e.originPc, name)
                kit.assertDepths()
            }
        }
    }

    @Test
    fun `branch in a function without anchors is invalid code`() {
        kit.function {
            append(I.JMP); appendIndex(0)
            append(I.RET)
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "anchor", "0")
        assertEquals(0, e.originPc)
    }

    // ---- jeq〜jle（型付きの比較分岐） ----

    /** 比較分岐命令（opcode 順）。 */
    private val typedBranches = listOf(I.JEQ, I.JNE, I.JLT, I.JGE, I.JGT, I.JLE)

    /** [op] の条件（Kotlin の比較演算子と同じ。NaN との比較は != だけが真、-0.0 == 0.0）。 */
    private fun holds(op: Int, b: Double, a: Double): Boolean = when (op) {
        I.JEQ -> b == a
        I.JNE -> b != a
        I.JLT -> b < a
        I.JGE -> b >= a
        I.JGT -> b > a
        else -> b <= a
    }

    private fun holds(op: Int, b: Long, a: Long): Boolean = when (op) {
        I.JEQ -> b == a
        I.JNE -> b != a
        I.JLT -> b < a
        I.JGE -> b >= a
        I.JGT -> b > a
        else -> b <= a
    }

    /** 1 件の比較: 型インデックス・表示名・引数の積み方・命令ごとの期待値。 */
    private class BranchCase(val type: Int, val label: String, val push: BytecodeTestKit.Args.() -> Unit, val holds: (Int) -> Boolean)

    private val branchCases: List<BranchCase> = buildList {
        val ints = listOf(1 to 2, 2 to 2, 3 to 2, -1 to 0, Int.MIN_VALUE to Int.MAX_VALUE, Int.MAX_VALUE to Int.MIN_VALUE)
        for ((b, a) in ints) add(BranchCase(TYPE_INT, "int $b $a", { int(b, a) }) { holds(it, b.toDouble(), a.toDouble()) })
        val longs = listOf(
            1L to 2L, 2L to 2L, 3L to 2L, Long.MIN_VALUE to Long.MAX_VALUE, Long.MAX_VALUE to Long.MIN_VALUE,
            (1L shl 40) to (1L shl 40) + 1, // Int に収まらない値（下位 32 ビットだけでは比べない）
            (1L shl 32) to 0L,
        )
        for ((b, a) in longs) add(BranchCase(TYPE_LONG, "long $b $a", { long(b, a) }) { holds(it, b, a) })
        val floats = listOf(
            1f to 2f, 2f to 2f, 3f to 2f, -0f to 0f, Float.NaN to 1f, 1f to Float.NaN, Float.NaN to Float.NaN,
            Float.NEGATIVE_INFINITY to Float.POSITIVE_INFINITY, -1f to 1f, // ビット列の大小とは逆になる組
        )
        for ((b, a) in floats) {
            add(BranchCase(TYPE_FLOAT, "float $b $a", { int(b.toBits(), a.toBits()) }) { holds(it, b.toDouble(), a.toDouble()) })
        }
        val doubles = listOf(
            1.0 to 2.0, 2.0 to 2.0, 3.0 to 2.0, -0.0 to 0.0, Double.NaN to 1.0, 1.0 to Double.NaN, Double.NaN to Double.NaN,
            Double.NEGATIVE_INFINITY to Double.POSITIVE_INFINITY, -1.0 to 1.0,
        )
        for ((b, a) in doubles) {
            add(BranchCase(TYPE_DOUBLE, "double $b $a", { long(b.toBits(), a.toBits()) }) { holds(it, b, a) })
        }
    }

    /** 型インデックス → 引数のシグネチャ。 */
    private fun argsOf(type: Int): String = if (type == TYPE_LONG || type == TYPE_DOUBLE) "L;L" else "I;I"

    /** [op] を型 [type] で使う `(...)I` の関数にする。分岐すれば 1、しなければ 0 を返す。 */
    private fun BytecodeTestKit.branchFunction(op: Int, type: Int): String {
        val signature = "${McvmInstructionSet.nameOf(op)}$type(${argsOf(type)})I"
        function(signature) {
            val taken = createAnchor()
            append(op, type); appendIndex(taken)
            append(I.PUSH_1, 0, I.RET)
            placeAnchor(taken)
            append(I.PUSH_1, 1, I.RET)
        }
        return signature
    }

    @Test
    fun `typed branches jump when the comparison of b with a holds`() {
        val kit = BytecodeTestKit()
        val signatures = typedBranches.flatMap { op -> (TYPE_INT..TYPE_DOUBLE).map { (op to it) to kit.branchFunction(op, it) } }.toMap()
        kit.confirm()
        for (case in branchCases) {
            for (op in typedBranches) {
                kit.run(signatures.getValue(op to case.type)) { case.push(this) }
                val expected = if (case.holds(op)) 1 else 0
                assertEquals(listOf(expected), kit.popInts(), "${McvmInstructionSet.nameOf(op)} ${case.label}")
                kit.assertDepths()
            }
        }
    }

    @Test
    fun `typed branches do not read or change the flag`() {
        val kit = BytecodeTestKit()
        val signatures = typedBranches.associateWith { kit.branchFunction(it, TYPE_INT) }
        kit.function("set(I)") { append(I.SETF, I.RET) }
        kit.confirm()
        for (flagValue in listOf(1, 0)) {
            kit.run("set(I)") { int(flagValue) }
            for ((op, signature) in signatures) {
                kit.run(signature) { int(2, 2) }
                val expected = if (op == I.JEQ || op == I.JGE || op == I.JLE) 1 else 0
                assertEquals(listOf(expected), kit.popInts(), McvmInstructionSet.nameOf(op))
                assertEquals(flagValue != 0, kit.vm.flag, McvmInstructionSet.nameOf(op))
            }
        }
    }

    @Test
    fun `typed branch with a single operand is invalid code`() {
        for (type in TYPE_INT..TYPE_DOUBLE) {
            val wide = type == TYPE_LONG || type == TYPE_DOUBLE
            val kit = BytecodeTestKit()
            kit.function(if (wide) "test(L)" else "test(I)") {
                val target = createAnchor()
                append(I.JLT, type); appendIndex(target)
                placeAnchor(target)
                append(I.RET)
            }
            val e = kit.runFailing(if (wide) "test(L)" else "test(I)") { if (wide) long(1L) else int(1) }
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "STACK_UNDERFLOW")
            kit.assertDepths()
        }
    }

    @Test
    fun `type index outside 0 to 3 is invalid code`() {
        for (op in typedBranches + I.INC + I.DEC) {
            for (type in listOf(4, 0xFF)) {
                val kit = BytecodeTestKit()
                val fn = kit.function("test(I;I)", varSize = 1) {
                    addAnchor(0)
                    append(op, type); appendIndex(0)
                    append(I.RET)
                }
                val e = kit.runFailing("test(I;I)") { int(1, 2) }
                val name = McvmInstructionSet.nameOf(op)
                kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "type index $type")
                assertSame(fn, e.originFunction, name)
                assertEquals(0, e.originPc, name)
                kit.assertDepths()
            }
        }
    }

    @Test
    fun `out of range anchor index is invalid code for every typed branch`() {
        for (op in typedBranches) {
            for ((b, a) in listOf(1 to 1, 1 to 2)) {
                val kit = BytecodeTestKit()
                val fn = kit.function("test(I;I)") {
                    addAnchor(0)
                    append(op, TYPE_INT); appendIndex(1)
                    append(I.RET)
                }
                val e = kit.runFailing("test(I;I)") { int(b, a) }
                val name = McvmInstructionSet.nameOf(op)
                kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "anchor", "1", "1")
                assertSame(fn, e.originFunction, name)
                assertEquals(0, e.originPc, name)
                kit.assertDepths()
            }
        }
    }

    // ---- inc / dec（型付きの変数の増減） ----

    /** `inc` / `dec`（[op]）を型 [type] の変数に使い、増減後の値を返す関数を登録する。 */
    private fun BytecodeTestKit.stepFunction(op: Int, type: Int): String {
        val wide = type == TYPE_LONG || type == TYPE_DOUBLE
        val signature = "${McvmInstructionSet.nameOf(op)}$type(${if (wide) "L" else "I"})${if (wide) "L" else "I"}"
        function(signature, varSize = 2, longHolderSize = 1) {
            if (wide) {
                append(I.POP_L); appendIndex(0) // lH[0] = 引数、0 を積む
                append(I.STORE); appendIndex(1) // Var[1] = 0（ホルダーの番号）
                append(op, type); appendIndex(1)
                append(I.PUSH_L); appendIndex(1)
            } else {
                append(I.STORE); appendIndex(1)
                append(op, type); appendIndex(1)
                append(I.LOAD); appendIndex(1)
            }
            append(I.RET)
        }
        return signature
    }

    @Test
    fun `inc and dec change a variable of each type by one`() {
        val kit = BytecodeTestKit()
        val signatures = listOf(I.INC, I.DEC).flatMap { op -> (TYPE_INT..TYPE_DOUBLE).map { (op to it) to kit.stepFunction(op, it) } }.toMap()
        kit.confirm()
        fun stepInt(op: Int, type: Int, value: Int): Int {
            kit.run(signatures.getValue(op to type)) { int(value) }
            return kit.popInts().single().also { kit.assertDepths() }
        }
        fun stepLong(op: Int, type: Int, value: Long): Long {
            kit.run(signatures.getValue(op to type)) { long(value) }
            return kit.popLongs().single().also { kit.assertDepths() }
        }
        // Int（桁あふれは循環）
        assertEquals(42, stepInt(I.INC, TYPE_INT, 41))
        assertEquals(Int.MIN_VALUE, stepInt(I.INC, TYPE_INT, Int.MAX_VALUE))
        assertEquals(42, stepInt(I.DEC, TYPE_INT, 43))
        assertEquals(Int.MAX_VALUE, stepInt(I.DEC, TYPE_INT, Int.MIN_VALUE))
        // Long（lH[Var[$1]]。Int の範囲を超える値・桁あふれは循環）
        assertEquals((1L shl 40) + 1, stepLong(I.INC, TYPE_LONG, 1L shl 40))
        assertEquals(Long.MIN_VALUE, stepLong(I.INC, TYPE_LONG, Long.MAX_VALUE))
        assertEquals(-1L, stepLong(I.DEC, TYPE_LONG, 0L))
        assertEquals(Long.MAX_VALUE, stepLong(I.DEC, TYPE_LONG, Long.MIN_VALUE))
        // Float（ビット列ではなく値として増減する）
        assertEquals(2.5f, Float.fromBits(stepInt(I.INC, TYPE_FLOAT, 1.5f.toBits())))
        assertEquals(-0.5f, Float.fromBits(stepInt(I.DEC, TYPE_FLOAT, 0.5f.toBits())))
        assertTrue(Float.fromBits(stepInt(I.INC, TYPE_FLOAT, Float.NaN.toBits())).isNaN())
        assertEquals(Float.POSITIVE_INFINITY, Float.fromBits(stepInt(I.DEC, TYPE_FLOAT, Float.POSITIVE_INFINITY.toBits())))
        // Double
        assertEquals(2.5, Double.fromBits(stepLong(I.INC, TYPE_DOUBLE, 1.5.toBits())))
        assertEquals(-0.5, Double.fromBits(stepLong(I.DEC, TYPE_DOUBLE, 0.5.toBits())))
        assertTrue(Double.fromBits(stepLong(I.INC, TYPE_DOUBLE, Double.NaN.toBits())).isNaN())
        assertEquals(1e300, Double.fromBits(stepLong(I.INC, TYPE_DOUBLE, 1e300.toBits()))) // 1 は丸めで消える
    }

    @Test
    fun `inc and dec outside the variable list are invalid code`() {
        for (op in listOf(I.INC, I.DEC)) {
            for (type in TYPE_INT..TYPE_DOUBLE) {
                val kit = BytecodeTestKit()
                val fn = kit.function(varSize = 1) {
                    append(op, type); appendIndex(1)
                    append(I.RET)
                }
                val e = kit.runFailing()
                kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "LOCAL_INDEX_OUT_OF_RANGE", "index=1")
                assertSame(fn, e.originFunction)
                assertEquals(0, e.originPc)
            }
        }
    }

    @Test
    fun `long inc and dec with a variable naming a holder outside the area are invalid code`() {
        for (type in listOf(TYPE_LONG, TYPE_DOUBLE)) {
            val kit = BytecodeTestKit()
            kit.function(varSize = 1, longHolderSize = 1) {
                append(I.PUSH_1, 5, I.STORE); appendIndex(0) // Var[0] = 5（ホルダーは 1 個）
                append(I.INC, type); appendIndex(0)
                append(I.RET)
            }
            val e = kit.runFailing()
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "LOCAL_INDEX_OUT_OF_RANGE", "index=5")
        }
    }

    @Test
    fun `counting loop with inc and jge sums the indices`() {
        // Var[0] = n, Var[1] = i, Var[2] = sum
        // i = 0; sum = 0; loop: load i; load n; jge end; sum += i; inc i; jmp loop; end: load sum; ret
        kit.function("sum(I)I", varSize = 3) {
            val loop = createAnchor()
            val end = createAnchor()
            append(I.STORE); appendIndex(0)
            append(I.PUSH_1, 0, I.STORE); appendIndex(1)
            append(I.PUSH_1, 0, I.STORE); appendIndex(2)
            placeAnchor(loop)
            append(I.LOAD); appendIndex(1)
            append(I.LOAD); appendIndex(0)
            append(I.JGE, TYPE_INT); appendIndex(end)
            append(I.LOAD); appendIndex(2)
            append(I.LOAD); appendIndex(1)
            append(I.IADD, I.STORE); appendIndex(2)
            append(I.INC, TYPE_INT); appendIndex(1)
            append(I.JMP); appendIndex(loop)
            placeAnchor(end)
            append(I.LOAD); appendIndex(2)
            append(I.RET)
        }
        val before = vm.instructionCount
        kit.run("sum(I)I") { int(10) }
        assertEquals(listOf(45), kit.popInts())
        kit.assertDepths()
        // 先頭 5 命令 + 繰り返し 10 回 × 9 命令 + 終了判定 3 命令 + 末尾 2 命令
        assertEquals(5 + 10 * 9 + 3 + 2, vm.instructionCount - before)
    }
}
