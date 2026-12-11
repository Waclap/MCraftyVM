// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * ネイティブ関数の処理（要件 9.2, 9.6）。
 *
 * 引数と戻り値は VM の型別スタック上で受け渡す。処理は [vm] の push / pop と関数呼び出しの入口を使える。
 *
 * 例: `max.setProcess { vm -> with(vm) { val a = popInt(); val b = popInt(); pushInt(maxOf(a, b)) } }`
 */
fun interface NativeProcess {
    /** 処理を実行する。[vm] はこの関数を呼び出した VM。 */
    fun execute(vm: McvmModel)
}
