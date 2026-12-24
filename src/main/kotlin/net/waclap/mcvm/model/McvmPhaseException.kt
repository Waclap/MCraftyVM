// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * VM のフェーズに合わない操作（確定前の実行、確定後の登録など）の拒否。
 *
 * フェーズだけを理由にした拒否を、ほかの [IllegalStateException] と内部で区別するために使う。
 * 公開の契約は [IllegalStateException] のままなので、利用者に見せる型名は [reportedTypeName] で得る。
 */
internal class McvmPhaseException(message: String) : IllegalStateException(message)

/** 利用者に見せるメッセージに入れる型名。[McvmPhaseException] は [IllegalStateException] として示す。 */
internal val Throwable.reportedTypeName: String
    get() = if (this is McvmPhaseException) IllegalStateException::class.java.name else javaClass.name
