// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import net.waclap.mcvm.interpreter.McvmTickClock

/**
 * サーバー tick ごとに進む tick 番号（要件 4.1–4.4）。
 *
 * JVM 全体で 1 つのカウンターで、サーバー tick の開始ごとに [advance] で 1 ずつ進める。
 * 進めない間は同じ値を返し（4.2）、進めた後は前回より大きい値を返す（4.3）。
 * サーバーの停止・再起動（ワールドの開き直しを含む）でも値は戻らないため、
 * 以前に返した値を新しい tick に返すことはない（4.4）。
 *
 * Minecraft に依存しない。
 */
object MinecraftTickClock : McvmTickClock {
    @Volatile
    private var tick: Long = 0

    /** 現在の tick 番号を返す（4.1）。 */
    override fun currentTick(): Long = tick

    /**
     * tick 番号を 1 進める。
     *
     * サーバースレッドの tick 開始（`START_SERVER_TICK`）からのみ呼ぶ。
     */
    internal fun advance() {
        tick++
    }
}
