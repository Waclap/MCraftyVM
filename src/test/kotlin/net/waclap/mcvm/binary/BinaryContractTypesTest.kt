// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.model.NativeProcess

/**
 * 異常の種類・形式の定数・ネイティブ処理の対応付け・中間レコードの契約（要件 1.7, 3.1, 3.4, 3.5, 5.1, 6.8, 9.4, 9.6）。
 */
class BinaryContractTypesTest {
    @Test
    fun `error kinds cover the fifteen kinds of the design`() {
        assertEquals(
            listOf(
                "BAD_MAGIC", "UNSUPPORTED_VERSION", "TRUNCATED", "LENGTH_MISMATCH", "UNKNOWN_SECTION",
                "NEGATIVE_LENGTH", "INVALID_STRING", "TRAILING_DATA", "DUPLICATE_CLASS", "UNKNOWN_PARENT",
                "UNBOUND_NATIVE", "DEFINITION_REJECTED", "FOREIGN_CLASS", "UNENCODABLE_STRING", "DUPLICATE_INITIALIZER",
            ),
            BinaryFormatError.entries.map { it.name },
        )
    }

    @Test
    fun `exception carries kind, offset, detail and cause in its message`() {
        val cause = IllegalStateException("original")
        val exception = McvmBinaryFormatException(BinaryFormatError.DEFINITION_REJECTED, 17, "class 'A' f()", cause)

        assertIs<IllegalArgumentException>(exception)
        assertEquals(BinaryFormatError.DEFINITION_REJECTED, exception.error)
        assertEquals(17, exception.offset)
        assertEquals("class 'A' f()", exception.detail)
        assertSame(cause, exception.cause)
        val message = exception.message.orEmpty()
        assertTrue("DEFINITION_REJECTED" in message, message)
        assertTrue("17" in message, message)
        assertTrue("class 'A' f()" in message, message)
    }

    @Test
    fun `write-time errors use offset -1 and have no cause by default`() {
        val exception = McvmBinaryFormatException(BinaryFormatError.FOREIGN_CLASS, -1, "Other")

        assertEquals(-1, exception.offset)
        assertNull(exception.cause)
    }

    @Test
    fun `layout constants match the version 1 format`() {
        assertContentEquals(byteArrayOf(0x4D, 0x43, 0x56, 0x42), BinaryLayout.MAGIC)
        assertEquals("MCVB", BinaryLayout.MAGIC.decodeToString())
        assertEquals(1, BinaryLayout.VERSION)
        assertEquals(0x01, BinaryLayout.SECTION_CLASS)
        assertEquals(0x10, BinaryLayout.SECTION_NORMAL_FUNCTION)
        assertEquals(0x11, BinaryLayout.SECTION_NATIVE_FUNCTION)
        assertEquals(0x12, BinaryLayout.SECTION_NORMAL_INITIALIZER)
        assertEquals(0x13, BinaryLayout.SECTION_NATIVE_INITIALIZER)
    }

    @Test
    fun `layout magic cannot be modified through the returned array`() {
        BinaryLayout.MAGIC[0] = 0
        assertEquals(0x4D, BinaryLayout.MAGIC[0].toInt())
    }

    @Test
    fun `binder none never returns a process`() {
        assertNull(NativeBinder.NONE.bind("A", "f()"))
        assertNull(NativeBinder.NONE.bind("A", NativeBinder.CLASS_INITIALIZER))
    }

    @Test
    fun `binder from map returns processes only for registered pairs`() {
        val max = NativeProcess { }
        val init = NativeProcess { }
        val binder = NativeBinder.fromMap(
            mapOf(
                ("Math" to "max(I;I)I") to max,
                ("Math" to NativeBinder.CLASS_INITIALIZER) to init,
            ),
        )

        assertEquals("<clinit>", NativeBinder.CLASS_INITIALIZER)
        assertSame(max, binder.bind("Math", "max(I;I)I"))
        assertSame(init, binder.bind("Math", "<clinit>"))
        assertNull(binder.bind("Math", "min(I;I)I"))
        assertNull(binder.bind("Other", "max(I;I)I"))
        assertNull(binder.bind("Other", NativeBinder.CLASS_INITIALIZER))
    }

    @Test
    fun `binder from map is not affected by later changes to the source map`() {
        val process = NativeProcess { }
        val source = HashMap<Pair<String, String>, NativeProcess>()
        source["A" to "f()"] = process
        val binder = NativeBinder.fromMap(source)

        source.clear()

        assertSame(process, binder.bind("A", "f()"))
    }

    @Test
    fun `records differing only in offset are equal`() {
        assertEquals(normal(offset = 10), normal(offset = 20))
        assertEquals(normal(offset = 10).hashCode(), normal(offset = 20).hashCode())
        assertEquals(NativeFunctionRecord("g()", 5), NativeFunctionRecord("g()", 9))
        assertEquals(classRecord(offset = 3), classRecord(offset = 99))
        assertEquals(classRecord(offset = 3).hashCode(), classRecord(offset = 99).hashCode())
    }

    @Test
    fun `normal function records compare arrays by content`() {
        assertEquals(normal(), normal())
        assertNotEquals(normal(), normal(sizes = intArrayOf(1, 0, 0, 0, 0, 0, 0, 9)))
        assertNotEquals(normal(), normal(code = byteArrayOf(1, 2, 4)))
        assertNotEquals(normal(), normal(longPool = longArrayOf(8L)))
        assertNotEquals(normal(), normal(anchors = intArrayOf(0, 2)))
        assertNotEquals(normal(), normal(exceptionTable = intArrayOf(0, 1, 0)))
        assertNotEquals(normal(), normal(signature = "h()"))
        assertNotEquals(normal(), normal(signaturePool = listOf("x()")))
        assertNotEquals(normal(), normal(classPool = listOf("B")))
        assertNotEquals(normal(), normal(stringPool = listOf("t")))
        assertNotEquals(normal(), normal(commandArrays = listOf(listOf("say z"))))
    }

    @Test
    fun `native and normal records with the same signature differ`() {
        assertNotEquals<FunctionRecord>(NativeFunctionRecord("f()"), normal(signature = "f()"))
        assertNotEquals(NativeFunctionRecord("f()"), NativeFunctionRecord("g()"))
    }

    @Test
    fun `class records compare every item including the initializer`() {
        assertNotEquals(classRecord(), classRecord(initializer = null))
        assertNotEquals(classRecord(), classRecord(initializer = NativeFunctionRecord(NativeBinder.CLASS_INITIALIZER)))
        assertNotEquals(classRecord(), classRecord(name = "B"))
        assertNotEquals(classRecord(), classRecord(parentName = null))
        assertNotEquals(classRecord(), classRecord(memberSize = 9))
        assertNotEquals(classRecord(), classRecord(fieldSize = 9))
        assertNotEquals(classRecord(), classRecord(functions = emptyList()))
    }

    @Test
    fun `class record keeps the offset as a readable property`() {
        assertEquals(42, classRecord(offset = 42).offset)
        assertEquals(-1, classRecord().copy().offset)
        assertEquals(7, normal(offset = 7).offset)
    }

    private fun normal(
        signature: String = "f(I)I",
        sizes: IntArray = intArrayOf(1, 0, 0, 0, 0, 0, 0, 2),
        code: ByteArray = byteArrayOf(1, 2, 3),
        signaturePool: List<String> = listOf("f(I)I"),
        classPool: List<String> = listOf("A"),
        stringPool: List<String> = listOf("s"),
        longPool: LongArray = longArrayOf(7L),
        anchors: IntArray = intArrayOf(0, 1),
        commandArrays: List<List<String>> = listOf(listOf("say a")),
        exceptionTable: IntArray = intArrayOf(0, 1, 1),
        offset: Int = -1,
    ) = NormalFunctionRecord(
        signature, sizes, code, signaturePool, classPool, stringPool, longPool, anchors, commandArrays, exceptionTable, offset,
    )

    private fun classRecord(
        name: String = "A",
        parentName: String? = "Base",
        memberSize: Int = 1,
        fieldSize: Int = 2,
        functions: List<FunctionRecord> = listOf(normal(), NativeFunctionRecord("g()")),
        initializer: FunctionRecord? = normal(signature = NativeBinder.CLASS_INITIALIZER),
        offset: Int = -1,
    ) = ClassRecord(name, parentName, memberSize, fieldSize, functions, initializer, offset)
}
