// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.StackType

/**
 * 型シグネチャ・メソッドシグネチャの表現と、異常の種類・初期化状態の定義を確かめる
 * （要件 1.8, 1.9, 1.10, 13.1, 13.2, 15.10）。
 */
class SignatureModelTest {
    private fun prim(kind: TypeKind, isArray: Boolean = false) = TypeSignature(kind, isArray, null)
    private fun obj(name: String, isArray: Boolean = false) = TypeSignature(TypeKind.OBJECT, isArray, name)

    @Test
    fun `type kinds map to the ten type characters`() {
        val codes = TypeKind.entries.map { it.code }
        assertEquals(listOf('Z', 'C', 'B', 'S', 'I', 'L', 'F', 'D', 'T', '^'), codes)
        assertEquals(10, TypeKind.entries.size)
    }

    @Test
    fun `every type character maps to its stack type for scalars and arrays`() {
        val expected = mapOf(
            TypeKind.BOOLEAN to (StackType.INT to StackType.INT_ARRAY),
            TypeKind.CHAR to (StackType.INT to StackType.INT_ARRAY),
            TypeKind.BYTE to (StackType.INT to StackType.INT_ARRAY),
            TypeKind.SHORT to (StackType.INT to StackType.INT_ARRAY),
            TypeKind.INT to (StackType.INT to StackType.INT_ARRAY),
            TypeKind.FLOAT to (StackType.INT to StackType.INT_ARRAY),
            TypeKind.LONG to (StackType.LONG to StackType.LONG_ARRAY),
            TypeKind.DOUBLE to (StackType.LONG to StackType.LONG_ARRAY),
            TypeKind.STRING to (StackType.STRING to StackType.STRING_ARRAY),
        )
        for ((kind, types) in expected) {
            assertEquals(types.first, prim(kind).stackType, "$kind")
            assertEquals(types.second, prim(kind, isArray = true).stackType, "[$kind")
        }
        assertEquals(StackType.OBJECT, obj("a.B").stackType)
        assertEquals(StackType.OBJECT_ARRAY, obj("a.B", isArray = true).stackType)
    }

    @Test
    fun `type signature text is the canonical form`() {
        assertEquals("I", prim(TypeKind.INT).text)
        assertEquals("[D", prim(TypeKind.DOUBLE, isArray = true).text)
        assertEquals("T", prim(TypeKind.STRING).text)
        assertEquals("^net.waclap.List", obj("net.waclap.List").text)
        assertEquals("[^net.waclap.List", obj("net.waclap.List", isArray = true).text)
        assertEquals("[^net.waclap.List", obj("net.waclap.List", isArray = true).toString())
    }

    @Test
    fun `type signatures compare by value`() {
        assertEquals(obj("a.B", isArray = true), obj("a.B", isArray = true))
        assertEquals(obj("a.B", isArray = true).hashCode(), obj("a.B", isArray = true).hashCode())
        assertEquals(prim(TypeKind.INT), prim(TypeKind.INT))
        assertNotEquals(prim(TypeKind.INT), prim(TypeKind.INT, isArray = true))
        assertNotEquals(prim(TypeKind.INT), prim(TypeKind.FLOAT))
        assertNotEquals(obj("a.B"), obj("a.C"))
        assertNull(prim(TypeKind.LONG).className)
        assertEquals("a.B", obj("a.B").className)
    }

    @Test
    fun `method signature counts arguments and returns per stack type`() {
        val params = listOf(
            prim(TypeKind.INT), prim(TypeKind.BOOLEAN), prim(TypeKind.DOUBLE),
            obj("a.B"), obj("a.C"), prim(TypeKind.STRING, isArray = true),
            prim(TypeKind.FLOAT, isArray = true),
        )
        val returns = listOf(prim(TypeKind.LONG), obj("a.B", isArray = true))
        val text = "f(I;Z;D;^a.B;^a.C;[T;[F)L;[^a.B"
        val sig = MethodSignature(3, "f", params, returns, text)

        assertEquals(2, sig.argCount(StackType.INT))
        assertEquals(1, sig.argCount(StackType.LONG))
        assertEquals(0, sig.argCount(StackType.STRING))
        assertEquals(2, sig.argCount(StackType.OBJECT))
        assertEquals(1, sig.argCount(StackType.INT_ARRAY))
        assertEquals(0, sig.argCount(StackType.LONG_ARRAY))
        assertEquals(1, sig.argCount(StackType.STRING_ARRAY))
        assertEquals(0, sig.argCount(StackType.OBJECT_ARRAY))
        assertEquals(2, sig.objectArgCount)

        for (type in StackType.entries) {
            val expected = when (type) {
                StackType.LONG, StackType.OBJECT_ARRAY -> 1
                else -> 0
            }
            assertEquals(expected, sig.returnCount(type), "returns $type")
        }
    }

    @Test
    fun `method signature keeps its parts and canonical text`() {
        val sig = MethodSignature(5, "get", listOf(prim(TypeKind.INT)), listOf(obj("a.B")), "get(I)^a.B")
        assertEquals(5, sig.id)
        assertEquals("get", sig.name)
        assertEquals(listOf(prim(TypeKind.INT)), sig.params)
        assertEquals(listOf(obj("a.B")), sig.returns)
        assertEquals("get(I)^a.B", sig.text)
        assertEquals("get(I)^a.B", sig.toString())
        assertFalse(sig.isConstructor)
        assertFalse(sig.isClassInitializer)
    }

    @Test
    fun `constructor form has no name and no returns`() {
        val ctor = MethodSignature(1, "", listOf(prim(TypeKind.INT), obj("a.B")), emptyList(), "(I;^a.B)")
        assertTrue(ctor.isConstructor)
        assertFalse(ctor.isClassInitializer)
        assertTrue(ctor.returns.isEmpty())
        for (type in StackType.entries) assertEquals(0, ctor.returnCount(type))
        assertEquals(1, ctor.argCount(StackType.INT))
        assertEquals(1, ctor.objectArgCount)
    }

    @Test
    fun `class initializer signature is marked and is not a constructor`() {
        val clinit = MethodSignature(0, "<clinit>", emptyList(), emptyList(), "<clinit>", isClassInitializer = true)
        assertTrue(clinit.isClassInitializer)
        assertFalse(clinit.isConstructor)
        assertEquals("<clinit>", clinit.text)
        val plain = MethodSignature(1, "<clinit>", emptyList(), emptyList(), "<clinit>()")
        assertFalse(plain.isClassInitializer)
        assertNotEquals(clinit, plain)
    }

    @Test
    fun `method signature hash is its id and equality is identity`() {
        val a = MethodSignature(7, "f", emptyList(), emptyList(), "f()")
        val b = MethodSignature(7, "f", emptyList(), emptyList(), "f()")
        assertEquals(7, a.hashCode())
        assertEquals(a, a)
        assertNotEquals(a, b)
    }

    @Test
    fun `definition errors have sixteen kinds including duplicate class initializer`() {
        assertEquals(16, DefinitionError.entries.size)
        assertTrue(DefinitionError.DUPLICATE_CLASS_INITIALIZER in DefinitionError.entries)
        val names = DefinitionError.entries.map { it.name }
        assertFalse(names.any { "LINKED" in it || "CONFIRMED" in it || "PHASE" in it })
    }

    @Test
    fun `definition exception message contains the kind and the target`() {
        val e = McvmDefinitionException(DefinitionError.INVALID_SIGNATURE, "'f(Q)' at 2: unknown type 'Q'")
        assertIs<IllegalArgumentException>(e)
        assertEquals(DefinitionError.INVALID_SIGNATURE, e.error)
        assertEquals("'f(Q)' at 2: unknown type 'Q'", e.detail)
        val message = e.message ?: ""
        assertTrue("INVALID_SIGNATURE" in message, message)
        assertTrue("f(Q)" in message, message)
    }

    @Test
    fun `model faults have seven kinds`() {
        assertEquals(
            listOf(
                ModelFault.FIELD_INDEX_OUT_OF_RANGE,
                ModelFault.MEMBER_INDEX_OUT_OF_RANGE,
                ModelFault.FIELD_TYPE_MISMATCH,
                ModelFault.MEMBER_TYPE_MISMATCH,
                ModelFault.CLASS_CAST,
                ModelFault.METHOD_NOT_FOUND,
                ModelFault.FOREIGN_OBJECT,
            ),
            ModelFault.entries,
        )
    }

    @Test
    fun `class init state has four values`() {
        assertEquals(
            listOf(
                ClassInitState.NOT_INITIALIZED,
                ClassInitState.IN_PROGRESS,
                ClassInitState.INITIALIZED,
                ClassInitState.FAILED,
            ),
            ClassInitState.entries,
        )
        assertSame(ClassInitState.FAILED, ClassInitState.valueOf("FAILED"))
    }
}
