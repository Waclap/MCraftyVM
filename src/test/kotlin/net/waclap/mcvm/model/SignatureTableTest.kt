// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * VM ごとのメソッドシグネチャ intern 表を確かめる（要件 1.11, 13.4, 15.7）。
 */
class SignatureTableTest {
    @Test
    fun `new table holds only the reserved class initializer signature with id 0`() {
        val table = SignatureTable()
        val reserved = table.classInitializer
        assertEquals(1, table.size)
        assertEquals(0, reserved.id)
        assertTrue(reserved.isClassInitializer)
        assertEquals(CLINIT, reserved.text)
        assertTrue(reserved.params.isEmpty())
        assertTrue(reserved.returns.isEmpty())
    }

    @Test
    fun `interning the same string twice returns the same object and id`() {
        val table = SignatureTable()
        val first = table.intern("max(I;I)I")
        val second = table.intern("max(I;I)I")
        assertSame(first, second)
        assertEquals(first.id, second.id)
        assertEquals(2, table.size)
    }

    @Test
    fun `different strings get different sequential ids after the reserved one`() {
        val table = SignatureTable()
        val a = table.intern("max(I;I)I")
        val b = table.intern("min(I;I)I")
        val c = table.intern("(^a.B)")
        assertEquals(1, a.id)
        assertEquals(2, b.id)
        assertEquals(3, c.id)
        assertNotSame(a, b)
        assertEquals(4, table.size)
        assertFalse(a.isClassInitializer)
    }

    @Test
    fun `invalid string is a definition error and leaves the table unchanged`() {
        val table = SignatureTable()
        val before = table.intern("max(I;I)I")
        val e = assertFailsWith<McvmDefinitionException> { table.intern("max(I;Q)I") }
        assertEquals(DefinitionError.INVALID_SIGNATURE, e.error)
        assertEquals(2, table.size)
        assertSame(before, table.intern("max(I;I)I"))
        // 失敗した intern は通し番号を消費しない
        assertEquals(2, table.intern("min(I;I)I").id)
    }

    @Test
    fun `interning the reserved signature text is a definition error`() {
        val table = SignatureTable()
        val e = assertFailsWith<McvmDefinitionException> { table.intern(CLINIT) }
        assertEquals(DefinitionError.INVALID_SIGNATURE, e.error)
        assertEquals(1, table.size)
    }

    @Test
    fun `reserved text with parentheses is a distinct ordinary signature`() {
        val table = SignatureTable()
        val ordinary = table.intern("$CLINIT()")
        assertNotSame(table.classInitializer, ordinary)
        assertNotEquals(table.classInitializer.id, ordinary.id)
        assertFalse(ordinary.isClassInitializer)
        assertEquals(1, ordinary.id)
        assertSame(ordinary, table.intern("$CLINIT()"))
    }

    @Test
    fun `tables are independent per VM`() {
        val first = SignatureTable()
        val second = SignatureTable()
        assertNotSame(first.intern("f()"), second.intern("f()"))
        assertNotSame(first.classInitializer, second.classInitializer)
    }

    private companion object {
        const val CLINIT = "<clinit>"
    }
}
