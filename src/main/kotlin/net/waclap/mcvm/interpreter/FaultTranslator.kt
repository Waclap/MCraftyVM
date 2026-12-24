// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.McvmMemoryException
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.MemoryFault
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.McvmModelException
import net.waclap.mcvm.model.ModelFault
import net.waclap.mcvm.model.NativeFunction
import net.waclap.mcvm.model.reportedTypeName

/**
 * [t] を design の変換表に従って例外オブジェクトにする（要件 15.3, 15.4, 15.5, 17.4, 18.12）。
 *
 * - [VmThrow] → 運んでいる例外オブジェクト（新たに作らない）
 * - この VM の [NativeThrow] → 運んでいる例外オブジェクト。発生位置は必ず [function] と [pc] で上書きする
 *   （vm-native-throw 要件 1.4, 4.1, 4.5）
 * - 別の VM の [NativeThrow] → ネイティブ関数の失敗。別の VM の例外オブジェクトは持ち込まない（vm-native-throw 要件 4.7）
 * - この VM の [McvmRuntimeException]（同じ VM の入れ子の呼び出しから出た VM 外への例外）→ `exception` が非 null なら
 *   そのオブジェクト、null ならメッセージを含むネイティブ関数の失敗（要件 17.4）
 * - 別の VM の [McvmRuntimeException]（打ち切りを含む）→ 元のメッセージを含むネイティブ関数の失敗。別の VM の例外
 *   オブジェクトは持ち込まない（要件 17.7）
 * - [McvmMemoryException] / [McvmModelException] → 異常の種類に対応する組み込み例外（要件 15.3）
 * - その他（`McvmDefinitionException`、確定後の登録の拒否による `IllegalStateException` を含む）→ ネイティブ関数の失敗（要件 15.5, 18.12）
 *
 * この VM の命令数上限による打ち切り（[McvmInstructionLimitException]）と JVM の [Error] は変換せず、そのまま投げ直す（要件 14.9, 16.3）。
 * 呼び出し側で先に除外するのが原則で、これは誤って渡された場合の安全策である。
 *
 * メッセージには異常の内容（番号・サイズ・クラス名・シグネチャ、元の例外のメッセージ）を含める（要件 15.4）。
 * 新しいオブジェクトを作ったときは、最初の発生位置を [function] と [pc] で記録する（要件 17.2）。
 * [McvmRuntimeException] のオブジェクトを元に戻すときは、その例外が持つ発生位置に戻す（持たなければ [function] と [pc]。要件 17.2, 17.4）。
 *
 * @param t 変換する例外。
 * @param function 異常を起こした命令を含む関数（不明なら null）。
 * @param pc その命令の位置（不明なら -1）。
 */
internal fun Mcvm.toVmException(t: Throwable, function: McvmFunction? = null, pc: Int = -1): McvmObject {
    when (t) {
        is McvmInstructionLimitException -> if (isOwn(t)) throw t
        is Error -> throw t
        is VmThrow -> return t.exception
        is NativeThrow -> if (t.vm === this) {
            originFunction = function
            originPc = pc
            return t.exception
        }
        is McvmRuntimeException -> if (isOwn(t)) {
            t.exception?.let {
                restoreOrigin(t, function, pc)
                return it
            }
        }
        else -> Unit
    }
    val kind = t.builtinKind()
    return newException(kind, t.describeFor(kind), function, pc)
}

/**
 * [e] がこの VM の送出した例外なら true（要件 17.4, 17.7）。
 *
 * 判定はネイティブ関数・コマンド実行器という VM の外へ出て戻る境界でだけ行う。境界で別の VM の例外はこの VM の
 * 組み込み例外に変換されるため、実行ループ・活性化・クラス初期化に届く打ち切りは常にこの VM のものである。
 */
internal fun Mcvm.isOwn(e: McvmRuntimeException): Boolean = e.vm === this

/**
 * 入れ子の呼び出しから出た [e] の例外オブジェクトを元に戻すときに、最初の発生位置もそのオブジェクトのものに戻す（要件 17.2, 17.4）。
 *
 * [e] が発生位置を持てばそれを、持たなければ（入口での活性化の前の失敗）ネイティブ関数・コマンドの呼び出し命令
 * （[function] の [pc]）を発生位置とする。
 */
private fun Mcvm.restoreOrigin(e: McvmRuntimeException, function: McvmFunction?, pc: Int) {
    val origin = e.originFunction
    if (origin != null) {
        originFunction = origin
        originPc = e.originPc
    } else {
        originFunction = function
        originPc = pc
    }
}

/**
 * ネイティブ関数 [function] の処理を、VM 自身を渡して実行する（要件 9.2, 15.5）。
 *
 * 処理から出た例外は [toVmException] で例外オブジェクトにし、[VmThrow] として投げる。
 * この VM の打ち切りと [Error] はそのまま伝播する。別の VM の打ち切りはネイティブ関数の失敗にする（要件 17.7）。
 * 発生位置は呼び出し命令（[caller] の [callerPc]）として記録する。
 *
 * @throws VmThrow 処理が例外で終了したとき。
 */
internal fun Mcvm.callNativeTranslated(function: NativeFunction, caller: McvmFunction? = null, callerPc: Int = -1) {
    val process = function.process
    try {
        process.execute(this)
    } catch (e: Throwable) {
        if ((e is McvmInstructionLimitException && isOwn(e)) || e is Error || e is VmThrow) throw e
        throw VmThrow(toVmException(e, caller, callerPc))
    }
}

/**
 * コマンドの実行器で [command] を実行し、結果を返す（要件 13.2, 13.7, 18.12）。
 *
 * 実行器が無い場合、[McvmCommandException]・その他の例外（確定後の登録の拒否による `IllegalStateException` を含む）は
 * コマンド失敗の組み込み例外にして [VmThrow] で投げる。同じ VM の入れ子の呼び出しから出た [McvmRuntimeException] は
 * [toVmException] の規則で元の例外オブジェクトに戻す（要件 17.4）。同じ VM の [NativeThrow] も同じ規則で例外オブジェクトに
 * 戻し、コマンド失敗にしない（vm-native-throw 要件 4.7）。この VM の打ち切りと [Error] はそのまま伝播する。
 * 別の VM の [McvmRuntimeException]（打ち切りを含む）は、元のメッセージを含むコマンド失敗にする（要件 17.7）。
 *
 * VM の命令からの経路 [Mcvm.commandFromVm] があれば、それに [command] と [fixed] を渡す。無ければ（利用者独自の実行器）
 * 公開の `execute` を呼び、[fixed] は使わない（vm-command-parse-cache 要件 1.2, 2.1, 2.3）。
 *
 * @param fixed バイトコードに固定の文字列として書かれたコマンド（`rund` / `evald` / `runall`）なら true。
 * @throws VmThrow 実行器が無いとき、または実行が例外で終了したとき。
 */
internal fun Mcvm.executeCommandTranslated(
    command: String,
    caller: McvmFunction? = null,
    callerPc: Int = -1,
    fixed: Boolean = false,
): Int {
    val executor = requireCommandExecutor(command, caller, callerPc)
    try {
        return dispatchCommand(executor, command, fixed)
    } catch (e: Throwable) {
        throw translateCommandFailure(e, command, caller, callerPc)
    }
}

/**
 * [command] を、VM の命令からの経路 [Mcvm.commandFromVm] があればその経路で、無ければ [executor] の公開の `execute` で実行する。
 * 失敗は変換せず、そのまま投げる。[executeCommandTranslated] と [executeCommandProtected] が共用する。
 *
 * @param executor 設定されている実行器（[requireCommandExecutor] の結果）。
 * @param fixed バイトコードに固定の文字列として書かれたコマンドなら true。経路が無ければ使わない。
 */
internal fun Mcvm.dispatchCommand(executor: McvmCommandExecutor, command: String, fixed: Boolean): Int {
    val route = commandFromVm
    return if (route != null) route.execute(command, fixed) else executor.execute(command)
}

/**
 * 設定されているコマンドの実行器を返す。無ければ、[command]（コマンドまたは修飾文字列）を示すコマンド失敗を投げる
 * （要件 13.6。vm-source-instructions 要件 2.6）。
 *
 * @throws VmThrow 実行器が無いとき。
 */
internal fun Mcvm.requireCommandExecutor(command: String, caller: McvmFunction?, callerPc: Int): McvmCommandExecutor =
    commandExecutor
        ?: throw VmThrow(newException(BuiltinExceptionKind.COMMAND, "no command executor for command: $command", caller, callerPc))

/**
 * コマンドの実行または修飾の展開で起きた [e] を、代わりに投げる例外に変換する（要件 13.7, 17.4, 17.7, 18.12）。
 * 規則は [executeCommandTranslated] の説明のとおり。この VM の打ち切り・[Error]・[VmThrow] は [e] をそのまま返す。
 *
 * @param command 失敗したコマンド、または修飾文字列。
 */
internal fun Mcvm.translateCommandFailure(e: Throwable, command: String, caller: McvmFunction?, callerPc: Int): Throwable {
    if ((e is McvmInstructionLimitException && isOwn(e)) || e is Error || e is VmThrow) return e
    if ((e is McvmRuntimeException && isOwn(e)) || (e is NativeThrow && e.vm === this)) {
        return VmThrow(toVmException(e, caller, callerPc))
    }
    val detail = if (e is McvmCommandException) e.message else "${e.reportedTypeName}: ${e.message}"
    return VmThrow(newException(BuiltinExceptionKind.COMMAND, "command failed: $command: $detail", caller, callerPc))
}

/**
 * [kind] の組み込み例外を [message] つきで新しく作り、最初の発生位置を [function] と [pc] で記録する（要件 15.4, 17.2）。
 */
internal fun Mcvm.newException(kind: BuiltinExceptionKind, message: String, function: McvmFunction?, pc: Int): McvmObject {
    val obj = builtins.create(kind, message)
    originFunction = function
    originPc = pc
    return obj
}

/** 変換表で [this] に対応する組み込み例外の種類（要件 15.3, 15.5）。 */
private fun Throwable.builtinKind(): BuiltinExceptionKind = when (this) {
    is McvmMemoryException -> when (fault) {
        MemoryFault.STACK_OVERFLOW,
        MemoryFault.AREA_EXHAUSTED,
        MemoryFault.FRAME_DEPTH_EXCEEDED,
        MemoryFault.STACK_MARK_OVERFLOW,
        -> BuiltinExceptionKind.STACK_OVERFLOW
        MemoryFault.STACK_UNDERFLOW,
        MemoryFault.LOCAL_INDEX_OUT_OF_RANGE,
        MemoryFault.NO_FRAME,
        MemoryFault.INVALID_STACK_MARK,
        MemoryFault.MALFORMED_ARRAY,
        -> BuiltinExceptionKind.INVALID_CODE
        MemoryFault.ARRAY_INDEX_OUT_OF_RANGE -> BuiltinExceptionKind.INDEX_OUT_OF_BOUNDS
        MemoryFault.NEGATIVE_ARRAY_SIZE -> BuiltinExceptionKind.NEGATIVE_ARRAY_SIZE
    }
    is McvmModelException -> when (fault) {
        ModelFault.FIELD_INDEX_OUT_OF_RANGE,
        ModelFault.MEMBER_INDEX_OUT_OF_RANGE,
        ModelFault.FIELD_TYPE_MISMATCH,
        ModelFault.MEMBER_TYPE_MISMATCH,
        ModelFault.FOREIGN_OBJECT,
        -> BuiltinExceptionKind.INVALID_CODE
        ModelFault.CLASS_CAST -> BuiltinExceptionKind.CLASS_CAST
        ModelFault.METHOD_NOT_FOUND -> BuiltinExceptionKind.METHOD_NOT_FOUND
    }
    else -> BuiltinExceptionKind.NATIVE_ERROR
}

/** 組み込み例外 [kind] のメッセージ。異常の内容と元の例外のメッセージを含める（要件 15.4）。 */
private fun Throwable.describeFor(kind: BuiltinExceptionKind): String = when (this) {
    is McvmMemoryException -> when (fault) {
        MemoryFault.ARRAY_INDEX_OUT_OF_RANGE -> "index $index out of bounds for length $limit"
        MemoryFault.NEGATIVE_ARRAY_SIZE -> "negative array size: $index"
        else -> if (kind == BuiltinExceptionKind.STACK_OVERFLOW) "stack overflow: $message" else "invalid code: $message"
    }
    is McvmModelException -> when (fault) {
        ModelFault.METHOD_NOT_FOUND -> "method not found: ${mcvmClass?.name ?: "<unknown>"} ${signature ?: "<unknown>"}"
        ModelFault.CLASS_CAST -> "${mcvmClass?.name ?: "<unknown>"} cannot be cast to ${target?.name ?: "<unknown>"}"
        else -> "invalid code: $message"
    }
    is McvmRuntimeException -> "nested call failed: $message"
    is NativeThrow -> "native function failed: exception thrown by another VM"
    else -> "native function failed: $reportedTypeName: $message"
}
