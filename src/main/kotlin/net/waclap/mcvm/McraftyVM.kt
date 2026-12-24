// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm

import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.minecraft.resources.Identifier
import net.waclap.mcvm.minecraft.MinecraftCommandRunner
import net.waclap.mcvm.minecraft.MinecraftSourceExpander
import net.waclap.mcvm.minecraft.MinecraftTickClock

/**
 * mod の初期化（要件 4.1, 6.1–6.4。vm-command-parse-cache 要件 5.2。vm-source-instructions 要件 7.8）。
 *
 * 次の 2 つの登録だけを行う。ログ出力・コマンド登録・Mixin は行わない。
 * - サーバー tick の開始ごとに [MinecraftTickClock] を進める。
 * - サーバーの停止時に、保持している固定コマンドと固定の修飾文字列の解析結果を破棄する
 *   （[MinecraftCommandRunner.clearFixedCommands]・[MinecraftSourceExpander.clear]）。
 */
object McraftyVM : ModInitializer {
	const val MOD_ID: String = "mcvm"

	override fun onInitialize() {
		ServerTickEvents.START_SERVER_TICK.register { MinecraftTickClock.advance() }
		ServerLifecycleEvents.SERVER_STOPPED.register {
			MinecraftCommandRunner.clearFixedCommands()
			MinecraftSourceExpander.clear()
		}
	}

	fun id(path: String): Identifier
		= Identifier.fromNamespaceAndPath(MOD_ID, path)
}
