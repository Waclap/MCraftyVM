// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmPhaseException
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * コマンド実行命令（`run` / `eval` / `rund` / `evald` / `runall`。0xD2〜0xD6）と、その失敗を保護する版
 * （`srun` / `seval` / `srund` / `sevald` / `srunall`。0xF6〜0xFA）を実行する（要件 13.3–13.8）。
 *
 * 主ループの第 1 段の `when` から委ねられる第 2 段。`rund` / `evald` / `runall` の `$0` は主ループが解読して [index] に渡す
 * （`run` / `eval` では 0）。
 *
 * - `run` / `eval` は String スタックから取り出した文字列、`rund` / `evald` は文字列プールの [index] 番を実行する（要件 13.3）。
 *   結果は `eval` / `evald` だけが Int スタックに積む（要件 13.4）。
 * - `runall` はコマンド配列の [index] 番を先頭から順に実行し、結果を捨てる。失敗した時点で残りは実行しない（要件 13.5, 13.7）。
 *   命令の数は 1 として数える（主ループが命令ごとに 1 回数える）。
 * - 取り出したコマンドが null なら null 参照（要件 13.8）、プール・コマンド配列の番号が範囲外なら不正コード（要件 2.4）。
 * - 実行器が無い・実行器が失敗した場合は [executeCommandTranslated] がコマンド失敗にする（要件 13.6, 13.7, 18.12）。
 * - `rund` / `evald` / `runall`（配列の各コマンド）はバイトコードに固定の文字列として、`run` / `eval` は固定でない文字列として
 *   [executeCommandTranslated] に渡す（`fixed`。vm-command-parse-cache 要件 1.2, 2.1）。
 *
 * 保護版の命令は、オペランドの扱い・失敗の種類・`fixed` が、先頭の `s` を除いた命令と同じで、実行だけを
 * [executeCommandProtected] に任せる。保護した失敗では、`seval` / `sevald` は 0 を積み、`srunall` は残りのコマンドを続ける。
 * 保護しない失敗は例外になり、`srunall` もその時点で終わる。結果を積むのは保護の外なので、Int スタックの溢れは `eval` と同じ例外になる。
 *
 * コマンドの実行は実行器の処理に比べて軽いため、プール・コマンド配列は主ループでキャッシュせず、この命令の中で [function] から読む。
 *
 * @param op 実行する命令の opcode。
 * @param index オペランド `$0`（無ければ 0）。
 * @param function 実行中の関数（プールの参照と発生位置の記録に使う）。
 * @param instrStart 命令の先頭位置（発生位置の記録に使う）。
 * @throws VmThrow 命令が例外で終了したとき。
 */
internal fun Mcvm.execCommand(op: Int, index: Int, function: FrameImage, instrStart: Int) {
    when (op) {
        I.RUN -> executeCommandTranslated(popCommand(function, instrStart), function, instrStart)
        I.EVAL -> pushInt(executeCommandTranslated(popCommand(function, instrStart), function, instrStart))
        I.RUND -> executeCommandTranslated(pooledString(index, function, instrStart), function, instrStart, fixed = true)
        I.EVALD -> pushInt(executeCommandTranslated(pooledString(index, function, instrStart), function, instrStart, fixed = true))
        I.RUNALL -> for (command in commandArray(index, function, instrStart)) {
            executeCommandTranslated(command, function, instrStart, fixed = true)
        }
        I.SRUN -> executeCommandProtected(popCommand(function, instrStart), function, instrStart, fixed = false)
        I.SEVAL -> pushInt(executeCommandProtected(popCommand(function, instrStart), function, instrStart, fixed = false))
        I.SRUND -> executeCommandProtected(pooledString(index, function, instrStart), function, instrStart, fixed = true)
        I.SEVALD -> pushInt(executeCommandProtected(pooledString(index, function, instrStart), function, instrStart, fixed = true))
        I.SRUNALL -> for (command in commandArray(index, function, instrStart)) {
            executeCommandProtected(command, function, instrStart, fixed = true)
        }
        else -> error("not a command instruction: $op") // 主ループはコマンド命令だけを委ねるので到達しない
    }
}

/**
 * Kotlin から [command] を実行し、結果を返す（要件 13.9, 18.8）。[Mcvm.run] の本体。
 *
 * 確定前は実行器を呼ばずに [IllegalStateException] を投げる（API の誤用。[McvmRuntimeException] にはしない）。
 * 確定後は活性化を作らず（命令の数・tick の判定・スタックに触れない）、実行器で実行する。
 * 失敗は [VmThrow] として投げ、[Mcvm.run] が [McvmRuntimeException] に変換する。発生位置は無い（null / -1）。
 * [command] は固定でない文字列として実行する（`fixed` = false。vm-command-parse-cache 要件 2.1）。
 *
 * @throws IllegalStateException 確定前のとき。
 * @throws VmThrow 実行器が無いとき、または実行が失敗したとき。
 */
internal fun Mcvm.runCommandFromKotlin(command: String): Int {
    if (!isConfirmed) throw McvmPhaseException("MCrafty VM is not confirmed yet: run($command)")
    return executeCommandTranslated(command)
}

/** String スタックからコマンドを取り出す。null なら null 参照の組み込み例外（要件 13.8）。 */
private fun Mcvm.popCommand(function: FrameImage, instrStart: Int): String =
    popString() ?: throw VmThrow(newException(BuiltinExceptionKind.NULL_POINTER, "null command", function, instrStart))

/** 文字列プールの [index] 番の文字列。範囲外なら不正コードの組み込み例外（要件 2.4, 13.3）。`src_withd` と共用する。 */
internal fun Mcvm.pooledString(index: Int, function: FrameImage, instrStart: Int): String {
    val pool = function.stringPool
    if (index !in pool.indices) throw outOfRange("string pool", index, pool.size, function, instrStart)
    return pool[index]
}

/** コマンド配列の [index] 番。範囲外なら不正コードの組み込み例外。 */
private fun Mcvm.commandArray(index: Int, function: FrameImage, instrStart: Int): Array<String> {
    val arrays = function.commandArrays
    if (index !in arrays.indices) throw outOfRange("command array", index, arrays.size, function, instrStart)
    return arrays[index]
}

/** プール・コマンド配列の番号 [index] が範囲外であることを示す不正コード例外（要件 2.4）。 */
private fun Mcvm.outOfRange(pool: String, index: Int, size: Int, function: FrameImage, instrStart: Int): VmThrow = VmThrow(
    newException(BuiltinExceptionKind.INVALID_CODE, "$pool index $index out of range for size $size", function, instrStart),
)
