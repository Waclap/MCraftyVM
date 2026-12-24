// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmMemory
import net.waclap.mcvm.memory.McvmMemoryException
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.MemoryFault
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/** opcode の見本: 新しい [BytecodeTestKit] の上で最小のプログラムを登録・実行し、期待結果をスタックから取り出して確かめる。 */
private typealias Sample = BytecodeTestKit.() -> Unit

/**
 * 全 251 opcode の網羅テスト（要件 19.1, 20.3）。
 *
 * opcode → 最小のサンプルプログラムと期待結果の表（[samples]）を全件実行し、表が定義済みの opcode
 * （[McvmInstructionSet] の定義と [McvmPrimitiveInstructions] の定数）をすべて含むことを検査する。
 * 境界値（NaN・桁あふれ・範囲外・null）の検証は命令群ごとのテスト（`*InstructionTest` / `*ArithmeticTest`）が持ち、
 * ここでは各 opcode の正常系を 1 つの表で漏れなく確かめる。
 */
class OpcodeCoverageTest {

    // ---- 網羅の検査（要件 19.1, 20.3） ----

    @Test
    fun `defined opcodes are exactly the 251 constants of the primitive instructions`() {
        assertEquals(251, definedOpcodes.size)
        assertEquals(definedOpcodes.size, I.COUNT)
        assertEquals((0x00..0xFA).toList(), definedOpcodes)
        assertEquals(definedOpcodes, declaredOpcodes)
    }

    @Test
    fun `the sample table covers every defined opcode and nothing else`() {
        assertEquals(emptyList(), missingOpcodes(samples.keys), "見本の無い opcode")
        assertEquals(emptyList(), samples.keys.filterNot(McvmInstructionSet::isDefined), "未定義の opcode の見本")
        assertEquals(251, samples.size)
    }

    @Test
    fun `the coverage check detects an opcode removed from the table`() {
        for (op in listOf(I.PUSH_1, I.IADD, I.INIT, I.TRY, I.TRYEND, I.ISNULL_OA)) {
            assertEquals(listOf(McvmInstructionSet.nameOf(op)), missingOpcodes(samples.keys - op))
        }
        assertEquals(listOf("push_1", "isnull_oa"), missingOpcodes(samples.keys - I.PUSH_1 - I.ISNULL_OA))
    }

    // ---- 全 opcode の見本の実行（要件 20.3） ----

    @Test
    fun `every opcode runs its minimal sample program with the expected result`() {
        val failures = ArrayList<String>()
        for ((op, sample) in samples) {
            val kit = BytecodeTestKit()
            try {
                kit.sample()
                kit.assertDepths() // 見本は期待結果をすべて取り出す。残りがあれば余計な値を積んでいる
                assertEquals(0, kit.vm.frameDepth, "frameDepth")
                assertEquals(0, kit.vm.liveMarks(), "try の記録数")
            } catch (e: AssertionError) {
                failures += "0x%02X %s: %s".format(op, McvmInstructionSet.nameOf(op), e.message)
            } catch (e: Exception) {
                failures += "0x%02X %s: %s".format(op, McvmInstructionSet.nameOf(op), e)
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    // ---- 上流の異常の変換の補足（要件 10.8, 10.9, 15.3。4.3 の申し送り） ----

    @Test
    fun `isinst and checkchild on a non instance object are invalid code from the foreign object fault`() {
        for (op in listOf(I.ISINST, I.CHECKCHILD)) {
            val kit = BytecodeTestKit()
            val fn = kit.function("test(^test.Test)") {
                op(op, addClassPool("^test.Test"))
                append(I.RET)
            }
            val e = kit.runFailing("test(^test.Test)") { obj(ForeignObject()) }
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "FOREIGN_OBJECT")
            assertSame(fn, e.originFunction, McvmInstructionSet.nameOf(op))
            assertEquals(0, e.originPc, McvmInstructionSet.nameOf(op))
            kit.assertDepths()
        }
    }

    @Test
    fun `a foreign object raised by isinst can be caught by the exception table`() {
        val kit = BytecodeTestKit()
        kit.function("test(^test.Test)", varSize = 1, objectHolderSize = 1) {
            val entry = tryEntry()
            op(I.POP_O, 0); op(I.STORE, 0) // Var[0] = ホルダー番号
            op(I.TRY, entry.index)
            placeAnchor(entry.start)
            op(I.PUSH_O, 0)
            op(I.ISINST, addClassPool("^test.Test"))
            placeAnchor(entry.end)
            append(I.RET)
            placeAnchor(entry.handler)
            op(I.ISINST, addClassPool("^" + BuiltinExceptionKind.INVALID_CODE.className))
            append(I.RET)
        }
        kit.run("test(^test.Test)") { obj(ForeignObject()) }
        assertEquals(listOf(1), kit.popInts())
        kit.assertDepths()
    }

    private companion object {
        /** [McvmInstructionSet] で定義済みの opcode（昇順）。 */
        val definedOpcodes: List<Int> = (0x00..0xFF).filter(McvmInstructionSet::isDefined)

        /** [McvmPrimitiveInstructions] に宣言された opcode 定数の値（昇順）。個数を表す [McvmPrimitiveInstructions.COUNT] は除く。 */
        val declaredOpcodes: List<Int> = I::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType && it.name != "COUNT" }
            .map { it.getInt(null) }
            .sorted()

        /** 定義済みの opcode のうち [covered] に含まれないものの命令名（opcode 順）。網羅の検査の本体。 */
        fun missingOpcodes(covered: Set<Int>): List<String> =
            (definedOpcodes + declaredOpcodes).distinct().sorted().filterNot(covered::contains).map(McvmInstructionSet::nameOf)

        /** opcode → 最小のサンプルプログラムと期待結果（全 251 個）。 */
        val samples: Map<Int, Sample> = SampleTable().apply {
            constantsAndHolders()
            conversions()
            integerArithmetic()
            floatingArithmetic()
            flagsAndBranches()
            arrays()
            stackOperations()
            objectsAndCalls()
            strings()
            commandsAndExceptions()
            safeCommands()
            sources()
        }.entries
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// 見本の表
// ---------------------------------------------------------------------------------------------------------------------

/** opcode → 見本の表。同じ opcode の二重登録を拒否する。 */
private class SampleTable {
    val entries = LinkedHashMap<Int, Sample>()

    operator fun set(op: Int, sample: Sample) {
        check(op !in entries) { "見本が重複しています: ${McvmInstructionSet.nameOf(op)}" }
        entries[op] = sample
    }

    /** [push] の後に [op] を実行し、Int スタックが [expected] だけになる見本。 */
    fun ints(op: Int, vararg expected: Int, push: FrameImage.() -> Unit) {
        this[op] = {
            exec { push(); append(op) }
            popInts() shouldBe expected.toList()
        }
    }

    /** [push] の後に [op] を実行し、Int スタックが Float [expected] のビット列だけになる見本。 */
    fun float(op: Int, expected: Float, push: FrameImage.() -> Unit) = ints(op, expected.toBits(), push = push)

    /** [push] の後に [op] を実行し、Long スタックが [expected] だけになる見本。 */
    fun long(op: Int, expected: Long, push: FrameImage.() -> Unit) {
        this[op] = {
            exec { push(); append(op) }
            popLongs() shouldBe listOf(expected)
        }
    }

    /** [push] の後に [op] を実行し、Long スタックが Double [expected] のビット列だけになる見本。 */
    fun double(op: Int, expected: Double, push: FrameImage.() -> Unit) = long(op, expected.toBits(), push)

    /** [push] の後に [op] を実行し、String スタックが [expected] だけになる見本。 */
    fun text(op: Int, expected: String?, push: FrameImage.() -> Unit) {
        this[op] = {
            exec { push(); append(op) }
            popStrings() shouldBe listOf(expected)
        }
    }
}

/** 定数・プール・ホルダー・変数リスト（要件 3.1–3.9）。 */
private fun SampleTable.constantsAndHolders() {
    this[I.PUSH_1] = {
        exec { append(I.PUSH_1, 0xFF) }
        popInts() shouldBe listOf(255)
    }
    this[I.PUSH_2] = {
        exec { append(I.PUSH_2); appendConst2(0xFFFF) }
        popInts() shouldBe listOf(65_535)
    }
    this[I.PUSH_4] = {
        exec { append(I.PUSH_4); appendConst4(-5) }
        popInts() shouldBe listOf(-5)
    }
    this[I.LONG] = {
        exec { constLong(Long.MIN_VALUE) }
        popLongs() shouldBe listOf(Long.MIN_VALUE)
    }
    this[I.STRING] = {
        exec { constText("文字列") }
        popStrings() shouldBe listOf<String?>("文字列")
    }
    this[I.STR_EX] = {
        exec {
            addStringPools("a", "b")
            append(I.STR_EX); appendConst4(1)
        }
        popStrings() shouldBe listOf<String?>("b")
    }
    this[I.LONG_EX] = {
        exec {
            addLongPools(1L, -2L)
            append(I.LONG_EX); appendConst4(1)
        }
        popLongs() shouldBe listOf(-2L)
    }
    // pop_* はホルダー [1] に書いて番号 1 を積み、push_* は Var[1]（= 1）番のホルダーを積む
    for (holder in HolderKind.entries) {
        val sample: Sample = {
            val x = testClass.newInstance()
            exec(signature = "test(^test.Test)", varSize = 2, holders = 2, args = { obj(x) }) {
                if (holder != HolderKind.OBJECT) append(I.DROP_O)
                holder.pushValue(this)
                op(holder.pop, 1)
                append(I.DUP_I); op(I.STORE, 1)
                op(holder.push, 1)
            }
            popInts() shouldBe listOf(1)
            holder.checkValue(this, x)
        }
        this[holder.pop] = sample
        this[holder.push] = sample
    }
    val variables: Sample = {
        exec(varSize = 3) {
            constInt(42)
            op(I.STORE, 2)
            op(I.LOAD, 2)
        }
        popInts() shouldBe listOf(42)
    }
    this[I.STORE] = variables
    this[I.LOAD] = variables
}

/** 型変換（要件 4.1–4.6）。 */
private fun SampleTable.conversions() {
    for (op in listOf(I.Z2I, I.C2I, I.B2I, I.S2I)) ints(op, -7) { constInt(-7) }
    ints(I.L2I, 5) { constLong(0x1_0000_0005L) }
    ints(I.I2Z, 1) { constInt(3) }
    ints(I.I2C, 0xFFFF) { constInt(-1) }
    ints(I.I2B, -128) { constInt(0x80) }
    ints(I.I2S, -32_768) { constInt(0x8000) }
    long(I.I2L, -1L) { constInt(-1) }
    float(I.I2F, 3f) { constInt(3) }
    double(I.I2D, 3.0) { constInt(3) }
    float(I.L2F, 5f) { constLong(5L) }
    double(I.L2D, -5.0) { constLong(-5L) }
    ints(I.F2I, 2) { constFloat(2.9f) }
    long(I.F2L, -2L) { constFloat(-2.9f) }
    double(I.F2D, 1.5) { constFloat(1.5f) }
    ints(I.D2I, Int.MAX_VALUE) { constDouble(1e10) }
    long(I.D2L, -1L) { constDouble(-1.5) }
    float(I.D2F, Float.POSITIVE_INFINITY) { constDouble(1e300) }
}

/** Int / Long の演算（要件 5.1–5.9）。二項演算は b → a の順に積む。 */
private fun SampleTable.integerArithmetic() {
    ints(I.IADD, Int.MIN_VALUE) { constInt(Int.MAX_VALUE); constInt(1) }
    ints(I.ISUB, -3) { constInt(2); constInt(5) }
    ints(I.IMUL, -42) { constInt(6); constInt(-7) }
    ints(I.IDIV, -3) { constInt(7); constInt(-2) }
    ints(I.IPOW, 1024) { constInt(2); constInt(10) }
    ints(I.IMIN, -3) { constInt(-3); constInt(2) }
    ints(I.IMAX, 2) { constInt(-3); constInt(2) }
    ints(I.IABS, 5) { constInt(-5) }
    ints(I.INEG, -5) { constInt(5) }
    ints(I.ICMP, -1) { constInt(1); constInt(2) }
    ints(I.IREM, 1) { constInt(7); constInt(-2) }
    ints(I.IAND, 0b1000) { constInt(0b1100); constInt(0b1010) }
    ints(I.IOR, 0b1110) { constInt(0b1100); constInt(0b1010) }
    ints(I.IXOR, 0b0110) { constInt(0b1100); constInt(0b1010) }
    ints(I.ISHL, Int.MIN_VALUE) { constInt(1); constInt(31) }
    ints(I.ISHR, -4) { constInt(-8); constInt(1) }
    ints(I.IINV, -1) { constInt(0) }

    long(I.LADD, Long.MIN_VALUE) { constLong(Long.MAX_VALUE); constLong(1L) }
    long(I.LSUB, -3L) { constLong(2L); constLong(5L) }
    long(I.LMUL, -42L) { constLong(6L); constLong(-7L) }
    long(I.LDIV, -3L) { constLong(7L); constLong(-2L) }
    long(I.LPOW, 1L shl 40) { constLong(2L); constLong(40L) }
    long(I.LMIN, -3L) { constLong(-3L); constLong(2L) }
    long(I.LMAX, 2L) { constLong(-3L); constLong(2L) }
    long(I.LABS, 5L) { constLong(-5L) }
    long(I.LNEG, -5L) { constLong(5L) }
    ints(I.LCMP, 1) { constLong(2L); constLong(1L) }
    long(I.LREM, 1L) { constLong(7L); constLong(-2L) }
    long(I.LAND, 0b1000L) { constLong(0b1100L); constLong(0b1010L) }
    long(I.LOR, 0b1110L) { constLong(0b1100L); constLong(0b1010L) }
    long(I.LXOR, 0b0110L) { constLong(0b1100L); constLong(0b1010L) }
    long(I.LSHL, Long.MIN_VALUE) { constLong(1L); constInt(63) }
    long(I.LSHR, -4L) { constLong(-8L); constInt(1) }
    long(I.LINV, -1L) { constLong(0L) }
}

/** Float / Double の演算と比較（要件 6.1–6.6, 7.1）。 */
private fun SampleTable.floatingArithmetic() {
    float(I.FADD, 3.75f) { constFloat(1.5f); constFloat(2.25f) }
    float(I.FSUB, -0.75f) { constFloat(1.5f); constFloat(2.25f) }
    float(I.FMUL, 3f) { constFloat(1.5f); constFloat(2f) }
    float(I.FDIV, Float.POSITIVE_INFINITY) { constFloat(1f); constFloat(0f) }
    float(I.FPOW, 8f) { constFloat(2f); constFloat(3f) }
    float(I.FPOWI, 0.125f) { constFloat(2f); constInt(-3) }
    float(I.FMIN, -2f) { constFloat(1.5f); constFloat(-2f) }
    float(I.FMAX, 1.5f) { constFloat(1.5f); constFloat(-2f) }
    float(I.FABS, 2.5f) { constFloat(-2.5f) }
    float(I.FNEG, -2.5f) { constFloat(2.5f) }
    ints(I.FCMP, Int.MIN_VALUE) { constFloat(Float.NaN); constFloat(1f) }
    ints(I.FISNAN, 1) { constFloat(Float.NaN) }
    ints(I.FISPINF, 1) { constFloat(Float.POSITIVE_INFINITY) }
    ints(I.FISNINF, 1) { constFloat(Float.NEGATIVE_INFINITY) }

    double(I.DADD, 3.75) { constDouble(1.5); constDouble(2.25) }
    double(I.DSUB, -0.75) { constDouble(1.5); constDouble(2.25) }
    double(I.DMUL, 3.0) { constDouble(1.5); constDouble(2.0) }
    double(I.DDIV, Double.NEGATIVE_INFINITY) { constDouble(-1.0); constDouble(0.0) }
    double(I.DPOW, 0.5) { constDouble(2.0); constDouble(-1.0) }
    double(I.DPOWI, -27.0) { constDouble(-3.0); constInt(3) }
    double(I.DMIN, -2.0) { constDouble(1.5); constDouble(-2.0) }
    double(I.DMAX, 1.5) { constDouble(1.5); constDouble(-2.0) }
    double(I.DABS, 2.5) { constDouble(-2.5) }
    double(I.DNEG, -2.5) { constDouble(2.5) }
    ints(I.DCMP, 1) { constDouble(2.0); constDouble(1.0) }
    ints(I.DISNAN, 1) { constDouble(Double.NaN) }
    ints(I.DISPINF, 1) { constDouble(Double.POSITIVE_INFINITY) }
    ints(I.DISNINF, 1) { constDouble(Double.NEGATIVE_INFINITY) }
}

/** 比較結果の判定・フラグ・分岐（要件 7.2–7.7）。 */
private fun SampleTable.flagsAndBranches() {
    ints(I.FG, 1, 0) { constInt(1); append(I.FG); constInt(Int.MIN_VALUE) }
    ints(I.FGE, 1, 0) { constInt(0); append(I.FGE); constInt(-1) }
    ints(I.FE, 1, 0) { constInt(0); append(I.FE); constInt(Int.MIN_VALUE) }
    ints(I.FNE, 1, 0) { constInt(Int.MIN_VALUE); append(I.FNE); constInt(0) }
    ints(I.FL, 1, 0) { constInt(-1); append(I.FL); constInt(Int.MIN_VALUE) }
    ints(I.FLE, 1, 0) { constInt(0); append(I.FLE); constInt(1) }
    // 真のフラグで jif は分岐し、偽のフラグで jif は分岐しない
    val setFlag: Sample = {
        exec {
            val taken = createAnchor()
            val notTaken = createAnchor()
            constInt(5); append(I.SETF)
            op(I.JIF, taken)
            constInt(1)
            placeAnchor(taken)
            constInt(2)
            constInt(0); append(I.SETF)
            op(I.JIF, notTaken)
            constInt(3)
            placeAnchor(notTaken)
        }
        popInts() shouldBe listOf(2, 3)
    }
    this[I.SETF] = setFlag
    this[I.JIF] = setFlag
    this[I.JEL] = {
        exec {
            val taken = createAnchor()
            constInt(0); append(I.SETF)
            op(I.JEL, taken)
            constInt(1)
            placeAnchor(taken)
            constInt(2)
        }
        popInts() shouldBe listOf(2)
    }
    this[I.JMP] = {
        exec {
            val target = createAnchor()
            op(I.JMP, target)
            constInt(1)
            placeAnchor(target)
            constInt(2)
        }
        popInts() shouldBe listOf(2)
    }
    // jeq〜jle（型インデックス 0 = Int）: 条件が成り立つ組 (b, a) では分岐して 1 を飛ばし、成り立たない組では分岐せずに 3 を積む
    val intBranches = listOf(
        Triple(I.JEQ, 2 to 2, 1 to 2),
        Triple(I.JNE, 1 to 2, 2 to 2),
        Triple(I.JLT, 1 to 2, 2 to 2),
        Triple(I.JGE, 2 to 2, 1 to 2),
        Triple(I.JGT, 3 to 2, 2 to 2),
        Triple(I.JLE, 2 to 2, 3 to 2),
    )
    for ((opcode, taken, notTaken) in intBranches) {
        this[opcode] = {
            exec {
                val skipOne = createAnchor()
                val skipThree = createAnchor()
                constInt(taken.first); constInt(taken.second)
                append(opcode, 0); appendIndex(skipOne)
                constInt(1)
                placeAnchor(skipOne)
                constInt(2)
                constInt(notTaken.first); constInt(notTaken.second)
                append(opcode, 0); appendIndex(skipThree)
                constInt(3)
                placeAnchor(skipThree)
            }
            popInts() shouldBe listOf(2, 3)
        }
    }
    // inc / dec（型インデックス 0 = Int）: 変数リストの値を直接 1 増減する
    this[I.INC] = {
        exec(varSize = 1) {
            constInt(41); op(I.STORE, 0)
            append(I.INC, 0); appendIndex(0)
            op(I.LOAD, 0)
        }
        popInts() shouldBe listOf(42)
    }
    this[I.DEC] = {
        exec(varSize = 1) {
            constInt(43); op(I.STORE, 0)
            append(I.DEC, 0); appendIndex(0)
            op(I.LOAD, 0)
        }
        popInts() shouldBe listOf(42)
    }
}

/** 配列の作成・読み書き・サイズ（要件 8.1–8.10）。 */
private fun SampleTable.arrays() {
    for (kind in ArrayKind.entries) {
        // 作成とサイズ
        val sized: Sample = {
            exec {
                constInt(3)
                append(kind.anew, kind.asize)
            }
            popInts() shouldBe listOf(3)
        }
        this[kind.anew] = sized
        this[kind.asize] = sized
        // 書き込んだ値を読む（取り出し順は index → array → value）
        val readWrite: Sample = {
            val x = testClass.newInstance()
            exec(signature = "test(^test.Test)", args = { obj(x) }) {
                if (kind != ArrayKind.OBJECT) append(I.DROP_O)
                kind.pushValue(this)
                constInt(3)
                append(kind.anew, kind.dup)
                constInt(2)
                append(kind.aset)
                constInt(2)
                append(kind.aget)
            }
            kind.checkValue(this, x)
        }
        this[kind.aget] = readWrite
        this[kind.aset] = readWrite
    }
}

/** 8 種のスタックの複製・破棄・null・null 判定（要件 3.8, 9.1, 9.2, 10.7）。 */
private fun SampleTable.stackOperations() {
    for (kind in StackKind.entries) {
        this[kind.dup] = {
            val x = testClass.newInstance()
            exec(signature = "test(^test.Test)", args = { obj(x) }) {
                if (kind != StackKind.OBJECT) append(I.DROP_O)
                kind.pushValue(this)
                append(kind.dup)
            }
            kind.popAll(this, 2).let { values ->
                values.size shouldBe 2
                if (kind == StackKind.INT || kind == StackKind.LONG) values[0] shouldBe values[1]
                else assertSame(values[0], values[1], "dup の 2 つは同じ参照")
                kind.assertValue(values[0], x)
            }
        }
        this[kind.drop] = {
            val x = testClass.newInstance()
            exec(signature = "test(^test.Test)", args = { obj(x) }) {
                if (kind != StackKind.OBJECT) append(I.DROP_O)
                kind.pushValue(this)
                kind.pushOther(this)
                append(kind.drop)
            }
            kind.popAll(this, 1).let { values ->
                values.size shouldBe 1
                kind.assertValue(values[0], x)
            }
        }
    }
    for (kind in StackKind.entries) {
        val nullOp = kind.nullOp ?: continue
        this[nullOp] = {
            exec { append(nullOp) }
            kind.popAll(this, 1) shouldBe listOf(null)
        }
    }
    // isnull 系は null に 1、非 null に 0
    for (kind in StackKind.entries) {
        val isNull = kind.isNull ?: continue
        this[isNull] = {
            val x = testClass.newInstance()
            exec(signature = "test(^test.Test)", args = { obj(x) }) {
                if (kind != StackKind.OBJECT) append(I.DROP_O)
                kind.pushValue(this)
                append(isNull)
                append(kind.nullOp ?: error("null 命令がありません: $kind"))
                append(isNull)
            }
            popInts() shouldBe listOf(0, 1)
        }
    }
    this[I.OEQ] = {
        val x = testClass.newInstance()
        exec(signature = "test(^test.Test)", args = { obj(x) }) {
            append(I.DUP_O, I.DUP_O, I.OEQ) // x と x
            append(I.NULL_O, I.OEQ) // x と null
            append(I.NULL_O, I.NULL_O, I.OEQ) // null と null
        }
        popInts() shouldBe listOf(1, 0, 1)
    }
}

/** オブジェクト生成・フィールド・メンバー・呼び出し・型の判定（要件 10.1–10.10, 11.1–11.9）。 */
private fun SampleTable.objectsAndCalls() {
    this[I.INIT] = {
        val point = vm.createClass("test.Point", fieldSize = 1)
        function("(I)", owner = point) { op(I.OSET_I, 0); append(I.RET) } // レシーバーと引数を消費する
        exec {
            constInt(7)
            op(I.INIT, addClassPool("^test.Point"), addSignaturePool("(I)"))
            op(I.OGET_I, 0)
        }
        popInts() shouldBe listOf(7)
    }
    for (slot in SlotKind.entries) {
        // oset_* でレシーバー自身のフィールド 0 に書き、oget_* で読む
        val field: Sample = {
            val x = testClass.newInstance()
            exec(signature = "test(^test.Test)", args = { obj(x) }) {
                if (slot == SlotKind.OBJECT) append(I.DUP_O) else slot.pushValue(this)
                append(I.DUP_O)
                op(slot.oset, 0)
                op(slot.oget, 0)
            }
            slot.checkValue(this, x)
        }
        this[slot.oget] = field
        this[slot.oset] = field
        // mset_* で test.Test のメンバー 1 に書き、mget_* で読む
        val member: Sample = {
            val x = testClass.newInstance()
            exec(signature = "test(^test.Test)", args = { obj(x) }) {
                if (slot != SlotKind.OBJECT) {
                    append(I.DROP_O)
                    slot.pushValue(this)
                }
                val cls = addClassPool("^test.Test")
                op(slot.mset, cls, 1)
                op(slot.mget, cls, 1)
            }
            slot.checkValue(this, x)
        }
        this[slot.mget] = member
        this[slot.mset] = member
    }
    this[I.METHOD] = {
        defineHierarchy()
        exec {
            op(I.INIT, addClassPool("^test.Child"), addSignaturePool("()"))
            op(I.METHOD, addSignaturePool("who()I"))
        }
        popInts() shouldBe listOf(2) // 実行時クラス（子）の上書き
    }
    this[I.ISINST] = {
        defineHierarchy()
        exec {
            val child = addClassPool("^test.Child")
            val ctor = addSignaturePool("()")
            op(I.INIT, child, ctor)
            op(I.ISINST, addClassPool("^test.Base"))
            op(I.INIT, addClassPool("^test.Base"), ctor)
            op(I.ISINST, child)
            append(I.NULL_O)
            op(I.ISINST, child)
        }
        popInts() shouldBe listOf(1, 0, 0)
    }
    this[I.CHECKCHILD] = {
        defineHierarchy()
        exec {
            op(I.INIT, addClassPool("^test.Child"), addSignaturePool("()"))
            op(I.CHECKCHILD, addClassPool("^test.Base"))
            append(I.NULL_O)
            op(I.CHECKCHILD, addClassPool("^test.Child"))
            constInt(1)
        }
        popInts() shouldBe listOf(1)
    }
    val call: Sample = {
        function("pair(I)I;T") {
            constInt(10); append(I.IADD)
            constText("ret")
            append(I.RET)
        }
        exec {
            constInt(5)
            op(I.FUN, addClassPool("^test.Test"), addSignaturePool("pair(I)I;T"))
            constInt(9) // ret の後は呼び出し元の次の命令から再開する
        }
        popInts() shouldBe listOf(15, 9)
        popStrings() shouldBe listOf<String?>("ret")
    }
    this[I.FUN] = call
    this[I.RET] = call
}

/** 文字列命令（要件 12.1–12.12）。 */
private fun SampleTable.strings() {
    text(I.TADD, "ab") { constText("a"); constText("b") }
    text(I.C2T, "A") { constInt(0x41) }
    text(I.I2T, "-5") { constInt(-5) }
    text(I.L2T, "-9223372036854775808") { constLong(Long.MIN_VALUE) }
    text(I.F2T, "1.5") { constFloat(1.5f) }
    text(I.D2T, "0.1") { constDouble(0.1) }
    ints(I.GETC, 'b'.code) { constInt(1); constText("abc") }
    text(I.SUBSTR, "bc") { constInt(1); constInt(3); constText("abcd") }
    ints(I.STRLEN, 3) { constText("あいう") }
    this[I.STR2ARRAY] = {
        exec {
            constText("Hi")
            append(I.STR2ARRAY, I.DUP_IA, I.ASIZE_B)
            constInt(1)
            append(I.AGET_B)
        }
        popInts() shouldBe listOf(2, 'i'.code)
    }
    this[I.ARRAY2STR] = {
        exec(signature = "test([I)", args = { intArray(intArrayOf(2, 0x4869_0000)) }) { append(I.ARRAY2STR) }
        popStrings() shouldBe listOf<String?>("Hi")
    }
    ints(I.TCMP, -1) { constText("a"); constText("b") }
}

/** source の反復（vm-source-instructions 要件 1.1, 1.2, 3.1, 3.2, 4.1）。 */
private fun SampleTable.sources() {
    this[I.SRC_WITH] = {
        val sources = installSources()
        exec { constText("as @a"); append(I.SRC_WITH, I.SRC_POP) }
        ("expand(as @a, fixed=false)" in sources.calls) shouldBe true
    }
    this[I.SRC_WITHD] = {
        val sources = installSources()
        exec {
            addStringPool("x")
            op(I.SRC_WITHD, addStringPool("as @a"))
            append(I.SRC_POP)
        }
        ("expand(as @a, fixed=true)" in sources.calls) shouldBe true
    }
    // 次があれば続行し、無ければアンカーへ移る
    this[I.SRC_NEXT] = {
        val sources = installSources()
        exec {
            val end = createAnchor()
            op(I.SRC_WITHD, addStringPool("as @a"))
            op(I.SRC_NEXT, end)
            constInt(1)
            op(I.SRC_NEXT, end)
            constInt(2) // 到達しない
            placeAnchor(end)
        }
        popInts() shouldBe listOf(1)
        sources.depth shouldBe 1
    }
    this[I.SRC_POP] = {
        val sources = installSources()
        exec {
            op(I.SRC_WITHD, addStringPool("as @a"))
            append(I.SRC_POP)
        }
        ("popIteration" in sources.calls) shouldBe true
        sources.currentSource shouldBe "server"
    }
}

/** `as @a` を 1 つの source に展開できる source スタックを設置し、起点の source を 1 つ積む。 */
private fun BytecodeTestKit.installSources(): FakeVmSourceStack = FakeVmSourceStack().also {
    it.push("server")
    it.expansions["as @a"] = listOf("alice")
    vm.installCommandExecutor(RecordingCommandExecutor(), { _, _ -> 0 }, it)
}

/** 失敗を保護するコマンド命令。どれも、失敗しても次の命令へ進む。 */
private fun SampleTable.safeCommands() {
    this[I.SRUN] = {
        val commands = installFailingExecutor()
        exec { constText("say a"); append(I.SRUN) }
        commands shouldBe listOf("say a")
    }
    this[I.SEVAL] = {
        val commands = installFailingExecutor()
        exec { constText("ok"); append(I.SEVAL); constText("data get"); append(I.SEVAL) }
        commands shouldBe listOf("ok", "data get")
        popInts() shouldBe listOf(42, 0)
    }
    this[I.SRUND] = {
        val commands = installFailingExecutor()
        exec {
            addStringPool("x")
            op(I.SRUND, addStringPool("say pool"))
        }
        commands shouldBe listOf("say pool")
    }
    this[I.SEVALD] = {
        val commands = installFailingExecutor()
        exec {
            op(I.SEVALD, addStringPool("ok"))
            op(I.SEVALD, addStringPool("data get"))
        }
        commands shouldBe listOf("ok", "data get")
        popInts() shouldBe listOf(42, 0)
    }
    this[I.SRUNALL] = {
        val commands = installFailingExecutor()
        exec {
            addCommandArray("unused")
            op(I.SRUNALL, addCommandArray("say 1", "ok", "say 3"))
        }
        commands shouldBe listOf("say 1", "ok", "say 3")
    }
}

/** `ok` だけが 42 を返し、ほかのコマンドは失敗する実行器を設定し、実行されたコマンドの記録を返す。 */
private fun BytecodeTestKit.installFailingExecutor(): List<String> = ArrayList<String>().also { commands ->
    vm.commandExecutor = McvmCommandExecutor {
        commands += it
        if (it == "ok") 42 else throw McvmCommandException("failed: $it")
    }
}

/** コマンド・例外・try（要件 13.3–13.7, 14.1, 14.4, 14.5, 14.13）。 */
private fun SampleTable.commandsAndExceptions() {
    this[I.RUN] = {
        val executor = RecordingCommandExecutor(42).also { vm.commandExecutor = it }
        exec { constText("say a"); append(I.RUN) }
        executor.commands shouldBe listOf("say a")
    }
    this[I.EVAL] = {
        val executor = RecordingCommandExecutor(42).also { vm.commandExecutor = it }
        exec { constText("time query gametime"); append(I.EVAL) }
        executor.commands shouldBe listOf("time query gametime")
        popInts() shouldBe listOf(42)
    }
    this[I.RUND] = {
        val executor = RecordingCommandExecutor(42).also { vm.commandExecutor = it }
        exec {
            addStringPool("x")
            op(I.RUND, addStringPool("say pool"))
        }
        executor.commands shouldBe listOf("say pool")
    }
    this[I.EVALD] = {
        val executor = RecordingCommandExecutor(7).also { vm.commandExecutor = it }
        exec { op(I.EVALD, addStringPool("data get")) }
        executor.commands shouldBe listOf("data get")
        popInts() shouldBe listOf(7)
    }
    this[I.RUNALL] = {
        val executor = RecordingCommandExecutor().also { vm.commandExecutor = it }
        exec {
            addCommandArray("unused")
            op(I.RUNALL, addCommandArray("say 1", "say 2", "say 3"))
        }
        executor.commands shouldBe listOf("say 1", "say 2", "say 3")
    }
    // throw したオブジェクトがそのまま例外テーブルで捕捉され、Object スタックに積まれる
    this[I.THROW] = {
        val x = testClass.newInstance()
        exec(signature = "test(^test.Test)", varSize = 1, holders = 1, args = { obj(x) }) {
            val entry = tryEntry()
            op(I.POP_O, 0); op(I.STORE, 0) // Var[0] = ホルダー番号
            op(I.TRY, entry.index)
            placeAnchor(entry.start)
            op(I.PUSH_O, 0)
            append(I.THROW)
            placeAnchor(entry.end)
            constInt(1) // 到達しない
            placeAnchor(entry.handler)
        }
        popObjects() shouldBe listOf<McvmObject?>(x)
    }
    // try は記録を作り、捕捉時にスタックを try の時点へ戻す
    this[I.TRY] = {
        installMarks()
        exec {
            val entry = tryEntry()
            constInt(1)
            callTest("marks()I")
            op(I.TRY, entry.index)
            placeAnchor(entry.start)
            callTest("marks()I")
            constInt(99)
            append(I.NULL_O, I.THROW)
            placeAnchor(entry.end)
            placeAnchor(entry.handler)
            append(I.DROP_O)
            callTest("marks()I")
        }
        popInts() shouldBe listOf(1, 0, 0) // 区間内で積んだ記録数と 99 は捕捉で取り除かれる
    }
    // tryend は記録を破棄し、記録が無ければ何もしない
    this[I.TRYEND] = {
        installMarks()
        exec {
            val entry = tryEntry()
            op(I.TRY, entry.index)
            placeAnchor(entry.start)
            callTest("marks()I")
            op(I.TRYEND, entry.index)
            placeAnchor(entry.end)
            callTest("marks()I")
            op(I.TRYEND, entry.index)
            callTest("marks()I")
            placeAnchor(entry.handler)
        }
        popInts() shouldBe listOf(1, 0, 0)
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// 型ごとの値の作り方と確かめ方
// ---------------------------------------------------------------------------------------------------------------------

/** 見本で使う値の型。値は [pushValue] で積み、[checkValue] で取り出して確かめる（Object はテストの引数 `x`）。 */
private enum class ValueType {
    INT, LONG, STRING, OBJECT, INT_ARRAY, LONG_ARRAY, STRING_ARRAY, OBJECT_ARRAY;

    /** 見本の値を積む。Object は何も積まない（呼び出し側が引数 `x` を使う）。配列は要素数 3 で作る。 */
    fun pushValue(image: FrameImage) = with(image) {
        when (this@ValueType) {
            INT -> constInt(-5)
            LONG -> constLong(Long.MIN_VALUE + 5)
            STRING -> constText("値")
            OBJECT -> Unit
            INT_ARRAY -> { constInt(3); append(I.ANEW_I) }
            LONG_ARRAY -> { constInt(3); append(I.ANEW_L) }
            STRING_ARRAY -> { constInt(3); append(I.ANEW_T) }
            OBJECT_ARRAY -> { constInt(3); append(I.ANEW_O) }
        }
    }

    /** 見本の値をスタックから取り出し、[pushValue] の値（Object は [x]）であることを確かめる。 */
    fun checkValue(kit: BytecodeTestKit, x: McvmObject) = with(kit.vm) {
        when (this@ValueType) {
            INT -> kit.popInts() shouldBe listOf(-5)
            LONG -> kit.popLongs() shouldBe listOf(Long.MIN_VALUE + 5)
            STRING -> kit.popStrings() shouldBe listOf<String?>("値")
            OBJECT -> kit.popObjects() shouldBe listOf<McvmObject?>(x)
            INT_ARRAY -> assertNotNull(popIntArray()).size shouldBe 3
            LONG_ARRAY -> assertNotNull(popLongArray()).size shouldBe 3
            STRING_ARRAY -> assertNotNull(popStringArray()).size shouldBe 3
            OBJECT_ARRAY -> assertNotNull(popObjectArray()).size shouldBe 3
        }
    }
}

/** ホルダーの読み書き命令の組と値の型（要件 3.4, 3.5）。 */
private enum class HolderKind(val pop: Int, val push: Int, val type: ValueType) {
    LONG(I.POP_L, I.PUSH_L, ValueType.LONG),
    STRING(I.POP_T, I.PUSH_T, ValueType.STRING),
    OBJECT(I.POP_O, I.PUSH_O, ValueType.OBJECT),
    INT_ARRAY(I.POP_IA, I.PUSH_IA, ValueType.INT_ARRAY),
    LONG_ARRAY(I.POP_LA, I.PUSH_LA, ValueType.LONG_ARRAY),
    STRING_ARRAY(I.POP_TA, I.PUSH_TA, ValueType.STRING_ARRAY),
    OBJECT_ARRAY(I.POP_OA, I.PUSH_OA, ValueType.OBJECT_ARRAY);

    fun pushValue(image: FrameImage) = type.pushValue(image)
    fun checkValue(kit: BytecodeTestKit, x: McvmObject) = type.checkValue(kit, x)
}

/** フィールド・メンバーの読み書き命令の組と値の型（要件 10.1–10.5）。 */
private enum class SlotKind(val oget: Int, val oset: Int, val mget: Int, val mset: Int, val type: ValueType) {
    INT(I.OGET_I, I.OSET_I, I.MGET_I, I.MSET_I, ValueType.INT),
    LONG(I.OGET_L, I.OSET_L, I.MGET_L, I.MSET_L, ValueType.LONG),
    STRING(I.OGET_T, I.OSET_T, I.MGET_T, I.MSET_T, ValueType.STRING),
    OBJECT(I.OGET_O, I.OSET_O, I.MGET_O, I.MSET_O, ValueType.OBJECT),
    INT_ARRAY(I.OGET_IA, I.OSET_IA, I.MGET_IA, I.MSET_IA, ValueType.INT_ARRAY),
    LONG_ARRAY(I.OGET_LA, I.OSET_LA, I.MGET_LA, I.MSET_LA, ValueType.LONG_ARRAY),
    STRING_ARRAY(I.OGET_TA, I.OSET_TA, I.MGET_TA, I.MSET_TA, ValueType.STRING_ARRAY),
    OBJECT_ARRAY(I.OGET_OA, I.OSET_OA, I.MGET_OA, I.MSET_OA, ValueType.OBJECT_ARRAY);

    fun pushValue(image: FrameImage) = type.pushValue(image)
    fun checkValue(kit: BytecodeTestKit, x: McvmObject) = type.checkValue(kit, x)
}

/**
 * 配列命令の組（要件 8.1–8.9）。値は要素の読み書きに使う見本の値で、[checkValue] で読み出した値を確かめる。
 *
 * パック形式（Z / C / B / S）は格納の変換が分かる値を使う（Byte の 0xFF は -1 で読める、Char の -1 は 0xFFFF で読める）。
 */
private enum class ArrayKind(val anew: Int, val aget: Int, val aset: Int, val asize: Int, val dup: Int) {
    BOOLEAN(I.ANEW_Z, I.AGET_Z, I.ASET_Z, I.ASIZE_Z, I.DUP_IA),
    CHAR(I.ANEW_C, I.AGET_C, I.ASET_C, I.ASIZE_C, I.DUP_IA),
    BYTE(I.ANEW_B, I.AGET_B, I.ASET_B, I.ASIZE_B, I.DUP_IA),
    SHORT(I.ANEW_S, I.AGET_S, I.ASET_S, I.ASIZE_S, I.DUP_IA),
    INT(I.ANEW_I, I.AGET_I, I.ASET_I, I.ASIZE_I, I.DUP_IA),
    LONG(I.ANEW_L, I.AGET_L, I.ASET_L, I.ASIZE_L, I.DUP_LA),
    STRING(I.ANEW_T, I.AGET_T, I.ASET_T, I.ASIZE_T, I.DUP_TA),
    OBJECT(I.ANEW_O, I.AGET_O, I.ASET_O, I.ASIZE_O, I.DUP_OA);

    /** 書き込む値を積む。Object は何も積まない（引数 `x` を使う）。 */
    fun pushValue(image: FrameImage) = with(image) {
        when (this@ArrayKind) {
            BOOLEAN -> constInt(1)
            CHAR -> constInt(-1)
            BYTE -> constInt(0xFF)
            SHORT -> constInt(0x1_8000)
            INT -> constInt(Int.MIN_VALUE)
            LONG -> constLong(Long.MAX_VALUE)
            STRING -> constText("要素")
            OBJECT -> Unit
        }
    }

    /** 読み出した値を確かめる。 */
    fun checkValue(kit: BytecodeTestKit, x: McvmObject) {
        when (this) {
            BOOLEAN -> kit.popInts() shouldBe listOf(1)
            CHAR -> kit.popInts() shouldBe listOf(0xFFFF)
            BYTE -> kit.popInts() shouldBe listOf(-1)
            SHORT -> kit.popInts() shouldBe listOf(-32_768)
            INT -> kit.popInts() shouldBe listOf(Int.MIN_VALUE)
            LONG -> kit.popLongs() shouldBe listOf(Long.MAX_VALUE)
            STRING -> kit.popStrings() shouldBe listOf<String?>("要素")
            OBJECT -> kit.popObjects() shouldBe listOf<McvmObject?>(x)
        }
    }
}

/** 8 種のスタックごとの複製・破棄・null・null 判定の命令（要件 3.8, 9.1, 9.2, 10.7）。 */
private enum class StackKind(val dup: Int, val drop: Int, val nullOp: Int?, val isNull: Int?, val type: ValueType) {
    INT(I.DUP_I, I.DROP_I, null, null, ValueType.INT),
    LONG(I.DUP_L, I.DROP_L, null, null, ValueType.LONG),
    STRING(I.DUP_T, I.DROP_T, I.NULL_T, I.ISNULL_T, ValueType.STRING),
    OBJECT(I.DUP_O, I.DROP_O, I.NULL_O, I.ISNULL, ValueType.OBJECT),
    INT_ARRAY(I.DUP_IA, I.DROP_IA, I.NULL_IA, I.ISNULL_IA, ValueType.INT_ARRAY),
    LONG_ARRAY(I.DUP_LA, I.DROP_LA, I.NULL_LA, I.ISNULL_LA, ValueType.LONG_ARRAY),
    STRING_ARRAY(I.DUP_TA, I.DROP_TA, I.NULL_TA, I.ISNULL_TA, ValueType.STRING_ARRAY),
    OBJECT_ARRAY(I.DUP_OA, I.DROP_OA, I.NULL_OA, I.ISNULL_OA, ValueType.OBJECT_ARRAY);

    fun pushValue(image: FrameImage) = type.pushValue(image)

    /** 見本の値と区別できる別の値を積む（`drop` で消える側）。 */
    fun pushOther(image: FrameImage) = with(image) {
        when (this@StackKind) {
            INT -> constInt(99)
            LONG -> constLong(99L)
            STRING -> constText("別")
            else -> append(nullOp ?: error("null 命令がありません: ${this@StackKind}"))
        }
    }

    /** このスタックの値を [count] 個取り出す（底から順）。 */
    fun popAll(kit: BytecodeTestKit, count: Int): List<Any?> = with(kit.vm) {
        List(count) {
            when (this@StackKind) {
                INT -> popInt()
                LONG -> popLong()
                STRING -> popString()
                OBJECT -> popObject()
                INT_ARRAY -> popIntArray()
                LONG_ARRAY -> popLongArray()
                STRING_ARRAY -> popStringArray()
                OBJECT_ARRAY -> popObjectArray()
            }
        }.asReversed()
    }

    /** 取り出した [value] が見本の値（Object は [x]、配列は要素数 3）であることを確かめる。 */
    fun assertValue(value: Any?, x: McvmObject) {
        when (this) {
            INT -> value shouldBe -5
            LONG -> value shouldBe Long.MIN_VALUE + 5
            STRING -> value shouldBe "値"
            OBJECT -> assertSame(x, value)
            INT_ARRAY -> assertNotNull(value as? IntArray).size shouldBe 3
            LONG_ARRAY -> assertNotNull(value as? LongArray).size shouldBe 3
            STRING_ARRAY -> assertNotNull(value as? Array<*>).size shouldBe 3
            OBJECT_ARRAY -> assertNotNull(value as? Array<*>).size shouldBe 3
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// 補助
// ---------------------------------------------------------------------------------------------------------------------

/** クラスモデルのインスタンスでない [McvmObject]（上流の FOREIGN_OBJECT を起こす）。 */
private class ForeignObject : McvmObject()

/** 期待値との一致を確かめる。 */
private infix fun <T> T.shouldBe(expected: T) = assertEquals(expected, this)

/**
 * [build] の後に `ret` を置いた関数 [signature] を登録し、[args] を積んで実行する。
 *
 * [holders] は 7 種のホルダーすべての大きさ。
 */
private fun BytecodeTestKit.exec(
    signature: String = BytecodeTestKit.TEST,
    varSize: Int = 0,
    holders: Int = 0,
    args: BytecodeTestKit.Args.() -> Unit = {},
    build: FrameImage.() -> Unit,
) {
    function(signature, varSize, holders, holders, holders, holders, holders, holders, holders) {
        build()
        append(I.RET)
    }
    run(signature, args)
}

/** 親 `test.Base` と子 `test.Child` を登録する。どちらもコンストラクター `()` と、1 / 2 を返すメソッド `who()I` を持つ。 */
private fun BytecodeTestKit.defineHierarchy() {
    val base = vm.createClass("test.Base")
    val child = vm.createClass("test.Child", base)
    for ((cls, value) in listOf(base to 1, child to 2)) {
        function("()", owner = cls) { append(I.DROP_O, I.RET) }
        function("who()I", owner = cls) {
            append(I.DROP_O)
            constInt(value)
            append(I.RET)
        }
    }
}

/** VM 全体の現在の try の記録数を積むネイティブ関数 `marks()I` を登録する。 */
private fun BytecodeTestKit.installMarks() = native("marks()I") { it.pushInt(it.liveMarks()) }

/**
 * VM 全体の現在の try の記録数。記録を 1 つ作ってその番号（= 作る前の記録数）を読み、すぐに解放する（状態は変わらない）。
 * 上流に記録数を読む公開 API が無いため、公開の `markStacks` / `releaseStacks` で数える。
 */
private fun McvmMemory.liveMarks(): Int {
    val mark = try {
        markStacks()
    } catch (e: McvmMemoryException) {
        if (e.fault == MemoryFault.STACK_MARK_OVERFLOW) return config.maxStackMarks
        throw e
    }
    releaseStacks(mark)
    return mark.id
}

/** 命令 [op] とオペランド（可変長インデックス）を書き込む。 */
private fun FrameImage.op(op: Int, vararg indices: Int) {
    append(op)
    indices.forEach(::appendIndex)
}

/** `push_4` で Int [value] を積む命令を書き込む。 */
private fun FrameImage.constInt(value: Int) {
    append(I.PUSH_4)
    appendConst4(value)
}

/** Float [value] のビット列を積む命令を書き込む。 */
private fun FrameImage.constFloat(value: Float) = constInt(value.toBits())

/** Long プールに [value] を足し、`long` で積む命令を書き込む。 */
private fun FrameImage.constLong(value: Long) = op(I.LONG, addLongPool(value))

/** Double [value] のビット列を積む命令を書き込む。 */
private fun FrameImage.constDouble(value: Double) = constLong(value.toBits())

/** 文字列プールに [value] を足し、`string` で積む命令を書き込む。 */
private fun FrameImage.constText(value: String) = op(I.STRING, addStringPool(value))

/** テスト用クラス `test.Test` の関数 [signature] を `fun` で呼ぶ命令を書き込む。 */
private fun FrameImage.callTest(signature: String) = op(I.FUN, addClassPool("^test.Test"), addSignaturePool(signature))

/** 例外テーブルの 1 項目の始点・終点・ハンドラーのアンカー番号と項目番号。 */
private class TryEntry(val start: Int, val end: Int, val handler: Int, val index: Int)

/** 未配置のアンカー 3 つで例外テーブルの項目を 1 つ足す（位置は後で `placeAnchor` で置く）。 */
private fun FrameImage.tryEntry(): TryEntry {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    return TryEntry(start, end, handler, addExceptionHandler(start, end, handler))
}
