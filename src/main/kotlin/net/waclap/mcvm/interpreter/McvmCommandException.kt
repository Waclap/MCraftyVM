// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

/**
 * [McvmCommandExecutor] がコマンドの失敗を通知する例外（要件 13.1, 13.7）。
 *
 * インタプリタはこれを受け取ると、[message] を含むコマンド失敗の組み込み例外に変換する。
 *
 * 利用者が受け取る例外は、常にスタックトレースを持つ。
 * モジュールの内部では、メッセージだけが使われる場面（VM の命令からのコマンド実行）に限り、
 * スタックトレースを記録しない例外（[lightweight]）を使う。これが VM の外へ出るときは [withStackTrace] で作り直す。
 */
class McvmCommandException private constructor(
    message: String,
    cause: Throwable?,
    writableStackTrace: Boolean,
    /** 失敗の内部の区別。[lightweight] で指定したとき以外は、常に [CommandFailureKind.FAILED]。 */
    internal val kind: CommandFailureKind,
) : RuntimeException(message, cause, true, writableStackTrace) {
    /**
     * スタックトレースを記録する例外を作る。
     *
     * @param message 失敗の内容。
     * @param cause 失敗の原因（無ければ null）。
     */
    constructor(message: String, cause: Throwable? = null) : this(message, cause, true, CommandFailureKind.FAILED)

    /** スタックトレースを記録していない（[lightweight] で作った）例外か。 */
    internal val isLightweight: Boolean = !writableStackTrace

    /**
     * スタックトレースを持つ例外を返す。
     *
     * [isLightweight] なら、同じメッセージと原因で作り直す（スタックトレースは作り直した位置から始まる）。
     * そうでなければ自分自身を返す。
     * 作り直すときは [kind] を引き継がず、[CommandFailureKind.FAILED] に戻す（内部の区別を、内部の経路の外へ出さない）。
     */
    internal fun withStackTrace(): McvmCommandException =
        if (isLightweight) McvmCommandException(message.orEmpty(), cause) else this

    internal companion object {
        /**
         * スタックトレースを記録しない例外を作る。メッセージだけが使われる内部の経路でのみ使う。
         *
         * @param message 失敗の内容。
         * @param cause 失敗の原因（無ければ null）。原因自身のスタックトレースは保持される。
         * @param kind 失敗の内部の区別。
         */
        fun lightweight(
            message: String,
            cause: Throwable? = null,
            kind: CommandFailureKind = CommandFailureKind.FAILED,
        ): McvmCommandException = McvmCommandException(message, cause, false, kind)
    }
}
