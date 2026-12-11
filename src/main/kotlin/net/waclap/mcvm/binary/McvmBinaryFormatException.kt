// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

/**
 * バイナリ形式の誤りを、種類・バイト位置・説明つきで通知する例外（要件 6.8）。
 *
 * 入力の誤りであり実行時の異常ではないため、クラスモデルの定義エラーと同じく [IllegalArgumentException] 系とする。
 *
 * @property error 誤りの種類。
 * @property offset 誤りを検出したバイト位置（先頭から）。書き出し時の誤りは -1。
 * @property detail クラス名・シグネチャ・検出した値などの説明。
 * @param cause 原因となった例外（クラスモデルが登録を拒否したときの定義エラーなど）。
 */
class McvmBinaryFormatException(
    val error: BinaryFormatError,
    val offset: Int,
    val detail: String,
    cause: Throwable? = null,
) : IllegalArgumentException("$error at $offset: $detail", cause)
