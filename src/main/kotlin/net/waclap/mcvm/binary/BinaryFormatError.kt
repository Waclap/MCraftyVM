// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

/**
 * バイナリ形式の書き出し・読み込みで検出する誤りの種類（要件 1.6, 2.5, 5.2, 6.1–6.8, 9.7, 9.8）。
 *
 * VM の確定状態の誤り（未確定 VM の書き出し、確定済み VM への読み込み）は形式の誤りではないため含めず、
 * [IllegalStateException] で通知する。
 */
enum class BinaryFormatError {
    /** 先頭 4 バイトが識別子と一致しない（要件 6.1）。 */
    BAD_MAGIC,

    /** 版番号が 1 以外（要件 6.2）。 */
    UNSUPPORTED_VERSION,

    /** 途中で終わっている、または個数・長さが残りバイト数を超える（要件 6.3）。 */
    TRUNCATED,

    /** 区画の記録長と実際に読み取った長さが一致しない（要件 6.4）。 */
    LENGTH_MISMATCH,

    /** 未知の区画の種類（要件 6.5）。 */
    UNKNOWN_SECTION,

    /** 負の個数・長さ（要件 6.5）。 */
    NEGATIVE_LENGTH,

    /** UTF-8 として復号できない文字列（要件 6.5）。 */
    INVALID_STRING,

    /** 最後のクラスの後に余分なバイトがある（要件 6.5）。 */
    TRAILING_DATA,

    /** バイト列内でクラス名が重複している、または読み込み先 VM に同名のクラスが登録済み（要件 6.6）。 */
    DUPLICATE_CLASS,

    /** 親クラスがバイト列内の先行する定義にも読み込み先 VM にも無い（要件 6.6）。 */
    UNKNOWN_PARENT,

    /** ネイティブ関数・ネイティブの初期化子の処理が対応付けから得られない（要件 5.2, 9.7）。 */
    UNBOUND_NATIVE,

    /** クラスモデルが登録を拒否した（要件 6.7）。原因に元の定義エラーを持つ。 */
    DEFINITION_REJECTED,

    /** 書き出し対象のクラスが指定した VM のクラスでない（要件 1.6）。 */
    FOREIGN_CLASS,

    /** 書き出す文字列が UTF-8 に符号化できない（対でないサロゲート）（要件 2.5）。 */
    UNENCODABLE_STRING,

    /** 1 つのクラス区画の初期化子数が 2 以上（要件 9.8）。 */
    DUPLICATE_INITIALIZER,
}
