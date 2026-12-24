// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertIsNot
import kotlin.test.assertTrue
import net.waclap.mcvm.minecraft.McvmSourceStack

/**
 * フェーズに合わない操作の拒否が、内部の [McvmPhaseException] でほかの状態の誤りと区別できることと、
 * 利用者から見える型（[IllegalStateException]）・メッセージ・型名の文字列が変わらないことを確かめる。
 */
class PhaseExceptionTest {
    private val vm = TestModel()
    private val owner = vm.createClass("Owner")

    /** [block] がフェーズ違反として拒否され、公開の型で捕捉でき、メッセージが [message] であることを確かめる。 */
    private fun assertPhaseViolation(message: String, block: () -> Unit) {
        val error = assertFailsWith<IllegalStateException> { block() }
        assertIs<McvmPhaseException>(error)
        assertEquals(message, error.message)
    }

    @Test
    fun `confirming twice is a phase violation with the same message`() {
        vm.confirm()
        assertPhaseViolation("MCrafty VM is already confirmed: confirm() can be called only once") { vm.confirm() }
        assertTrue(vm.isConfirmed)
    }

    @Test
    fun `registration after confirm is a phase violation with the same message`() {
        vm.confirm()
        assertPhaseViolation("MCrafty VM is already confirmed: createClass(Late) is not allowed") { vm.createClass("Late") }
        assertEquals(listOf(owner), vm.classes)
    }

    @Test
    fun `use before confirm is a phase violation with the same message`() {
        assertPhaseViolation("MCrafty VM is not confirmed yet: operation") { vm.requireConfirmed("operation") }
    }

    @Test
    fun `other state errors are not phase violations`() {
        // 対応する pushSource の無い popSource は、フェーズではなく使い方の誤り
        val sources = McvmSourceStack<String>(runner = { _, _ -> 1 })
        val error = assertFailsWith<IllegalStateException> { sources.pop() }
        assertIsNot<McvmPhaseException>(error)
    }

    @Test
    fun `the reported type name hides only the phase exception`() {
        assertEquals("java.lang.IllegalStateException", McvmPhaseException("m").reportedTypeName)
        assertEquals("java.lang.IllegalStateException", IllegalStateException("m").reportedTypeName)
        assertEquals("java.lang.IllegalArgumentException", IllegalArgumentException("m").reportedTypeName)
        assertEquals(
            McvmDefinitionException::class.java.name,
            McvmDefinitionException(DefinitionError.DUPLICATE_CLASS, "a.B").reportedTypeName,
        )
    }
}
