// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * 定義エラーを種類と対象の説明つきで通知する例外（要件 13.1, 13.2）。
 *
 * 登録・確定の誤りであり実行時の異常ではないため、[IllegalArgumentException] 系とする。
 *
 * @property error 定義エラーの種類。
 * @property detail 対象（シグネチャ文字列・クラス名・関数のシグネチャ・番号など）の説明。
 */
class McvmDefinitionException(
    val error: DefinitionError,
    val detail: String,
) : IllegalArgumentException("$error: $detail")
