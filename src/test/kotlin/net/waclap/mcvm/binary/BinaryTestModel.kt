// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import net.waclap.mcvm.memory.McvmConfig
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.NativeFunction

/**
 * バイナリ形式のテスト用 VM。
 *
 * 実行を要求された関数を [calls] に呼び出し順で記録する。ネイティブ関数（ネイティブの初期化子を含む）なら、
 * 記録したうえで設定された処理を実際に呼ぶ。通常関数はバイトコードを実行せず、記録だけを行う。
 */
class BinaryTestModel(config: McvmConfig = McvmConfig()) : McvmModel(config) {
    private val recorded = ArrayList<McvmFunction>()

    /** 実行を要求された関数（呼び出し順）。 */
    val calls: List<McvmFunction> get() = recorded

    override fun execute(function: McvmFunction, receiverCount: Int) {
        recorded += function
        when (function) {
            is NativeFunction -> function.process.execute(this)
            is FrameImage -> Unit
        }
    }
}
