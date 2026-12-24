// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.model.ClassInitState
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.McvmInstance
import net.waclap.mcvm.model.getObject
import net.waclap.mcvm.model.reportedTypeName
import net.waclap.mcvm.model.set

/**
 * クラス [cls] の初期化を確認する（要件 18.11, 21.1–21.9）。呼び出し側は `initState !== INITIALIZED` のときだけ呼ぶ（要件 21.5）。
 *
 * - `INITIALIZED` / `IN_PROGRESS`: 何もしない。初期化中の再参照（初期化子の実行中の入れ子の参照）では初期化子を再実行しない（要件 21.4）。
 * - `FAILED`: 初期化子を実行せず、記録しておいた失敗と同じ内容（同じメッセージ・同じ原因）のクラス初期化失敗を送出する（要件 21.8）。
 * - `NOT_INITIALIZED`: 親クラスを先に初期化し、初期化中にしてから、初期化子があれば入れ子の活性化（レシーバー数 0）で
 *   同期的に実行して初期化済みにする。初期化子が無ければそのまま初期化済みにする（要件 21.3）。
 *   初期化子の実行前にリンク・確定の処理は行わない（実行は確定後にしか始まらないため。要件 18.8, 18.11）。
 *
 * 失敗の扱い:
 * - 初期化子から捕捉されない例外が出た、または親の初期化に失敗した場合は、失敗状態にして、原因の例外オブジェクトを持つ
 *   クラス初期化失敗を、きっかけの命令（[caller] の [callerPc]）の位置で送出する（要件 21.7）。
 * - 命令数上限による打ち切り（と JVM の [Error]）では、失敗状態にしてそのまま再送出する（要件 21.9）。
 *
 * @param caller 初期化のきっかけになった命令を含む関数。Kotlin からの呼び出し（活性化の開始時）では null。
 * @param callerPc その命令の先頭位置。不明なら -1。
 * @throws VmThrow クラス初期化失敗（要件 21.7, 21.8）。
 * @throws McvmInstructionLimitException 初期化子の実行中に打ち切られたとき（要件 21.9）。
 */
internal fun Mcvm.ensureInitialized(cls: McvmClass, caller: McvmFunction? = null, callerPc: Int = -1) {
    when (cls.initState) {
        ClassInitState.INITIALIZED, ClassInitState.IN_PROGRESS -> return
        ClassInitState.FAILED -> throw VmThrow(classInitFailure(cls, caller, callerPc))
        ClassInitState.NOT_INITIALIZED -> Unit
    }
    try {
        val parent = cls.parent
        if (parent != null && parent.initState !== ClassInitState.INITIALIZED) ensureInitialized(parent, caller, callerPc)
        cls.initState = ClassInitState.IN_PROGRESS
        val initializer = cls.initializer
        if (initializer != null) activate(initializer, receiverCount = 0, runsInitializer = true)
        cls.initState = ClassInitState.INITIALIZED
    } catch (e: Throwable) {
        cls.initState = ClassInitState.FAILED
        when (e) {
            is McvmInstructionLimitException, is Error -> {
                classInitFailures[cls] = builtins.create(
                    BuiltinExceptionKind.CLASS_INIT,
                    "${cls.name} initialization failed: ${e.describe()}",
                    null,
                )
                throw e
            }
            else -> {
                val cause = e.causeObject()
                val failure = builtins.create(
                    BuiltinExceptionKind.CLASS_INIT,
                    "${cls.name} initialization failed: ${describe(cause, e)}",
                    cause,
                )
                classInitFailures[cls] = failure
                throw VmThrow(classInitFailure(cls, caller, callerPc))
            }
        }
    }
}

/**
 * 失敗状態のクラス [cls] について、記録しておいた失敗と同じメッセージ・同じ原因のクラス初期化失敗を新しく作り、
 * 発生位置を [caller] の [callerPc] として返す（要件 17.2, 21.7, 21.8）。
 */
private fun Mcvm.classInitFailure(cls: McvmClass, caller: McvmFunction?, callerPc: Int): McvmObject {
    val recorded = classInitFailures[cls]
    val message = recorded?.let(builtins::messageOf) ?: "${cls.name} initialization failed"
    val cause = recorded?.getObject(CAUSE_FIELD)
    val failure = newException(BuiltinExceptionKind.CLASS_INIT, message, caller, callerPc)
    failure[CAUSE_FIELD] = cause
    return failure
}

/**
 * 初期化子・親の初期化から出た例外 [this] の原因の例外オブジェクト。
 *
 * 入れ子の活性化からは [McvmRuntimeException] として、親の初期化の失敗は [VmThrow] として届く。
 */
private fun Throwable.causeObject(): McvmObject? = when (this) {
    is McvmRuntimeException -> exception
    is VmThrow -> exception
    else -> null
}

/** 原因 [cause]（無ければ例外 [e]）の `"<クラス名>: <メッセージ>"`（要件 15.4, 21.7）。 */
private fun Mcvm.describe(cause: McvmObject?, e: Throwable): String {
    if (cause == null) return e.describe()
    val className = (cause as? McvmInstance)?.mcvmClass?.name ?: cause.javaClass.name
    val message = builtins.messageOf(cause)
    return if (message == null) className else "$className: $message"
}

/** 例外 [this] の `"<型名>: <メッセージ>"`。打ち切りは上限による打ち切りであることを示す。 */
private fun Throwable.describe(): String = when (this) {
    is McvmInstructionLimitException -> "aborted by instruction limit: $message"
    else -> "$reportedTypeName: $message"
}

/** クラス初期化失敗の組み込み例外の原因のフィールド番号（要件 15.1）。 */
private const val CAUSE_FIELD = 1
