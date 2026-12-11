// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.assertEquals
import kotlin.test.assertSame
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 数値命令のテスト用キット: 1 命令と `ret` だけの関数を命令ごとに登録し、引数を変えて何度も実行する。
 *
 * 関数のシグネチャは `<命令名>(I;…;L;…)` で、Int の引数を [ints] 個、Long の引数を [longs] 個取る。
 *
 * @param ops 登録する命令と、その Int / Long の引数の数。
 */
class NumericOpKit(ops: Map<Int, Pair<Int, Int>>) {
    val kit = BytecodeTestKit()
    private val functions = HashMap<Int, Pair<String, FrameImage>>()

    init {
        for ((op, arity) in ops) {
            val (ints, longs) = arity
            val params = List(ints) { "I" } + List(longs) { "L" }
            val signature = "${McvmInstructionSet.nameOf(op)}(${params.joinToString(";")})"
            functions[op] = signature to kit.function(signature) { append(op, I.RET) }
        }
        kit.confirm()
    }

    private fun signatureOf(op: Int): String =
        functions[op]?.first ?: error("not registered: ${McvmInstructionSet.nameOf(op)}")

    /** [op] を Int の引数 [ints]、Long の引数 [longs]（どちらも底から順）で実行し、Int / Long スタックの全値を返す。 */
    fun run(op: Int, ints: IntArray = IntArray(0), longs: LongArray = LongArray(0)): Pair<List<Int>, List<Long>> {
        kit.run(signatureOf(op)) {
            int(*ints)
            long(*longs)
        }
        val result = kit.popInts() to kit.popLongs()
        kit.assertDepths()
        return result
    }

    /** Int を 1 つ積む [op] の結果。 */
    fun int(op: Int, ints: IntArray = IntArray(0), longs: LongArray = LongArray(0)): Int {
        val (i, l) = run(op, ints, longs)
        assertEquals(emptyList(), l, McvmInstructionSet.nameOf(op))
        assertEquals(1, i.size, McvmInstructionSet.nameOf(op))
        return i[0]
    }

    /** Long を 1 つ積む [op] の結果。 */
    fun long(op: Int, ints: IntArray = IntArray(0), longs: LongArray = LongArray(0)): Long {
        val (i, l) = run(op, ints, longs)
        assertEquals(emptyList(), i, McvmInstructionSet.nameOf(op))
        assertEquals(1, l.size, McvmInstructionSet.nameOf(op))
        return l[0]
    }

    /** [op] が [kind] の組み込み例外で終わり、発生位置が命令の関数の先頭で、スタックが空に戻ることを確認する。 */
    fun assertFails(
        op: Int,
        kind: BuiltinExceptionKind,
        ints: IntArray = IntArray(0),
        longs: LongArray = LongArray(0),
        vararg parts: String,
    ): McvmRuntimeException {
        val e = kit.runFailing(signatureOf(op)) {
            int(*ints)
            long(*longs)
        }
        kit.assertBuiltin(e, kind, *parts)
        assertSame(functions[op]?.second, e.originFunction, McvmInstructionSet.nameOf(op))
        assertEquals(0, e.originPc, McvmInstructionSet.nameOf(op))
        kit.assertDepths()
        return e
    }
}
