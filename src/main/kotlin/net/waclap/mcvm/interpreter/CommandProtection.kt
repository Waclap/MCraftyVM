// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.McvmPhaseException

/**
 * [command] を保護つきで実行し、結果を返す。保護する失敗（[isProtectedFailure]）なら、状態を復元して 0 を返す。
 *
 * 保護したときは、実行の直前に記録した状態へ、次の順で戻す。VM の例外オブジェクトは作らない。
 * 1. コマンドの処理が残したフレームを破棄する。
 * 2. 8 種の型別スタックの深さを合わせる。残された値は取り除き、取り出された分は 0（Int / Long）または null で補う。
 * 3. source スタックに残された要素を取り除く。途中で source スタックが置き換えられていれば、新しいものも設置時の深さまで戻す。
 * 4. 最初の発生位置の記録を戻す。
 *
 * 取り出された値と source、破棄されたフレームそのものは元に戻せない。
 * 記録は局所変数だけに置く。成功の経路で確保せず、記録数の上限がある `markStacks` も消費しない。
 *
 * 保護しない失敗では何も復元せず、既存のコマンド命令と同じ [translateCommandFailure] の結果を投げる。
 *
 * @param command 実行するコマンド。String スタックのオペランドは取り出し済みであること。
 * @param function 実行中の関数（発生位置の記録に使う）。
 * @param instrStart 命令の先頭位置（発生位置の記録に使う）。
 * @param fixed バイトコードに固定の文字列として書かれたコマンドなら true。
 * @throws VmThrow 実行器が無いとき、または保護しない失敗が起きたとき（この VM の打ち切りと [Error] はそのまま伝わる）。
 */
internal fun Mcvm.executeCommandProtected(
    command: String,
    function: McvmFunction,
    instrStart: Int,
    fixed: Boolean,
): Int {
    val executor = requireCommandExecutor(command, function, instrStart)
    val ints = stackDepth(StackType.INT)
    val longs = stackDepth(StackType.LONG)
    val strings = stackDepth(StackType.STRING)
    val objects = stackDepth(StackType.OBJECT)
    val intArrays = stackDepth(StackType.INT_ARRAY)
    val longArrays = stackDepth(StackType.LONG_ARRAY)
    val stringArrays = stackDepth(StackType.STRING_ARRAY)
    val objectArrays = stackDepth(StackType.OBJECT_ARRAY)
    val frames = frameDepth
    val sources = sourceStack
    val sourceDepth = sources?.depth ?: 0
    val savedOriginFunction = originFunction
    val savedOriginPc = originPc
    try {
        return dispatchCommand(executor, command, fixed)
    } catch (e: Throwable) {
        if (!isProtectedFailure(e)) throw translateCommandFailure(e, command, function, instrStart)
        while (frameDepth > frames) destroyFrame()
        resizeStack(StackType.INT, ints)
        resizeStack(StackType.LONG, longs)
        resizeStack(StackType.STRING, strings)
        resizeStack(StackType.OBJECT, objects)
        resizeStack(StackType.INT_ARRAY, intArrays)
        resizeStack(StackType.LONG_ARRAY, longArrays)
        resizeStack(StackType.STRING_ARRAY, stringArrays)
        resizeStack(StackType.OBJECT_ARRAY, objectArrays)
        sources?.rewind(sourceDepth)
        replacedSources(sources)?.rewind(sourceBase)
        originFunction = savedOriginFunction
        originPc = savedOriginPc
        return 0
    }
}

/**
 * 実行器の呼び出しから出た [e] が、保護する失敗なら true。保護するかどうかは、ここだけで決める。
 *
 * コードや設定の間違い（実行前の拒否・フェーズに合わない操作）、この VM の例外と打ち切り、JVM の [Error] は保護しない。
 * 別の VM の例外と打ち切り、実行の失敗、その他の例外は保護する。
 *
 * [CommandFailureKind.WRAPPED] は、包まれた元の例外（`cause`）に同じ規則を当てはめる。元の例外が分からなければ、
 * 保護しない理由も無いため、区別が分からない失敗（[CommandFailureKind.FAILED]）と同じく保護する。
 */
internal fun Mcvm.isProtectedFailure(e: Throwable): Boolean = when (e) {
    is Error, is VmThrow -> false
    is McvmRuntimeException -> !isOwn(e) // 打ち切り（McvmInstructionLimitException）を含む
    is NativeThrow -> e.vm !== this
    is McvmPhaseException -> false
    is McvmCommandException -> when (e.kind) {
        CommandFailureKind.REJECTED -> false
        CommandFailureKind.WRAPPED -> e.cause?.let { isProtectedFailure(it) } ?: true
        CommandFailureKind.FAILED -> true
    }
    else -> true
}

/** [type] のスタックを [depth] 個に合わせる。深ければ取り除き、浅ければ 0 または null を積む。 */
private fun Mcvm.resizeStack(type: StackType, depth: Int) {
    while (stackDepth(type) > depth) drop(type)
    while (stackDepth(type) < depth) pushDefault(type)
}

/** [type] のスタックに、Int / Long なら 0、参照型なら null を積む。 */
private fun Mcvm.pushDefault(type: StackType) = when (type) {
    StackType.INT -> pushInt(0)
    StackType.LONG -> pushLong(0L)
    StackType.STRING -> pushString(null)
    StackType.OBJECT -> pushObject(null)
    StackType.INT_ARRAY -> pushIntArray(null)
    StackType.LONG_ARRAY -> pushLongArray(null)
    StackType.STRING_ARRAY -> pushStringArray(null)
    StackType.OBJECT_ARRAY -> pushObjectArray(null)
}
