// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmCommandException
import net.waclap.mcvm.interpreter.McvmCommandExecutor
import net.waclap.mcvm.interpreter.McvmTickClock

/**
 * VM への実行器と tick 取得手段の設置規則（要件 1.7–1.10, 4.5, 7.1）。
 *
 * 文字列を文脈とする偽の文脈スタック派生を使い、Minecraft を起動せずに確認する。
 */
class SourceStackInstallerTest {
    /** 文字列を文脈とする偽の文脈スタック。コマンドはそのまま実行せず 1 を返す。 */
    private class FakeSourceStack : McvmSourceStack<String>({ _, _ -> 1 })

    /** 偽の文脈スタックとは別の、利用者独自の実行器。 */
    private class CustomExecutor : McvmCommandExecutor {
        override fun execute(command: String): Int = 0
    }

    @Test
    fun `未設定の VM には新しい文脈スタックと tick 番号が設置される`() {
        val vm = Mcvm.create()

        val stack = vm.installSourceStack { FakeSourceStack() }

        assertSame(stack, vm.commandExecutor)
        assertSame(MinecraftTickClock, vm.tickClock)
    }

    @Test
    fun `設置すると VM の命令からの経路も設定され、実行器を設定し直すと解除される`() {
        val vm = Mcvm.create()
        vm.installSourceStack { FakeSourceStack() }

        val route = assertNotNull(vm.commandFromVm)
        val e = assertFailsWith<McvmCommandException> { route.execute("say hi", false) }
        assertEquals("no command source: say hi", e.message)
        assertTrue(e.stackTrace.isEmpty(), "VM の命令からの経路ではスタックトレースを記録しない")

        vm.commandExecutor = CustomExecutor()
        assertNull(vm.commandFromVm)
    }

    @Test
    fun `2 回目の設置は作成せずに同じ文脈スタックを返す`() {
        val vm = Mcvm.create()
        val first = vm.installSourceStack { FakeSourceStack() }
        var created = 0

        val second = vm.installSourceStack {
            created++
            FakeSourceStack()
        }

        assertSame(first, second)
        assertEquals(0, created)
        assertSame(first, vm.commandExecutor)
    }

    @Test
    fun `設定済みの tick 取得手段は置き換えない`() {
        val vm = Mcvm.create()
        val clock = McvmTickClock { 42L }
        vm.tickClock = clock

        vm.installSourceStack { FakeSourceStack() }

        assertSame(clock, vm.tickClock)
    }

    @Test
    fun `別の実行器が設定済みならエラーにして置き換えない`() {
        val vm = Mcvm.create()
        val custom = CustomExecutor()
        vm.commandExecutor = custom
        var created = 0

        val e = assertFailsWith<IllegalStateException> {
            vm.installSourceStack {
                created++
                FakeSourceStack()
            }
        }

        assertEquals("command executor already set: ${CustomExecutor::class.java.name}", e.message)
        assertSame(custom, vm.commandExecutor)
        assertNull(vm.tickClock)
        assertEquals(0, created)
    }

    @Test
    fun `2 つの VM は別々の文脈スタックを持つ`() {
        val vm1 = Mcvm.create()
        val vm2 = Mcvm.create()

        val stack1 = vm1.installSourceStack { FakeSourceStack() }
        val stack2 = vm2.installSourceStack { FakeSourceStack() }
        stack1.push("a")

        assertNotSame(stack1, stack2)
        assertEquals(1, stack1.size)
        assertEquals(0, stack2.size)
        assertNull(stack2.peek())
    }

    @Test
    fun `取り出しは設置しない`() {
        val vm = Mcvm.create()

        assertNull(vm.installedSourceStack<FakeSourceStack>())
        assertNull(vm.commandExecutor)
        assertNull(vm.tickClock)
    }

    @Test
    fun `取り出しは設置済みの文脈スタックを返し、別の実行器なら null を返す`() {
        val vm = Mcvm.create()
        val stack = vm.installSourceStack { FakeSourceStack() }
        assertSame(stack, vm.installedSourceStack<FakeSourceStack>())

        val other = Mcvm.create()
        other.commandExecutor = CustomExecutor()
        assertNull(other.installedSourceStack<FakeSourceStack>())
    }

    @Test
    fun `確定済みと未確定の VM で設置・取り出し・push と pop が同じ結果になる`() {
        val unconfirmed = Mcvm.create()
        val confirmed = Mcvm.create()
        confirmed.confirm()

        val results = listOf(unconfirmed, confirmed).map { vm ->
            val before = vm.installedSourceStack<FakeSourceStack>()
            val stack = vm.installSourceStack { FakeSourceStack() }
            val again = vm.installSourceStack { FakeSourceStack() }
            stack.push("s")
            val depth = stack.size
            val top = stack.peek()
            val popped = stack.pop()
            listOf(
                before == null,
                stack === again,
                stack === vm.installedSourceStack<FakeSourceStack>(),
                vm.tickClock === MinecraftTickClock,
                depth,
                top,
                popped,
                stack.size,
            )
        }

        assertEquals(listOf(true, true, true, true, 1, "s", "s", 0), results[0])
        assertEquals(results[0], results[1])
    }
}
