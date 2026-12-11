// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.StackType

/**
 * 型・クラス・メソッドシグネチャの解析と検証を確かめる（要件 1.1–1.8）。
 */
class SignatureParserTest {
    private fun prim(kind: TypeKind, isArray: Boolean = false) = TypeSignature(kind, isArray, null)
    private fun obj(name: String, isArray: Boolean = false) = TypeSignature(TypeKind.OBJECT, isArray, name)

    /** 拒否されたことと、種類・元の文字列・位置・理由が通知されることを確かめる（要件 1.7）。 */
    private fun assertRejected(text: String, position: Int, reason: String, parse: (String) -> Any) {
        val e = assertFailsWith<McvmDefinitionException>("expected rejection of \"$text\"") { parse(text) }
        assertEquals(DefinitionError.INVALID_SIGNATURE, e.error)
        assertTrue(e.detail.contains("\"$text\""), "detail must contain the original string: ${e.detail}")
        assertTrue(e.detail.contains("at $position:"), "detail must contain position $position: ${e.detail}")
        assertTrue(e.detail.contains(reason), "detail must contain reason '$reason': ${e.detail}")
    }

    private fun assertTypeRejected(text: String, position: Int, reason: String) =
        assertRejected(text, position, reason) { SignatureParser.parseType(it) }

    private fun assertMethodRejected(text: String, position: Int, reason: String) =
        assertRejected(text, position, reason) { SignatureParser.parseMethod(it, 0) }

    private fun assertClassRejected(text: String, position: Int, reason: String) =
        assertRejected(text, position, reason) { SignatureParser.parseClassSignature(it) }

    // ---- 型シグネチャ（要件 1.1, 1.2, 1.3） ----

    @Test
    fun `every primitive type character is recognized`() {
        val expected = mapOf(
            "Z" to TypeKind.BOOLEAN, "C" to TypeKind.CHAR, "B" to TypeKind.BYTE, "S" to TypeKind.SHORT,
            "I" to TypeKind.INT, "L" to TypeKind.LONG, "F" to TypeKind.FLOAT, "D" to TypeKind.DOUBLE,
            "T" to TypeKind.STRING,
        )
        for ((text, kind) in expected) {
            val type = SignatureParser.parseType(text)
            assertEquals(prim(kind), type, text)
            assertFalse(type.isArray, text)
            assertNull(type.className, text)
        }
    }

    @Test
    fun `object type keeps its class name`() {
        val type = SignatureParser.parseType("^net.waclap.List")
        assertEquals(TypeKind.OBJECT, type.kind)
        assertEquals("net.waclap.List", type.className)
        assertFalse(type.isArray)
        assertEquals(StackType.OBJECT, type.stackType)
    }

    @Test
    fun `single bracket makes an array of the element type`() {
        assertEquals(prim(TypeKind.INT, isArray = true), SignatureParser.parseType("[I"))
        assertEquals(prim(TypeKind.DOUBLE, isArray = true), SignatureParser.parseType("[D"))
        assertEquals(prim(TypeKind.STRING, isArray = true), SignatureParser.parseType("[T"))
        val objArray = SignatureParser.parseType("[^a.b.C")
        assertEquals(obj("a.b.C", isArray = true), objArray)
        assertEquals(StackType.OBJECT_ARRAY, objArray.stackType)
    }

    @Test
    fun `multi-dimensional arrays are rejected`() {
        assertTypeRejected("[[I", 1, "multi-dimensional array")
        assertTypeRejected("[[[^a", 1, "multi-dimensional array")
        assertMethodRejected("f([[I)", 3, "multi-dimensional array")
    }

    @Test
    fun `invalid type signatures are rejected with position and reason`() {
        assertTypeRejected("X", 0, "unknown type 'X'")
        assertTypeRejected("[Q", 1, "unknown type 'Q'")
        assertTypeRejected("^", 1, "empty class name")
        assertTypeRejected("[^", 2, "empty class name")
        assertTypeRejected("", 0, "empty element")
        assertTypeRejected("[", 1, "empty element")
        assertTypeRejected("II", 1, "unexpected character 'I'")
        assertTypeRejected("^a b", 2, "unexpected character ' '")
        assertTypeRejected("^a;", 2, "unexpected character ';'")
        assertTypeRejected(" I", 0, "unknown type ' '")
    }

    // ---- クラスシグネチャ（要件 1.4） ----

    @Test
    fun `class signature yields the class name`() {
        assertEquals("a.b", SignatureParser.parseClassSignature("^a.b"))
        assertEquals("langmc.basic.Entity", SignatureParser.parseClassSignature("^langmc.basic.Entity"))
        assertEquals("X", SignatureParser.parseClassSignature("^X"))
    }

    @Test
    fun `invalid class signatures are rejected with position and reason`() {
        assertClassRejected("^", 1, "empty class name")
        assertClassRejected("a.b", 0, "missing '^'")
        assertClassRejected("", 0, "missing '^'")
        assertClassRejected("^a;b", 2, "unexpected character ';'")
        assertClassRejected("^a(", 2, "unexpected character '('")
        assertClassRejected("^^a", 1, "empty class name")
        assertClassRejected("[^a", 0, "missing '^'")
    }

    @Test
    fun `class name validity`() {
        assertTrue(SignatureParser.isValidClassName("a"))
        assertTrue(SignatureParser.isValidClassName("langmc.basic.Entity"))
        assertTrue(SignatureParser.isValidClassName("a\$b-1_<x>"))
        assertFalse(SignatureParser.isValidClassName(""))
        for (bad in listOf(";", "(", ")", "[", "^", " ", "\t", "\n")) {
            assertFalse(SignatureParser.isValidClassName("a${bad}b"), "must reject '$bad'")
        }
    }

    // ---- メソッド・コンストラクター（要件 1.5, 1.6） ----

    @Test
    fun `method with params and returns is parsed`() {
        val sig = SignatureParser.parseMethod("pos(^langmc.basic.Entity)I;I;I", 7)
        assertEquals(7, sig.id)
        assertEquals("pos", sig.name)
        assertEquals(listOf(obj("langmc.basic.Entity")), sig.params)
        assertEquals(listOf(prim(TypeKind.INT), prim(TypeKind.INT), prim(TypeKind.INT)), sig.returns)
        assertFalse(sig.isConstructor)
        assertFalse(sig.isClassInitializer)
        assertEquals(1, sig.objectArgCount)
        assertEquals(3, sig.returnCount(StackType.INT))
    }

    @Test
    fun `method with zero params and zero returns is parsed`() {
        val sig = SignatureParser.parseMethod("run()", 0)
        assertEquals("run", sig.name)
        assertEquals(emptyList(), sig.params)
        assertEquals(emptyList(), sig.returns)
        assertFalse(sig.isConstructor)
    }

    @Test
    fun `method with multiple params of mixed types is parsed`() {
        val sig = SignatureParser.parseMethod("f(Z;[L;T;[^a.B;D)[T", 3)
        assertEquals(
            listOf(
                prim(TypeKind.BOOLEAN),
                prim(TypeKind.LONG, isArray = true),
                prim(TypeKind.STRING),
                obj("a.B", isArray = true),
                prim(TypeKind.DOUBLE),
            ),
            sig.params,
        )
        assertEquals(listOf(prim(TypeKind.STRING, isArray = true)), sig.returns)
        assertEquals(1, sig.argCount(StackType.INT))
        assertEquals(1, sig.argCount(StackType.LONG_ARRAY))
        assertEquals(1, sig.argCount(StackType.STRING))
        assertEquals(1, sig.argCount(StackType.OBJECT_ARRAY))
        assertEquals(1, sig.argCount(StackType.LONG))
        assertEquals(0, sig.objectArgCount)
        assertEquals(1, sig.returnCount(StackType.STRING_ARRAY))
    }

    @Test
    fun `method with no params but returns is parsed`() {
        val sig = SignatureParser.parseMethod("max()I", 0)
        assertEquals(emptyList(), sig.params)
        assertEquals(listOf(prim(TypeKind.INT)), sig.returns)
    }

    @Test
    fun `constructor form is recognized`() {
        val ctor = SignatureParser.parseMethod("(I;^a.B)", 2)
        assertTrue(ctor.isConstructor)
        assertEquals("", ctor.name)
        assertEquals(listOf(prim(TypeKind.INT), obj("a.B")), ctor.params)
        assertEquals(emptyList(), ctor.returns)

        val empty = SignatureParser.parseMethod("()", 0)
        assertTrue(empty.isConstructor)
        assertEquals(emptyList(), empty.params)
    }

    @Test
    fun `parsed lists cannot be mutated through a cast`() {
        val sig = SignatureParser.parseMethod("f(I)I", 0)
        for (list in listOf(sig.params, sig.returns)) {
            val mutable = list as? MutableList<*>
            if (mutable != null) assertTrue(runCatching { mutable.clear() }.isFailure)
        }
        assertEquals(1, sig.params.size)
        assertEquals(1, sig.returns.size)
    }

    // ---- 拒否（要件 1.7） ----

    @Test
    fun `invalid method signatures are rejected with position and reason`() {
        assertMethodRejected("f(X)", 2, "unknown type 'X'")
        assertMethodRejected("f()Q", 3, "unknown type 'Q'")
        assertMethodRejected("f(^)", 3, "empty class name")
        assertMethodRejected("f(I;^)", 5, "empty class name")
        assertMethodRejected("f(I;;I)", 4, "empty element")
        assertMethodRejected("f(;I)", 2, "empty element")
        assertMethodRejected("f()I;;I", 5, "empty element")
        assertMethodRejected("f(I", 3, "missing ')'")
        assertMethodRejected("f(", 2, "missing ')'")
        assertMethodRejected("(I;I", 4, "missing ')'")
        assertMethodRejected("f(I;)", 3, "trailing ';'")
        assertMethodRejected("f()I;", 4, "trailing ';'")
        assertMethodRejected("(I)I", 3, "constructor cannot have return types")
        assertMethodRejected("()T", 2, "constructor cannot have return types")
        assertMethodRejected("", 0, "empty name")
        assertMethodRejected("<clinit>", 8, "missing '('")
        assertMethodRejected("f", 1, "missing '('")
        assertMethodRejected("f)(", 1, "unexpected character ')'")
        assertMethodRejected("a b()", 1, "unexpected character ' '")
        assertMethodRejected("f(I)I)", 5, "unexpected character ')'")
        assertMethodRejected("f(I I)", 3, "unexpected character ' '")
        assertMethodRejected("f([)", 3, "empty element")
    }

    // ---- 正規化文字列（要件 1.8） ----

    @Test
    fun `canonical text of a valid input equals the input`() {
        val methods = listOf(
            "pos(^langmc.basic.Entity)I;I;I",
            "max(I;I)I",
            "run()",
            "f(Z;C;B;S;I;L;F;D;T;^a)[Z;[C;[B;[S;[I;[L;[F;[D;[T;[^b.C",
            "()",
            "(I;[^x.Y)",
            "<clinit>()",
        )
        for (text in methods) {
            val sig = SignatureParser.parseMethod(text, 0)
            assertEquals(text, sig.text)
            assertEquals(text, sig.toString())
            val rebuilt = sig.name + "(" + sig.params.joinToString(";") { it.text } + ")" +
                sig.returns.joinToString(";") { it.text }
            assertEquals(text, rebuilt)
        }
        for (text in listOf("Z", "C", "B", "S", "I", "L", "F", "D", "T", "^a.b", "[I", "[^a.b", "[T")) {
            assertEquals(text, SignatureParser.parseType(text).text)
        }
        assertEquals("^a.b", "^" + SignatureParser.parseClassSignature("^a.b"))
    }
}
