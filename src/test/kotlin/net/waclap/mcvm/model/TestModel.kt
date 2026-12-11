// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.McvmConfig

/**
 * テスト用のクラスモデル VM。
 *
 * [execute] の呼び出しを関数とレシーバー数の組として [calls] に呼び出し順で記録する。
 * 関数がネイティブ関数なら、記録したうえで設定された処理を実際に呼ぶ。通常関数はバイトコードを実行しない。
 */
class TestModel(config: McvmConfig = McvmConfig()) : McvmModel(config) {
    /** [execute] に渡された関数とレシーバー数の組。 */
    data class Call(val function: McvmFunction, val receiverCount: Int)

    private val recorded = ArrayList<Call>()

    /** 記録した呼び出し（呼び出し順）。 */
    val calls: List<Call> get() = recorded

    override fun execute(function: McvmFunction, receiverCount: Int) {
        recorded += Call(function, receiverCount)
        when (function) {
            is NativeFunction -> function.process.execute(this)
            is FrameImage -> Unit
        }
    }
}
