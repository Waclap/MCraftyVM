// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * `src_with` / `src_withd`（0xF2, 0xF3）を実行し、修飾文字列を展開した反復要素を source スタックに積む
 * （要件 1.1, 1.2, 2.6–2.8, 6.8）。
 *
 * - `src_with` は String スタックから取り出した文字列（null なら null 参照）を、固定でない文字列として展開する。
 * - `src_withd` は文字列プールの [index] 番（範囲外なら不正コード）を、固定の文字列として展開する。
 *
 * 失敗したときは何も積まない（[VmSourceStack.expand] の契約）。
 *
 * @param op 実行する命令の opcode。
 * @param index オペランド `$0`（無ければ 0）。
 * @param function 実行中の関数（プールの参照と発生位置の記録に使う）。
 * @param instrStart 命令の先頭位置（発生位置の記録に使う）。
 * @throws VmThrow 命令が例外で終了したとき。
 */
internal fun Mcvm.execSourceWith(op: Int, index: Int, function: FrameImage, instrStart: Int) {
    when (op) {
        I.SRC_WITH -> {
            val modifiers = popString()
                ?: throw VmThrow(newException(BuiltinExceptionKind.NULL_POINTER, "null source modifiers", function, instrStart))
            expandTranslated(modifiers, fixed = false, function, instrStart)
        }
        I.SRC_WITHD -> expandTranslated(pooledString(index, function, instrStart), fixed = true, function, instrStart)
        else -> error("not a source expansion instruction: $op") // 主ループは 2 命令だけを委ねるので到達しない
    }
}

/**
 * `src_next`（0xF4）の本体。一番上の反復要素を次の source へ切り替える（要件 3.1, 3.2, 3.9, 3.10）。
 *
 * アンカーの番号の検査と `pc` の変更は主ループが行う。
 *
 * @return 切り替えたら true。次の source が無く、反復要素を取り除いたら false（主ループがアンカーへ移る）。
 * @throws VmThrow 一番上が反復要素でないとき（不正コード。source スタックは変えない）。
 */
internal fun Mcvm.advanceSource(function: FrameImage, instrStart: Int): Boolean =
    requireIteration(I.SRC_NEXT, function, instrStart).advance()

/**
 * `src_pop`（0xF5）の本体。一番上の反復要素を、残りの source の有無によらず取り除く（要件 4.1, 4.2）。
 *
 * @throws VmThrow 一番上が反復要素でないとき（不正コード。source スタックは変えない）。
 */
internal fun Mcvm.popSourceIteration(function: FrameImage, instrStart: Int) =
    requireIteration(I.SRC_POP, function, instrStart).popIteration()

/** `src_next` / `src_pop` が対象にする反復要素の下限の深さ。これより上の反復要素だけを扱う。 */
private const val ITERATION_BASE = 0

/** 一番上が反復要素の source スタックを返す。そうでなければ、命令 [op] の名前を含む不正コードを投げる（要件 3.9, 4.2）。 */
private fun Mcvm.requireIteration(op: Int, function: FrameImage, instrStart: Int): VmSourceStack {
    val sources = sourceStack
    if (sources != null && sources.hasIterationAbove(ITERATION_BASE)) return sources
    val message = "${McvmInstructionSet.nameOf(op)} without a source iteration on top of the source stack"
    throw VmThrow(newException(BuiltinExceptionKind.INVALID_CODE, message, function, instrStart))
}

/**
 * [modifiers] を展開し、失敗をコマンドの実行と同じ規則（[translateCommandFailure]）で変換する（要件 2.6, 6.8）。
 *
 * 実行器が無ければ `run` と同じコマンド失敗、実行器が展開に対応していなければ（[Mcvm.sourceStack] が null）
 * 対応していないことを示すコマンド失敗にする。
 *
 * @throws VmThrow 展開できなかったとき。
 */
private fun Mcvm.expandTranslated(modifiers: String, fixed: Boolean, function: FrameImage, instrStart: Int) {
    requireCommandExecutor(modifiers, function, instrStart)
    val sources = sourceStack ?: throw VmThrow(
        newException(
            BuiltinExceptionKind.COMMAND,
            "command executor does not support source modifiers: $modifiers",
            function,
            instrStart,
        ),
    )
    try {
        sources.expand(modifiers, fixed)
    } catch (e: Throwable) {
        throw translateCommandFailure(e, modifiers, function, instrStart)
    }
}
