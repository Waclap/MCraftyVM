// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.testmod

import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents

/**
 * 開発専用の確認用 mod の初期化（要件 7.3, 7.4）。
 *
 * プレイヤーのチャット本文が `!mcvm <名前>` のとき、そのプレイヤーの文脈で
 * [ManualScenarios] の該当シナリオをサーバースレッドで実行する。コマンドは登録しない。
 * 配布物には含めず、`./gradlew runTestmodClient` / `runTestmodServer` でだけ読み込まれる。
 *
 * ほかに、シナリオの補助として次のイベントを登録する。
 * - サーバー tick の終わり: 次の tick 以降に予約した処理（M10）を実行する。
 * - コマンドによるメッセージの放送の直前: M14 の再帰用の入口と、`src` で始まる名前のシナリオと `safe` の source の記録
 *   （[ManualScenarios.allowCommandMessage]）。
 * - サーバーの停止: 未実行の予約を捨てる。
 */
object McvmTestmod : ModInitializer {
    /** シナリオ実行のきっかけとなるチャット本文の接頭辞。 */
    private const val PREFIX: String = "!mcvm "

    override fun onInitialize() {
        ServerMessageEvents.CHAT_MESSAGE.register { message, sender, _ ->
            val body = message.signedContent().trim()
            if (body.startsWith(PREFIX)) {
                val name = body.removePrefix(PREFIX).trim()
                val source = sender.createCommandSourceStack()
                source.server.execute { ManualScenarios.run(name, source) }
            }
        }
        ServerMessageEvents.ALLOW_COMMAND_MESSAGE.register { message, source, _ ->
            ManualScenarios.allowCommandMessage(message.signedContent(), source)
        }
        ServerTickEvents.END_SERVER_TICK.register { ManualScenarios.onEndServerTick() }
        ServerLifecycleEvents.SERVER_STOPPED.register { ManualScenarios.onServerStopped() }
    }
}
