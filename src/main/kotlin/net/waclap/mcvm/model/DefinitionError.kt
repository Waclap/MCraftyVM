// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * 登録・確定時の誤り（定義エラー）の種類（要件 13.1, 13.2）。
 *
 * フェーズに合わない操作は定義エラーではなく [IllegalStateException] で通知する（要件 13.6）。
 */
enum class DefinitionError {
    /** シグネチャの文法違反（要件 1.7, 7.2, 7.3, 12.4）。 */
    INVALID_SIGNATURE,

    /** クラス名の文法違反（要件 2.5）。 */
    INVALID_CLASS_NAME,

    /** メンバー数・フィールド数・領域サイズが負（要件 2.5, 6.4）。 */
    NEGATIVE_SIZE,

    /** クラス名の重複（要件 2.4）。 */
    DUPLICATE_CLASS,

    /** 文字列で指定した親クラスが未登録（要件 2.3）。 */
    UNKNOWN_PARENT,

    /** 同一クラス内のシグネチャの重複（要件 6.3）。 */
    DUPLICATE_FUNCTION,

    /** シグネチャプール・クラスシグネチャプール・アンカー・コマンド配列が 0x8000 個を超える（要件 7.9）。 */
    POOL_LIMIT_EXCEEDED,

    /** 追記する値が 0..255 の範囲外（要件 8.2）。 */
    INVALID_BYTE,

    /** 可変長インデックス・2 バイト定数の範囲外、または負の位置（要件 8.5, 7.5）。 */
    OPERAND_OUT_OF_RANGE,

    /** 存在しないアンカー番号の指定（要件 7.6, 10.2）。 */
    INVALID_ANCHOR,

    /** 確定時にクラスシグネチャプールの名前が未登録（要件 10.3）。 */
    UNRESOLVED_CLASS,

    /** 確定時に位置が決まっていないアンカー（要件 10.2）。 */
    UNSET_ANCHOR,

    /** 確定時にアンカーの位置がコード長を超える（要件 10.2）。 */
    ANCHOR_OUT_OF_RANGE,

    /** 確定時に例外テーブルの項目が不正（要件 10.2）。 */
    INVALID_HANDLER,

    /** 確定時に処理が設定されていないネイティブ関数（要件 9.4）。 */
    MISSING_PROCESS,

    /** 既に初期化子を持つクラスへの初期化子の作成（要件 15.3）。 */
    DUPLICATE_CLASS_INITIALIZER,
}
