// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import net.waclap.mcvm.binary.RecordCodecTest.Companion.sampleFunction
import net.waclap.mcvm.memory.AllocationMeter

/**
 * 復号時の形式の誤りの検出（要件 6.1–6.5, 6.8, 9.8）。
 *
 * 正しいバイト列を 1 か所ずつ壊し、誤りの種類と位置（design の位置の規則）を確かめる。
 */
class RecordDecoderValidationTest {
    /**
     * クラス A（親なし）とネイティブ関数 f() の 52 バイト。
     *
     * 0 識別子 / 4 版 / 6 クラス数 / 10 クラス区画（11 長さ 0x25）/ 15 名前 / 20 親 / 24 メンバー数 / 28 フィールド数 /
     * 32 関数数 / 36 関数区画（37 長さ 7、41 シグネチャ）/ 48 初期化子数
     */
    private val nativeFunction: ByteArray =
        RecordEncoder.encode(listOf(ClassRecord("A", null, 0, 0, listOf(NativeFunctionRecord("f()")))))

    /**
     * クラス A とネイティブの初期化子の 45 バイト。
     *
     * 10 クラス区画（11 長さ 0x1E）/ 32 関数数 0 / 36 初期化子数 1 / 40 初期化子区画（41 長さ 0）
     */
    private val nativeInitializer: ByteArray =
        RecordEncoder.encode(listOf(ClassRecord("A", null, 0, 0, emptyList(), NativeFunctionRecord(NativeBinder.CLASS_INITIALIZER))))

    /**
     * クラス A と通常関数 g() の関数本体を持つバイト列。
     *
     * 36 関数区画 / 48 サイズ / 80 コード長 / 85 シグネチャプール数 / 96 クラスプール数 / 105 文字列プール数 /
     * 114 Long プール数 / 126 アンカー数 / 134 コマンド配列数 / 147 例外テーブル項目数
     */
    private val normalFunction: ByteArray =
        RecordEncoder.encode(listOf(ClassRecord("A", null, 0, 0, listOf(sampleFunction("g()")))))

    @Test
    fun `fixtures decode and have the documented sizes`() {
        assertEquals(52, nativeFunction.size)
        assertEquals(45, nativeInitializer.size)
        assertEquals(1, RecordDecoder.decode(nativeFunction).size)
        assertEquals(1, RecordDecoder.decode(nativeInitializer).size)
        assertEquals(1, RecordDecoder.decode(normalFunction).size)
        assertEquals(0x00000001, normalFunction.intAt(147))
    }

    @Test
    fun `wrong magic is reported at offset 0`() {
        assertError(BinaryFormatError.BAD_MAGIC, 0, nativeFunction.with(0, 0x58))
        assertError(BinaryFormatError.BAD_MAGIC, 0, nativeFunction.with(3, 0x43))
    }

    @Test
    fun `other version is reported with the detected version`() {
        val error = assertError(BinaryFormatError.UNSUPPORTED_VERSION, 4, nativeFunction.with(5, 2))
        assertTrue("2" in error.detail, error.detail)
        assertError(BinaryFormatError.UNSUPPORTED_VERSION, 4, nativeFunction.with(4, 1).with(5, 1))
        assertError(BinaryFormatError.UNSUPPORTED_VERSION, 4, nativeFunction.with(5, 0))
    }

    @Test
    fun `cutting the bytes at any position is truncated at the value being read`() {
        for (length in 0 until nativeFunction.size) {
            val expected = when {
                length < 4 -> 0 // magic
                length < 6 -> 4 // version
                length < 15 -> 6 // class count 1 needs at least one 5-byte section header
                else -> 11 // class section length larger than the rest
            }
            assertError(BinaryFormatError.TRUNCATED, expected, nativeFunction.copyOf(length), "length $length")
        }
    }

    @Test
    fun `counts and lengths larger than the rest are truncated`() {
        // two class headers fit in the rest, so the second class runs out at its first byte
        assertError(BinaryFormatError.TRUNCATED, 52, nativeFunction.withInt(6, 2))
        assertError(BinaryFormatError.TRUNCATED, 6, nativeFunction.withInt(6, 9))
        assertError(BinaryFormatError.TRUNCATED, 6, nativeFunction.withInt(6, Int.MAX_VALUE))
        assertError(BinaryFormatError.TRUNCATED, 11, nativeFunction.withInt(11, 0x26))
        assertError(BinaryFormatError.TRUNCATED, 15, nativeFunction.withInt(15, Int.MAX_VALUE))
        assertError(BinaryFormatError.TRUNCATED, 32, nativeFunction.withInt(32, Int.MAX_VALUE))
        assertError(BinaryFormatError.TRUNCATED, 37, nativeFunction.withInt(37, Int.MAX_VALUE))
        assertError(BinaryFormatError.TRUNCATED, 80, normalFunction.withInt(80, Int.MAX_VALUE))
        assertError(BinaryFormatError.TRUNCATED, 85, normalFunction.withInt(85, Int.MAX_VALUE))
        assertError(BinaryFormatError.TRUNCATED, 114, normalFunction.withInt(114, 0x1000_0000))
        assertError(BinaryFormatError.TRUNCATED, 126, normalFunction.withInt(126, 0x1000_0000))
        assertError(BinaryFormatError.TRUNCATED, 134, normalFunction.withInt(134, 0x1000_0000))
        assertError(BinaryFormatError.TRUNCATED, 147, normalFunction.withInt(147, Int.MAX_VALUE))
        assertError(BinaryFormatError.TRUNCATED, 147, normalFunction.withInt(147, 0x5555_5556))
    }

    @Test
    fun `huge counts are rejected before allocating`() {
        val cases = listOf(
            nativeFunction.withInt(6, Int.MAX_VALUE),
            nativeFunction.withInt(32, Int.MAX_VALUE),
            normalFunction.withInt(80, Int.MAX_VALUE),
            normalFunction.withInt(114, 0x1000_0000),
            normalFunction.withInt(126, 0x1000_0000),
            normalFunction.withInt(147, 0x5555_5556),
        )
        for (bytes in cases) {
            val allocated = AllocationMeter.allocatedBytes(iterations = 10, warmup = 10) {
                assertFailsWith<McvmBinaryFormatException> { RecordDecoder.decode(bytes) }
            }
            assertTrue(allocated < 1_000_000, "allocated $allocated bytes")
        }
    }

    @Test
    fun `negative counts and lengths are reported at the field`() {
        assertError(BinaryFormatError.NEGATIVE_LENGTH, 6, nativeFunction.withInt(6, -1))
        assertError(BinaryFormatError.NEGATIVE_LENGTH, 11, nativeFunction.withInt(11, -1))
        assertError(BinaryFormatError.NEGATIVE_LENGTH, 15, nativeFunction.withInt(15, -1))
        assertError(BinaryFormatError.NEGATIVE_LENGTH, 32, nativeFunction.withInt(32, -1))
        assertError(BinaryFormatError.NEGATIVE_LENGTH, 37, nativeFunction.withInt(37, Int.MIN_VALUE))
        assertError(BinaryFormatError.NEGATIVE_LENGTH, 85, normalFunction.withInt(85, -1))
        assertError(BinaryFormatError.NEGATIVE_LENGTH, 147, normalFunction.withInt(147, -1))
    }

    @Test
    fun `section length different from the content is reported at the section start`() {
        // class section: one byte longer (with a byte appended) and one byte shorter
        assertError(BinaryFormatError.LENGTH_MISMATCH, 10, nativeFunction.withInt(11, 0x26) + 0)
        assertError(BinaryFormatError.LENGTH_MISMATCH, 10, nativeFunction.withInt(11, 0x24))
        // function section: shorter than its signature, and longer than its signature
        assertError(BinaryFormatError.LENGTH_MISMATCH, 36, nativeFunction.withInt(37, 6))
        assertError(BinaryFormatError.LENGTH_MISMATCH, 36, nativeFunction.withInt(37, 8))
        // function section beyond the end of its class section
        assertError(BinaryFormatError.LENGTH_MISMATCH, 10, nativeFunction.withInt(37, 0x0C) + ByteArray(5))
    }

    @Test
    fun `native initializer with content is a length mismatch`() {
        val bytes = nativeInitializer.withInt(11, 0x1F).withInt(41, 1) + 0
        assertError(BinaryFormatError.LENGTH_MISMATCH, 40, bytes)
    }

    @Test
    fun `unknown section kinds are reported at the section start`() {
        assertError(BinaryFormatError.UNKNOWN_SECTION, 10, nativeFunction.with(10, 0x02))
        assertError(BinaryFormatError.UNKNOWN_SECTION, 10, nativeFunction.with(10, 0x10))
        assertError(BinaryFormatError.UNKNOWN_SECTION, 36, nativeFunction.with(36, 0xFF))
        assertError(BinaryFormatError.UNKNOWN_SECTION, 36, nativeFunction.with(36, 0x12))
        assertError(BinaryFormatError.UNKNOWN_SECTION, 36, nativeFunction.with(36, 0x13))
        assertError(BinaryFormatError.UNKNOWN_SECTION, 40, nativeInitializer.with(40, 0x10))
        assertError(BinaryFormatError.UNKNOWN_SECTION, 40, nativeInitializer.with(40, 0x11))
        assertError(BinaryFormatError.UNKNOWN_SECTION, 40, nativeInitializer.with(40, 0x01))
    }

    @Test
    fun `invalid utf-8 is reported at the start of the string`() {
        assertError(BinaryFormatError.INVALID_STRING, 15, nativeFunction.with(19, 0xFF))
        assertError(BinaryFormatError.INVALID_STRING, 41, nativeFunction.with(45, 0xC0))
        // an encoded surrogate (ED A0 80) is not valid UTF-8
        val surrogate = RecordEncoder.encode(listOf(ClassRecord("ABC", null, 0, 0, emptyList())))
            .with(19, 0xED).with(20, 0xA0).with(21, 0x80)
        assertError(BinaryFormatError.INVALID_STRING, 15, surrogate)
    }

    @Test
    fun `bytes after the last class are trailing data`() {
        assertError(BinaryFormatError.TRAILING_DATA, 52, nativeFunction + 0)
        assertError(BinaryFormatError.TRAILING_DATA, 10, RecordEncoder.encode(emptyList()) + nativeFunction.copyOfRange(10, 52))
    }

    @Test
    fun `two or more initializers are a duplicate initializer at the count field`() {
        val error = assertError(BinaryFormatError.DUPLICATE_INITIALIZER, 36, nativeInitializer.withInt(36, 2))
        assertTrue("A" in error.detail && "2" in error.detail, error.detail)
        assertError(BinaryFormatError.DUPLICATE_INITIALIZER, 36, nativeInitializer.withInt(36, Int.MAX_VALUE))
    }

    @Test
    fun `negative initializer count is a negative length`() {
        assertError(BinaryFormatError.NEGATIVE_LENGTH, 36, nativeInitializer.withInt(36, -1))
    }

    @Test
    fun `missing initializer section is reported`() {
        // count 1 at the end of the bytes: no room for a section header
        assertError(BinaryFormatError.TRUNCATED, 48, nativeFunction.withInt(48, 1))
        // count 1 followed by another class: the initializer runs past the end of its class section
        val twoClasses = nativeFunction.withInt(6, 2).withInt(48, 1) + nativeFunction.copyOfRange(10, 52)
        assertError(BinaryFormatError.LENGTH_MISMATCH, 10, twoClasses)
    }

    @Test
    fun `names, sizes and signatures are not checked by the decoder`() {
        val records = listOf(
            ClassRecord("not a name!", "", -5, -7, listOf(NativeFunctionRecord("bad"), NativeFunctionRecord("bad"))),
        )
        val decoded = RecordDecoder.decode(RecordEncoder.encode(records))

        assertEquals("not a name!", decoded[0].name)
        assertEquals(-5, decoded[0].memberSize)
        assertEquals(-7, decoded[0].fieldSize)
        assertEquals(listOf("bad", "bad"), decoded[0].functions.map { it.signature })
    }

    private fun assertError(
        expected: BinaryFormatError,
        offset: Int,
        bytes: ByteArray,
        message: String = "",
    ): McvmBinaryFormatException {
        val error = assertFailsWith<McvmBinaryFormatException>(message) { RecordDecoder.decode(bytes) }
        assertEquals(expected, error.error, "$message: ${error.message}")
        assertEquals(offset, error.offset, "$message: ${error.message}")
        return error
    }

    private fun ByteArray.with(index: Int, value: Int): ByteArray = copyOf().also { it[index] = value.toByte() }

    private fun ByteArray.withInt(index: Int, value: Int): ByteArray = copyOf().also {
        for (i in 0 until 4) it[index + i] = (value ushr (24 - 8 * i)).toByte()
    }

    private fun ByteArray.intAt(index: Int): Int =
        (0 until 4).fold(0) { value, i -> (value shl 8) or (this[index + i].toInt() and 0xFF) }
}
