// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.AllocationMeter
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.getInt
import net.waclap.mcvm.model.getObject
import net.waclap.mcvm.model.set
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 命令の実行による確保量の検証（要件 2.8、design の Testing Strategy の `InterpreterAllocationTest`）。
 *
 * 要件 2.8 は「値を新しく作る命令と、通常関数の呼び出しによるフレームの生成以外では、命令の実行のために新しいオブジェクトを
 * 確保しない」。ここでは次を確かめる。
 *
 * - 値を作らない命令（算術・分岐・ホルダー・フィールド命令と `try` / `tryend`）のループの確保量が 0。
 * - `src_next` による source の切り替えのくり返しの確保量が 0（vm-source-instructions 要件 3.10）。
 * - source スタックを設置した VM での `try` / `tryend` のくり返しの確保量が 0（同 要件 5.7）。
 * - `srund` のくり返しの確保量が、コマンドが成功しても、保護する失敗で終わっても 0（VM の例外オブジェクトも作らない）。
 * - バイトコード内の `fun` / `method` による通常関数の呼び出し 1 回あたりの確保がフレーム 1 個（[MAX_FRAME_BYTES] 以内）。
 * - Kotlin からの入口の呼び出し 1 回あたりの確保も、入口の関数のフレーム 1 個だけ（ネイティブ関数ならフレームも作らず 0）。
 *
 * ループの確保量は、1 回の呼び出しの中でカウントダウンにより本体を [LOOP_COUNT] 回繰り返して測る（入口のフレームを
 * 計測に含めないため）。0 の許容値は既存の確保量テストの慣例どおり [LOOP_COUNT] 回あたり [ZERO_TOLERANCE] バイト以下
 * （計測そのもののぶれを吸収する）。
 */
class InterpreterAllocationTest {

    // ---- 値を作らない命令のループ（要件 2.8） ----

    @Test
    fun `a loop of non-allocating instructions does not allocate`() {
        val kit = BytecodeTestKit(Mcvm.create(maxInstruction = Int.MAX_VALUE))
        val vm = kit.vm
        kit.function(
            "loop(I;^test.Test)",
            varSize = 3, longHolderSize = 1, stringHolderSize = 1, objectHolderSize = 1,
        ) {
            val cls = addClassPool("^test.Test")
            val longValue = addLongPool(1L shl 40)
            val doubleValue = addLongPool(1.5.toBits())
            val text = addStringPool("text")
            // 例外テーブルの項目 2 つ（範囲は空。try / tryend が記録を作る対象として使うだけ）
            repeat(2) {
                val anchor = createAnchor()
                placeAnchor(anchor)
                addExceptionHandler(anchor, anchor, anchor)
            }
            val loop = createAnchor()
            val skip = createAnchor()
            val end = createAnchor()
            placeAnchor(loop)
            append(I.DUP_I, I.SETF)
            op(I.JEL, end)
            // 算術（Int・Long・Float・Double とビット演算・変換）
            append(I.PUSH_1, 3, I.PUSH_1, 4, I.IADD, I.PUSH_1, 5, I.IMUL, I.PUSH_1, 2, I.IDIV, I.PUSH_1, 3, I.IREM)
            append(I.PUSH_1, 1, I.ISHL, I.INEG, I.IABS, I.DROP_I)
            op(I.LONG, longValue); append(I.DUP_L, I.LADD, I.DUP_L, I.LMUL, I.PUSH_1, 7, I.LSHR, I.L2I, I.DROP_I)
            append(I.PUSH_4); appendConst4(1.25f.toBits())
            append(I.DUP_I, I.FMUL, I.DUP_I, I.FADD, I.FNEG, I.F2D, I.D2I, I.DROP_I)
            op(I.LONG, doubleValue); append(I.DUP_L, I.DDIV, I.DABS, I.D2L, I.DROP_L)
            // 比較と分岐（分岐しない jif と、分岐する jmp）
            append(I.PUSH_1, 1, I.PUSH_1, 2, I.ICMP, I.FG, I.SETF)
            op(I.JIF, end)
            op(I.JMP, skip)
            append(I.PUSH_1, 0) // 到達しない
            placeAnchor(skip)
            // ホルダーと変数リスト
            append(I.PUSH_1, 7); op(I.STORE, 0); op(I.LOAD, 0); op(I.STORE, 1); op(I.LOAD, 1); append(I.DROP_I)
            // pop_* が積んだホルダー番号を Var[2] に保存し、push_* は Var[2] 番のホルダーを読む
            op(I.LONG, longValue); op(I.POP_L, 0); op(I.STORE, 2); op(I.PUSH_L, 2); append(I.DROP_L)
            op(I.STRING, text); op(I.POP_T, 0); op(I.STORE, 2); op(I.PUSH_T, 2); append(I.DROP_T)
            append(I.DUP_O); op(I.POP_O, 0); op(I.STORE, 2); op(I.PUSH_O, 2); append(I.DROP_O)
            // フィールドとクラスメンバー（Int フィールド 0 を 1 へ写し、Long メンバー 0 を読んで書き戻す）
            append(I.DUP_O); op(I.OGET_I, 0)
            append(I.DUP_O); op(I.OSET_I, 1)
            append(I.DUP_O, I.DUP_O); op(I.OSET_O, 2)
            append(I.DUP_O); op(I.OGET_O, 2); append(I.DROP_O)
            op(I.MGET_L, cls, 0); op(I.MSET_L, cls, 0)
            // try / tryend（入れ子・記録の無い tryend・tryend を通らない再実行）
            op(I.TRY, 0); op(I.TRY, 1); op(I.TRYEND, 1); op(I.TRYEND, 1); op(I.TRY, 1); op(I.TRY, 0); op(I.TRYEND, 0)
            // カウントダウン
            append(I.PUSH_1, 1, I.ISUB)
            op(I.JMP, loop)
            placeAnchor(end)
            append(I.DROP_I, I.DROP_O, I.RET)
        }
        kit.confirm()
        val obj = kit.testClass.newInstance()
        obj[0] = 12_345
        kit.testClass[0] = 99L
        val bytes = AllocationMeter.allocatedBytes(iterations = 1, warmup = LOOP_WARMUP) {
            vm.pushInt(LOOP_COUNT)
            vm.pushObject(obj)
            kit.testClass("loop(I;^test.Test)")
        }
        // ループを本当に回した（フィールドとメンバーの読み書きが行われた）こと
        kit.assertDepths()
        assertEquals(12_345, obj.getInt(1))
        assertSame(obj, obj.getObject(2))
        assertEquals(99L, kit.testClass.getLong(0))
        assertTrue(bytes <= ZERO_TOLERANCE, "allocated $bytes bytes for $LOOP_COUNT iterations")
    }

    @Test
    fun `a loop of src_next does not allocate`() {
        val kit = BytecodeTestKit(Mcvm.create(maxInstruction = Int.MAX_VALUE))
        val sources = FakeVmSourceStack().apply {
            recording = false
            push("server")
            expansions["as @a"] = List(LOOP_COUNT) { "alice" }
        }
        kit.vm.installCommandExecutor(RecordingCommandExecutor(), { _, _ -> 0 }, sources)
        // 展開そのものは一覧を確保するため、同じ展開をしてすぐに取り除く関数との差を見る
        kit.function("expandOnly()") {
            op(I.SRC_WITHD, addStringPool("as @a"))
            append(I.SRC_POP, I.RET)
        }
        kit.function("loop()I", varSize = 1) {
            val loop = createAnchor()
            val end = createAnchor()
            append(I.PUSH_1, 0); op(I.STORE, 0)
            op(I.SRC_WITHD, addStringPool("as @a"))
            placeAnchor(loop)
            op(I.SRC_NEXT, end)
            append(I.INC, 0); appendIndex(0)
            op(I.JMP, loop)
            placeAnchor(end)
            op(I.LOAD, 0)
            append(I.RET)
        }
        kit.confirm()
        var iterations = 0
        val loopBytes = AllocationMeter.allocatedBytes(iterations = 1, warmup = LOOP_WARMUP) {
            kit.testClass("loop()I")
            iterations = kit.vm.popInt()
        }
        val expandBytes = AllocationMeter.allocatedBytes(iterations = 1, warmup = LOOP_WARMUP) { kit.testClass("expandOnly()") }
        assertEquals(LOOP_COUNT, iterations)
        assertEquals(1, sources.depth)
        assertTrue(
            loopBytes <= expandBytes + ZERO_TOLERANCE,
            "loop: $loopBytes bytes, expansion only: $expandBytes bytes for $LOOP_COUNT iterations",
        )
    }

    @Test
    fun `a loop of try with a source stack does not allocate`() {
        val kit = BytecodeTestKit(Mcvm.create(maxInstruction = Int.MAX_VALUE))
        val sources = FakeVmSourceStack().apply {
            recording = false
            push("server")
        }
        kit.vm.installCommandExecutor(RecordingCommandExecutor(), { _, _ -> 0 }, sources)
        kit.function("loop(I)") {
            repeat(2) {
                val anchor = createAnchor()
                placeAnchor(anchor)
                addExceptionHandler(anchor, anchor, anchor)
            }
            val loop = createAnchor()
            val end = createAnchor()
            placeAnchor(loop)
            append(I.DUP_I, I.SETF)
            op(I.JEL, end)
            op(I.TRY, 0); op(I.TRY, 1); op(I.TRYEND, 1); op(I.TRY, 0)
            append(I.PUSH_1, 1, I.ISUB)
            op(I.JMP, loop)
            placeAnchor(end)
            append(I.DROP_I, I.RET)
        }
        kit.confirm()
        val bytes = AllocationMeter.allocatedBytes(iterations = 1, warmup = LOOP_WARMUP) {
            kit.vm.pushInt(LOOP_COUNT)
            kit.testClass("loop(I)")
        }
        kit.assertDepths()
        assertEquals(1, sources.depth)
        assertTrue(bytes <= ZERO_TOLERANCE, "allocated $bytes bytes for $LOOP_COUNT iterations")
    }

    @Test
    fun `a loop of successful srund does not allocate`() = assertSafeCommandLoopDoesNotAllocate { 1 }

    @Test
    fun `a loop of protected srund failures creates no exception object`() {
        val failure = McvmCommandException.lightweight("failed") // 例外の生成を計測に含めないよう、使い回す
        assertSafeCommandLoopDoesNotAllocate { throw failure }
    }

    /** [command] を実行器として `srund` を [LOOP_COUNT] 回くり返し、確保しないことを確かめる。 */
    private fun assertSafeCommandLoopDoesNotAllocate(command: () -> Int) {
        val kit = BytecodeTestKit(Mcvm.create(maxInstruction = Int.MAX_VALUE))
        var calls = 0
        kit.vm.commandExecutor = McvmCommandExecutor {
            calls++
            command()
        }
        kit.function("loop(I)") {
            val text = addStringPool("say hi")
            val loop = createAnchor()
            val end = createAnchor()
            placeAnchor(loop)
            append(I.DUP_I, I.SETF)
            op(I.JEL, end)
            op(I.SRUND, text)
            append(I.PUSH_1, 1, I.ISUB)
            op(I.JMP, loop)
            placeAnchor(end)
            append(I.DROP_I, I.RET)
        }
        kit.confirm()
        val bytes = AllocationMeter.allocatedBytes(iterations = 1, warmup = LOOP_WARMUP) {
            calls = 0
            kit.vm.pushInt(LOOP_COUNT)
            kit.testClass("loop(I)")
        }
        assertEquals(LOOP_COUNT, calls)
        kit.assertDepths()
        assertTrue(bytes <= ZERO_TOLERANCE, "allocated $bytes bytes for $LOOP_COUNT iterations")
    }

    // ---- 通常関数の呼び出し（要件 2.8, 11.7） ----

    @Test
    fun `a fun call allocates only one frame per call`() = assertOneFramePerCall(byMethod = false)

    @Test
    fun `a method call allocates only one frame per call`() = assertOneFramePerCall(byMethod = true)

    /**
     * 1 回の入口の呼び出しの中で、通常関数 `leaf()` の呼び出しを [LOOP_COUNT] 回実行したときの確保量が、
     * `leaf()` のフレームを [LOOP_COUNT] 回だけ直接作って破棄したときの確保量（フレーム 1 個 × 回数。1 個あたり
     * [MAX_FRAME_BYTES] 以内）を超えないことを確かめる（要件 2.8）。
     *
     * [byMethod] なら `dup_o` で複製したレシーバーに対する `method`（呼び出し先がレシーバーを取り除く）、
     * そうでなければ `fun` で呼ぶ。呼び出し先は何もせずに `ret` で戻る。
     */
    private fun assertOneFramePerCall(byMethod: Boolean) {
        val kit = BytecodeTestKit(Mcvm.create(maxInstruction = Int.MAX_VALUE))
        val vm = kit.vm
        val leaf = kit.function(LEAF) {
            if (byMethod) append(I.DROP_O)
            append(I.RET)
        }
        kit.function("callLoop(I;^test.Test)") {
            val loop = createAnchor()
            val end = createAnchor()
            placeAnchor(loop)
            append(I.DUP_I, I.SETF)
            op(I.JEL, end)
            if (byMethod) {
                append(I.DUP_O)
                op(I.METHOD, addSignaturePool(LEAF))
            } else {
                op(I.FUN, addClassPool("^test.Test"), addSignaturePool(LEAF))
            }
            append(I.PUSH_1, 1, I.ISUB)
            op(I.JMP, loop)
            placeAnchor(end)
            append(I.DROP_I, I.DROP_O, I.RET)
        }
        kit.confirm()
        val obj = kit.testClass.newInstance()
        val callBytes = AllocationMeter.allocatedBytes(iterations = 1, warmup = LOOP_WARMUP) {
            vm.pushInt(LOOP_COUNT)
            vm.pushObject(obj)
            kit.testClass("callLoop(I;^test.Test)")
        }
        kit.assertDepths()
        assertEquals(0, vm.frameDepth)
        val frameBytes = vm.frameOnlyBytes(leaf, LOOP_COUNT)
        val message = "calls: $callBytes bytes (${callBytes.toDouble() / LOOP_COUNT} bytes per call), " +
            "frames only: $frameBytes bytes for $LOOP_COUNT calls"
        assertTrue(frameBytes <= LOOP_COUNT.toLong() * MAX_FRAME_BYTES, message)
        assertTrue(callBytes <= frameBytes + ZERO_TOLERANCE, message)
    }

    /** [image] のフレームだけを [count] 回作って破棄したときの確保量（= フレーム 1 個 × 回数）。 */
    private fun Mcvm.frameOnlyBytes(image: FrameImage, count: Int): Long =
        AllocationMeter.allocatedBytes(count, ENTRY_WARMUP) {
            createFrame(image)
            destroyFrame()
        }

    // ---- Kotlin からの入口（要件 2.8, 2.1, 18.2） ----
    //
    // 入口の呼び出し 1 回ごとの確保（約 64 バイト）は、入口の関数の実行のために作るフレーム 1 個（vm-memory の `Frame`）
    // そのものである。同じ関数のフレームを直接作って破棄したときの確保量と一致し、フレームを作らないネイティブ関数の入口では 0 になる。
    // 活性化の基準位置・引数の個数の取得・try / catch / finally の後始末は確保しない（可変長引数・ボクシング・ラムダ等も無い）。

    @Test
    fun `an entry call allocates only the frame of the entry function`() {
        val kit = BytecodeTestKit()
        val vm = kit.vm
        val image = kit.function { append(I.RET) }
        kit.confirm()
        val signature = vm.signature(BytecodeTestKit.TEST)
        val entryBytes = AllocationMeter.allocatedBytes(ENTRY_CALLS, ENTRY_WARMUP) { kit.testClass(signature) }
        val frameBytes = vm.frameOnlyBytes(image, ENTRY_CALLS)
        val message = "entry: $entryBytes bytes, frames only: $frameBytes bytes for $ENTRY_CALLS calls"
        assertTrue(frameBytes <= ENTRY_CALLS.toLong() * MAX_FRAME_BYTES, message)
        assertTrue(entryBytes <= frameBytes + ZERO_TOLERANCE, message)
        assertEquals(0, vm.frameDepth)
    }

    @Test
    fun `an entry call to a native function does not allocate`() {
        val kit = BytecodeTestKit()
        var calls = 0
        kit.native(BytecodeTestKit.TEST) { calls++ }
        kit.confirm()
        val signature = kit.vm.signature(BytecodeTestKit.TEST)
        val bytes = AllocationMeter.allocatedBytes(ENTRY_CALLS, ENTRY_WARMUP) { kit.testClass(signature) }
        assertEquals(ENTRY_CALLS + ENTRY_WARMUP, calls)
        assertTrue(bytes <= ZERO_TOLERANCE, "allocated $bytes bytes for $ENTRY_CALLS entry calls")
    }

    private companion object {
        /** ループ本体の繰り返し回数。 */
        const val LOOP_COUNT = 100_000

        /** ループを含む入口の呼び出しのウォームアップ回数（1 回で [LOOP_COUNT] 回回るので少なくてよい）。 */
        const val LOOP_WARMUP = 20

        /** 入口の呼び出しの計測回数とウォームアップ回数。 */
        const val ENTRY_CALLS = 100_000
        const val ENTRY_WARMUP = 20_000

        /** 確保量 0 の許容値（計測のぶれ。既存の確保量テストの慣例）。 */
        const val ZERO_TOLERANCE = 4096L

        /** フレーム 1 個の確保量の上限（vm-memory の `FrameAllocationTest` と同じ値）。 */
        const val MAX_FRAME_BYTES = 100L

        /** 呼び出し先のシグネチャ。 */
        const val LEAF = "leaf()"
    }
}

/** 命令 [op] とオペランド（可変長インデックス）を書き込む。 */
private fun FrameImage.op(op: Int, vararg indices: Int) {
    append(op)
    indices.forEach(::appendIndex)
}
