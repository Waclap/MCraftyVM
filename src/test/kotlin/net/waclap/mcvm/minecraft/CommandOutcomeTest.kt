// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import net.waclap.mcvm.interpreter.McvmCommandException

/**
 * コマンド 1 回分の結果とエラーの集計規則（要件 2.2–2.4, 3.2, 7.1）。
 *
 * Minecraft を起動せずに実行する。
 */
class CommandOutcomeTest {
    /** 成功が 1 つだけ報告されたら、その値を返す（要件 2.2）。 */
    @Test
    fun `a single success returns its value`() {
        val outcome = CommandOutcome()
        outcome.onResult(true, 7)

        assertEquals(7, outcome.result("say hi"))
    }

    /** 複数の成功が報告されたら、成功値の合計を返す（要件 2.3）。 */
    @Test
    fun `multiple successes return the sum of their values`() {
        val outcome = CommandOutcome()
        outcome.onResult(true, 1)
        outcome.onResult(true, 2)
        outcome.onResult(true, 4)

        assertEquals(7, outcome.result("execute as @a run kill @s"))
    }

    /** 成功と失敗が混在したら、成功値だけを合計し、エラーは無視する（要件 2.3, 3.2）。 */
    @Test
    fun `successes mixed with failures and errors return the sum of the successes only`() {
        val outcome = CommandOutcome()
        outcome.onResult(true, 3)
        outcome.onResult(false, 100)
        outcome.onError("No entity was found")
        outcome.onResult(true, 5)

        assertEquals(8, outcome.result("execute as @e run data get entity @s"))
    }

    /** 成功値が 0 の成功も成功として数え、エラーより優先する（要件 2.2, 3.2）。 */
    @Test
    fun `a success with value zero still wins over errors`() {
        val outcome = CommandOutcome()
        outcome.onError("first")
        outcome.onResult(true, 0)

        assertEquals(0, outcome.result("cmd"))
    }

    /** 何も報告されなければ 0 を返す（要件 2.4）。 */
    @Test
    fun `no reports return zero`() {
        assertEquals(0, CommandOutcome().result("function ns:empty"))
    }

    /** エラーを伴わない失敗だけが報告されたら 0 を返す（要件 2.4）。 */
    @Test
    fun `failures without errors return zero`() {
        val outcome = CommandOutcome()
        outcome.onResult(false, 0)
        outcome.onResult(false, 9)

        assertEquals(0, outcome.result("execute if entity @e[type=pig]"))
    }

    /** エラーだけが報告されたら、メッセージを報告順に "; " で連結したコマンドの失敗にする（要件 3.2）。 */
    @Test
    fun `errors only throw a command exception with the messages joined in report order`() {
        val outcome = CommandOutcome()
        outcome.onResult(false, 0)
        outcome.onError("No entity was found")
        outcome.onError("Second problem")

        val failure = assertFailsWith<McvmCommandException> { outcome.result("kill @e[type=pig]") }
        assertEquals("No entity was found; Second problem", failure.message)
    }

    /** 1 件のエラーはそのメッセージのままコマンドの失敗にする（要件 3.2）。 */
    @Test
    fun `a single error throws a command exception with its message`() {
        val outcome = CommandOutcome()
        outcome.onError("No entity was found")

        val failure = assertFailsWith<McvmCommandException> { outcome.result("kill @e[type=pig]") }
        assertEquals("No entity was found", failure.message)
    }

    /** 報告されたエラーのメッセージが空なら、コマンド文字列入りのメッセージにする（要件 3.2）。 */
    @Test
    fun `an empty error message is replaced by a message containing the command`() {
        val outcome = CommandOutcome()
        outcome.onError("")

        val failure = assertFailsWith<McvmCommandException> { outcome.result("kill @e[type=pig]") }
        assertEquals("command failed: kill @e[type=pig]", failure.message)
    }

    /** 空のメッセージと空でないメッセージが混ざる場合は、空でないものだけを連結する（要件 3.2）。 */
    @Test
    fun `empty error messages are dropped when non empty ones exist`() {
        val outcome = CommandOutcome()
        outcome.onError("")
        outcome.onError("No entity was found")
        outcome.onError("")

        val failure = assertFailsWith<McvmCommandException> { outcome.result("kill @e[type=pig]") }
        assertEquals("No entity was found", failure.message)
    }
}
