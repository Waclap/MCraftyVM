// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 中間レコードとバイト列の符号化・復号（要件 2.5, 3.1–3.4, 9.1–9.3）。
 */
class RecordCodecTest {
    @Test
    fun `header is the magic followed by version 1`() {
        val bytes = RecordEncoder.encode(emptyList())

        assertContentEquals(hex("4D 43 56 42 00 01"), bytes.copyOfRange(0, 6))
        assertContentEquals(hex("4D 43 56 42 00 01 00000000"), bytes)
    }

    @Test
    fun `class without parent and with a native function matches the hand computed bytes`() {
        val record = ClassRecord("A", null, 2, 3, listOf(NativeFunctionRecord("f()")))

        assertContentEquals(
            hex(
                "4D 43 56 42 00 01 00000001",
                "01 00000025",
                "00000001 41", // name "A"
                "00000000", // parent "" (no parent)
                "00000002 00000003", // member, field
                "00000001", // function count
                "11 00000007 00000003 66 28 29", // native "f()"
                "00000000", // initializer count
            ),
            RecordEncoder.encode(listOf(record)),
        )
    }

    @Test
    fun `normal function matches the hand computed bytes`() {
        val record = ClassRecord("B", "A", 0, 0, listOf(sampleFunction("g()")))

        assertContentEquals(
            hex(
                "4D 43 56 42 00 01 00000001",
                "01 00000099",
                "00000001 42", // name "B"
                "00000001 41", // parent "A"
                "00000000 00000000",
                "00000001",
                "10 0000007A",
                "00000003 67 28 29", // signature "g()"
                SAMPLE_BODY,
                "00000000",
            ),
            RecordEncoder.encode(listOf(record)),
        )
    }

    @Test
    fun `class content without initializer ends with a zero initializer count`() {
        val bytes = RecordEncoder.encode(listOf(ClassRecord("A", null, 0, 0, listOf(sampleFunction("g()")))))

        assertContentEquals(hex("00 00 00 00"), bytes.copyOfRange(bytes.size - 4, bytes.size))
    }

    @Test
    fun `native initializer is written as an empty 0x13 section after the functions`() {
        val record = ClassRecord(
            "A", null, 0, 0,
            listOf(NativeFunctionRecord("f()")),
            NativeFunctionRecord(NativeBinder.CLASS_INITIALIZER),
        )
        val bytes = RecordEncoder.encode(listOf(record))

        val tail = hex("00 00 00 01 13 00 00 00 00")
        assertContentEquals(tail, bytes.copyOfRange(bytes.size - tail.size, bytes.size))
    }

    @Test
    fun `normal initializer is written as a 0x12 section holding the function body without signature`() {
        val record = ClassRecord("A", null, 0, 0, emptyList(), sampleFunction(NativeBinder.CLASS_INITIALIZER))

        assertContentEquals(
            hex(
                "4D 43 56 42 00 01 00000001",
                "01 00000091",
                "00000001 41",
                "00000000",
                "00000000 00000000",
                "00000000", // no functions
                "00000001", // initializer count
                "12 00000073",
                SAMPLE_BODY,
            ),
            RecordEncoder.encode(listOf(record)),
        )
    }

    @Test
    fun `encoding the same records twice gives the same bytes`() {
        val records = listOf(
            ClassRecord("A", null, 1, 2, listOf(sampleFunction("g()"), NativeFunctionRecord("f()")), NativeFunctionRecord("<clinit>")),
            ClassRecord("B", "A", 0, 1, emptyList(), sampleFunction("<clinit>")),
        )

        assertContentEquals(RecordEncoder.encode(records), RecordEncoder.encode(records))
    }

    @Test
    fun `non ascii strings are written as utf-8`() {
        val bytes = RecordEncoder.encode(listOf(ClassRecord("あ", null, 0, 0, emptyList())))

        assertContentEquals(hex("00000003 E3 81 82"), bytes.copyOfRange(15, 22))
    }

    @Test
    fun `unpaired surrogate in a class name is a write error`() {
        val error = assertFailsWith<McvmBinaryFormatException> {
            RecordEncoder.encode(listOf(ClassRecord("A\uD800", null, 0, 0, emptyList())))
        }

        assertEquals(BinaryFormatError.UNENCODABLE_STRING, error.error)
        assertEquals(-1, error.offset)
        assertTrue("class" in error.detail && "name" in error.detail, error.detail)
    }

    @Test
    fun `unpaired surrogate in a pool tells the class, the function and the item`() {
        val function = NormalFunctionRecord(
            "g()", IntArray(8), ByteArray(0), emptyList(), emptyList(), listOf("ok", "\uDC00"),
            LongArray(0), IntArray(0), emptyList(), IntArray(0),
        )
        val error = assertFailsWith<McvmBinaryFormatException> {
            RecordEncoder.encode(listOf(ClassRecord("Owner", null, 0, 0, listOf(function))))
        }

        assertEquals(BinaryFormatError.UNENCODABLE_STRING, error.error)
        assertEquals(-1, error.offset)
        assertTrue("Owner" in error.detail, error.detail)
        assertTrue("g()" in error.detail, error.detail)
        assertTrue("stringPool[1]" in error.detail, error.detail)
    }

    @Test
    fun `unpaired surrogate in a command of an initializer tells the initializer`() {
        val initializer = NormalFunctionRecord(
            NativeBinder.CLASS_INITIALIZER, IntArray(8), ByteArray(0), emptyList(), emptyList(), emptyList(),
            LongArray(0), IntArray(0), listOf(listOf("say", "\uD800x")), IntArray(0),
        )
        val error = assertFailsWith<McvmBinaryFormatException> {
            RecordEncoder.encode(listOf(ClassRecord("Owner", null, 0, 0, emptyList(), initializer)))
        }

        assertEquals(BinaryFormatError.UNENCODABLE_STRING, error.error)
        assertTrue("<clinit>" in error.detail, error.detail)
        assertTrue("commandArrays[0][1]" in error.detail, error.detail)
    }

    @Test
    fun `zero classes round trip`() {
        assertEquals(emptyList(), roundTrip(emptyList()))
    }

    @Test
    fun `class without functions and empty pools round trip`() {
        val empty = NormalFunctionRecord(
            "e()", IntArray(8), ByteArray(0), emptyList(), emptyList(), emptyList(),
            LongArray(0), IntArray(0), emptyList(), IntArray(0),
        )
        val records = listOf(
            ClassRecord("A", null, 0, 0, emptyList()),
            ClassRecord("B", null, 0, 0, listOf(empty)),
        )

        assertEquals(records, roundTrip(records))
    }

    @Test
    fun `nested parents, non ascii strings and every kind of initializer round trip`() {
        val records = listOf(
            ClassRecord("Base", null, 1, 2, listOf(sampleFunction("g()"), NativeFunctionRecord("f(I)I"))),
            ClassRecord(
                "Child", "Base", 3, 4,
                listOf(
                    NormalFunctionRecord(
                        "日本語(I;L)T",
                        intArrayOf(9, 8, 7, 6, 5, 4, 3, 2),
                        byteArrayOf(-1, 0, 127, -128),
                        listOf("日本語(I;L)T", "g()"),
                        listOf("Base", "Child"),
                        listOf("こんにちは", "😀 emoji", ""),
                        longArrayOf(Long.MIN_VALUE, -1L, Long.MAX_VALUE),
                        intArrayOf(0, 2, 4),
                        listOf(listOf("say あ", "tellraw @a \"😀\""), emptyList()),
                        intArrayOf(0, 1, 2, 1, 2, 0),
                    ),
                ),
                sampleFunction(NativeBinder.CLASS_INITIALIZER),
            ),
            ClassRecord("Grandchild", "Child", 0, 0, emptyList(), NativeFunctionRecord(NativeBinder.CLASS_INITIALIZER)),
            ClassRecord("External", "NotInBytes", 0, 0, emptyList()),
        )

        assertEquals(records, roundTrip(records))
    }

    @Test
    fun `decoded records carry section offsets and the reserved initializer signature`() {
        val records = listOf(
            ClassRecord("A", null, 2, 3, listOf(NativeFunctionRecord("f()"))),
            ClassRecord("B", null, 0, 0, emptyList(), sampleFunction(NativeBinder.CLASS_INITIALIZER)),
        )
        val decoded = RecordDecoder.decode(RecordEncoder.encode(records))

        // header 10 bytes; class A section: 5 header + 0x25 content = 42 bytes
        assertEquals(10, decoded[0].offset)
        assertEquals(10 + 5 + 5 + 4 + 8 + 4, decoded[0].functions[0].offset)
        assertEquals(52, decoded[1].offset)
        val initializer = decoded[1].initializer
        assertIs<NormalFunctionRecord>(initializer)
        assertEquals(NativeBinder.CLASS_INITIALIZER, initializer.signature)
        assertEquals(52 + 5 + 5 + 4 + 8 + 4 + 4, initializer.offset)
        assertNull(decoded[0].initializer)
        assertNull(decoded[0].parentName)
    }

    private fun roundTrip(records: List<ClassRecord>): List<ClassRecord> = RecordDecoder.decode(RecordEncoder.encode(records))

    companion object {
        /** [sampleFunction] の関数本体（シグネチャを除く）。長さ 115 = 0x73 バイト。 */
        const val SAMPLE_BODY = "00000001 00000002 00000003 00000004 00000005 00000006 00000007 00000008 " + // sizes
            "00000001 07 " + // code
            "00000001 00000003 67 28 29 " + // signature pool ["g()"]
            "00000001 00000001 41 " + // class pool ["A"]
            "00000001 00000001 73 " + // string pool ["s"]
            "00000001 0102030405060708 " + // long pool
            "00000001 00000000 " + // anchors [0]
            "00000001 00000001 00000001 78 " + // command arrays [["x"]]
            "00000001 00000000 00000000 00000000" // exception table: 1 entry

        internal fun sampleFunction(signature: String) = NormalFunctionRecord(
            signature,
            intArrayOf(1, 2, 3, 4, 5, 6, 7, 8),
            byteArrayOf(0x07),
            listOf("g()"),
            listOf("A"),
            listOf("s"),
            longArrayOf(0x0102030405060708L),
            intArrayOf(0),
            listOf(listOf("x")),
            intArrayOf(0, 0, 0),
        )

        /** 空白区切りの 16 進表記をバイト列にする。 */
        fun hex(vararg parts: String): ByteArray {
            val digits = parts.joinToString("").filterNot { it.isWhitespace() }
            return ByteArray(digits.length / 2) { digits.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
    }
}
