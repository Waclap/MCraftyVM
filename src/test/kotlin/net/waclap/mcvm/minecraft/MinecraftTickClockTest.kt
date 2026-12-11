// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmCommandException
import net.waclap.mcvm.interpreter.McvmCommandExecutor
import net.waclap.mcvm.interpreter.McvmInstructionLimitException
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.interpreter.McvmTickClock

/**
 * サーバー tick ごとに進む tick 番号（要件 4.1–4.4）。
 *
 * Minecraft を起動せずに実行する。
 */
class MinecraftTickClockTest {
    /**
     * 連携層が実装・設定する vm-interpreter の契約（コマンド実行器・tick 取得手段・VM の外への例外）が、
     * Minecraft を起動せずに使えること（タスク 1.1 の前提確認。要件 7.1）。
     */
    @Test
    fun `the interpreter contracts the integration layer builds on are usable without Minecraft`() {
        val vm = Mcvm.create()
        val clock = McvmTickClock { 0L }
        vm.tickClock = clock
        vm.commandExecutor = McvmCommandExecutor { command ->
            if (command == "fail") throw McvmCommandException("boom: $command") else command.length
        }
        assertFailsWith<IllegalStateException>("確定前の run") { vm.run("abc") }

        vm.confirm()
        assertEquals(3, vm.run("abc"))
        val failure = assertFailsWith<McvmRuntimeException> { vm.run("fail") }
        assertSame(vm, failure.vm)
        assertTrue("boom: fail" in failure.message.orEmpty(), failure.message)

        // 確定後も実行時の設定として変更できる
        assertSame(clock, vm.tickClock)
        vm.tickClock = null
        vm.commandExecutor = null

        val limit: McvmRuntimeException = McvmInstructionLimitException(10, vm)
        assertIs<McvmInstructionLimitException>(limit)
    }

    /** 進めない間は何度取得しても同じ値を返す（要件 4.2）。 */
    @Test
    fun `currentTick returns the same value while the clock is not advanced`() {
        val first = MinecraftTickClock.currentTick()
        assertEquals(first, MinecraftTickClock.currentTick())
        assertEquals(first, MinecraftTickClock.currentTick())
    }

    /**
     * 進めた後は前回と異なり、かつ前回より大きい値を返す（要件 4.1, 4.3）。
     *
     * JVM 全体で共有されるため、絶対値ではなく前後の値の差で確かめる。
     */
    @Test
    fun `advance makes currentTick return a larger value than before`() {
        val before = MinecraftTickClock.currentTick()
        MinecraftTickClock.advance()
        val after = MinecraftTickClock.currentTick()
        assertNotEquals(before, after)
        assertEquals(before + 1, after)
    }

    /** 何度進めても値が戻らず、以前に返した値を再び返さない（要件 4.4）。 */
    @Test
    fun `currentTick never goes back nor repeats a previously returned value`() {
        val seen = mutableListOf(MinecraftTickClock.currentTick())
        repeat(100) {
            MinecraftTickClock.advance()
            val current = MinecraftTickClock.currentTick()
            assertTrue(current > seen.last(), "$current は ${seen.last()} より大きいはず")
            assertTrue(current !in seen, "$current は以前に返した値")
            seen += current
        }
    }

    /** VM の tick 取得手段として設定でき、VM から見た値もカウンターと一致する（要件 4.1）。 */
    @Test
    fun `MinecraftTickClock can be set as the tick clock of a VM`() {
        val vm = Mcvm.create()
        vm.tickClock = MinecraftTickClock
        val clock: McvmTickClock? = vm.tickClock
        assertSame(MinecraftTickClock, clock)
        assertEquals(MinecraftTickClock.currentTick(), clock?.currentTick())
    }
}
