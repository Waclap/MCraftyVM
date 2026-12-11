// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.McvmModel

/**
 * VM の外へ出る例外（要件 17.1, 17.2, 17.6）。
 *
 * VM 内で捕捉されなかった例外・Kotlin の入口での定義エラー・命令数上限の超過（[McvmInstructionLimitException]）を
 * 1 つの型で呼び出し元の Kotlin コードへ伝える。[message] は通常 [formatMessage] の形式
 * （`"<クラス名>: <メッセージ> (at <所属クラス名>.<シグネチャ> pc=<位置>)"`）で作る。
 *
 * @param message 例外のメッセージ。
 * @property exception 捕捉されなかった例外オブジェクト（定義エラー・打ち切りでは null）。
 * @property exceptionClassName [exception] の実行時クラス名（無ければ null）。
 * @property exceptionMessage 組み込み例外の基底の子孫ならフィールド 0 の値、それ以外は null。
 * @property originFunction 最初に例外が発生した関数（不明なら null）。
 * @property originPc その命令の位置（不明なら -1）。
 * @param cause 原因（`McvmDefinitionException` 等。無ければ null）。
 * @property vm この例外を送出した VM（要件 17.2, 17.7）。ネイティブ関数・コマンド実行器の境界で、同じ VM の例外かどうかを
 *   同一性で判定するために使う。VM 以外が作った場合は null で、境界では別の VM の例外と同じく扱われる
 *   （元の例外オブジェクトに戻さず、打ち切りとしても伝播しない）。
 */
open class McvmRuntimeException(
    message: String,
    val exception: McvmObject?,
    val exceptionClassName: String?,
    val exceptionMessage: String?,
    val originFunction: McvmFunction?,
    val originPc: Int,
    cause: Throwable? = null,
    val vm: McvmModel? = null,
) : RuntimeException(message, cause) {
    companion object {
        /**
         * VM の外へ出る例外のメッセージを `"<クラス名>: <メッセージ> (at <所属クラス名>.<シグネチャ> pc=<位置>)"` の形式で作る（要件 17.2）。
         *
         * [exceptionMessage] が null なら `": <メッセージ>"` を、[originFunction] が null なら `" (at ...)"` を省く。
         *
         * @param exceptionClassName 例外オブジェクトのクラス名。
         * @param exceptionMessage メッセージフィールドの値（無ければ null）。
         * @param originFunction 最初に例外が発生した関数（不明なら null）。
         * @param originPc その命令の位置。
         */
        internal fun formatMessage(
            exceptionClassName: String,
            exceptionMessage: String?,
            originFunction: McvmFunction?,
            originPc: Int,
        ): String = buildString {
            append(exceptionClassName)
            if (exceptionMessage != null) append(": ").append(exceptionMessage)
            if (originFunction != null) {
                append(" (at ").append(originFunction.owner.name).append('.').append(originFunction.signature.text)
                append(" pc=").append(originPc).append(')')
            }
        }
    }
}
