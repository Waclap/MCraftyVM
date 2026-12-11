// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/**
 * バイトコードの追記順・範囲外の拒否・可変長インデックスと定数の形式・コード長・詰めと詰めた後の追記を確かめる（要件 8.1–8.8）。
 *
 * コードの内容は確定後専用の読み取りのため、組み立てを終えてから [confirmedCode] で確定して読む（要件 10.8, 10.9）。
 */
class CodeAppendTest {
    private val vm = TestModel()
    private val owner = vm.createClass("Owner")
    private val function = owner.createNormalFun("f()")

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    /** VM を確定してからコードを読む。 */
    private fun confirmedCode(): ByteArray {
        vm.confirm()
        return function.code
    }

    @Test
    fun `append adds bytes at the end in order`() {
        function.append(1, 2, 3)
        function.append(0xFF)
        function.append(0, 0x80)
        assertEquals(6, function.codeSize)
        assertContentEquals(bytes(1, 2, 3, 0xFF, 0, 0x80), confirmedCode())
    }

    @Test
    fun `out of range byte rejects the whole append and leaves code unchanged`() {
        function.append(7)
        for (invalid in intArrayOf(-1, 256)) {
            val error = assertFailsWith<McvmDefinitionException> { function.append(1, 2, invalid) }
            assertEquals(DefinitionError.INVALID_BYTE, error.error)
            assertEquals(1, function.codeSize)
        }
        assertContentEquals(bytes(7), confirmedCode())
    }

    @Test
    fun `append of byte array adds all bytes in order`() {
        function.append(9)
        function.append(bytes(0x10, 0xFE, 0x00))
        function.append(ByteArray(0))
        assertContentEquals(bytes(9, 0x10, 0xFE, 0x00), confirmedCode())
    }

    @Test
    fun `appendIndex uses one byte up to 0x7F and two bytes up to 0x7FFF`() {
        function.appendIndex(0)
        function.appendIndex(0x7F)
        function.appendIndex(0x80)
        function.appendIndex(0x7FFF)
        function.appendIndex(0x1234)
        assertContentEquals(
            bytes(0x00, 0x7F, 0x80, 0x80, 0xFF, 0xFF, 0x92, 0x34),
            confirmedCode(),
        )
    }

    @Test
    fun `appendIndex rejects out of range values`() {
        function.appendIndex(5)
        for (invalid in intArrayOf(-1, 0x8000, Int.MAX_VALUE, Int.MIN_VALUE)) {
            val error = assertFailsWith<McvmDefinitionException> { function.appendIndex(invalid) }
            assertEquals(DefinitionError.OPERAND_OUT_OF_RANGE, error.error)
        }
        assertContentEquals(bytes(5), confirmedCode())
    }

    @Test
    fun `appendConst2 writes two big endian bytes`() {
        function.appendConst2(0)
        function.appendConst2(0xFFFF)
        function.appendConst2(0x1234)
        assertContentEquals(bytes(0x00, 0x00, 0xFF, 0xFF, 0x12, 0x34), confirmedCode())
    }

    @Test
    fun `appendConst2 rejects out of range values`() {
        for (invalid in intArrayOf(-1, 0x10000)) {
            val error = assertFailsWith<McvmDefinitionException> { function.appendConst2(invalid) }
            assertEquals(DefinitionError.OPERAND_OUT_OF_RANGE, error.error)
        }
        assertEquals(0, function.codeSize)
    }

    @Test
    fun `appendConst4 writes four big endian bytes including negative values`() {
        function.appendConst4(0x12345678)
        function.appendConst4(-1)
        function.appendConst4(Int.MIN_VALUE)
        function.appendConst4(0)
        assertContentEquals(
            bytes(
                0x12, 0x34, 0x56, 0x78,
                0xFF, 0xFF, 0xFF, 0xFF,
                0x80, 0x00, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x00,
            ),
            confirmedCode(),
        )
    }

    @Test
    fun `codeSize tracks the appended length`() {
        assertEquals(0, function.codeSize)
        function.append(1)
        assertEquals(1, function.codeSize)
        function.appendIndex(0x100)
        assertEquals(3, function.codeSize)
        function.appendConst2(1)
        assertEquals(5, function.codeSize)
        function.appendConst4(1)
        assertEquals(9, function.codeSize)
        function.append(ByteArray(100) { it.toByte() })
        assertEquals(109, function.codeSize)
    }

    @Test
    fun `growing code keeps all contents`() {
        val expected = ByteArray(1000) { (it * 7).toByte() }
        for (b in expected) function.append(b.toInt() and 0xFF)
        assertEquals(1000, function.codeSize)
        assertContentEquals(expected, confirmedCode())
    }

    @Test
    fun `trimCode keeps contents and makes the buffer exactly codeSize`() {
        function.append(1, 2, 3, 4, 5)
        function.trimCode()
        assertEquals(5, function.codeSize)
        val code = confirmedCode()
        assertEquals(5, code.size)
        assertEquals(function.codeSize, code.size)
        assertContentEquals(bytes(1, 2, 3, 4, 5), code)
        assertSame(code, function.code)
    }

    @Test
    fun `trimCode on empty code yields empty code`() {
        function.trimCode()
        assertEquals(0, function.codeSize)
        assertEquals(0, confirmedCode().size)
    }

    @Test
    fun `append is accepted after trimCode`() {
        function.append(1, 2)
        function.trimCode()
        function.append(3)
        function.appendConst2(0x0405)
        assertEquals(5, function.codeSize)
        function.trimCode()
        function.append(6)
        assertEquals(6, function.codeSize)
        val code = confirmedCode()
        assertEquals(6, code.size)
        assertContentEquals(bytes(1, 2, 3, 4, 5, 6), code)
    }
}
