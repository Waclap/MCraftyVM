// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.model.mcvmClass

/**
 * `$n` と `#n$k` の解読・読み順・コード末尾越えを確かめる（要件 1.1–1.7）。
 *
 * コードはクラスモデルの組み立て API で作り、確定してから読む。
 */
class OperandDecoderTest {
    private val vm = Mcvm.create()
    private val owner = vm.createClass("a.Owner")
    private val function = owner.createNormalFun("f()")

    private fun confirmedCode(): ByteArray {
        vm.confirm()
        return function.code
    }

    private fun kindOf(obj: McvmObject): BuiltinExceptionKind? =
        BuiltinExceptionKind.entries.firstOrNull { vm.builtins[it] === obj.mcvmClass }

    /** [pc] から `$n` を 1 つ読み、値と進んだ後の位置を返す。 */
    private fun index(code: ByteArray, pc: Int): Pair<Int, Int> {
        var next = pc
        val value = vm.readIndex(code, pc) { next += it }
        return value to next
    }

    @Test
    fun `index round trips with appendIndex and advances by its width`() {
        function.appendIndex(0)
        function.appendIndex(0x7F)
        function.appendIndex(0x80)
        function.appendIndex(0x7FFF)
        val code = confirmedCode()
        assertEquals(0 to 1, index(code, 0))
        assertEquals(0x7F to 2, index(code, 1))
        assertEquals(0x80 to 4, index(code, 2))
        assertEquals(0x7FFF to 6, index(code, 4))
        assertEquals(6, code.size)
    }

    @Test
    fun `one byte constant is unsigned`() {
        function.append(255, 0)
        val code = confirmedCode()
        assertEquals(255, vm.readConst1(code, 0))
        assertEquals(0, vm.readConst1(code, 1))
    }

    @Test
    fun `two byte constant is unsigned big endian`() {
        function.appendConst2(0xFFFF)
        function.appendConst2(0x1234)
        val code = confirmedCode()
        assertEquals(0xFFFF, vm.readConst2(code, 0))
        assertEquals(0x1234, vm.readConst2(code, 2))
    }

    @Test
    fun `four byte constant is signed big endian`() {
        function.appendConst4(-1)
        function.appendConst4(Int.MIN_VALUE)
        function.appendConst4(0x12345678)
        val code = confirmedCode()
        assertEquals(-1, vm.readConst4(code, 0))
        assertEquals(Int.MIN_VALUE, vm.readConst4(code, 4))
        assertEquals(0x12345678, vm.readConst4(code, 8))
    }

    @Test
    fun `multiple operands are read in table order`() {
        function.appendIndex(0x1234)
        function.appendIndex(5)
        function.appendConst4(-2)
        function.append(200)
        val code = confirmedCode()
        var pc = 0
        val first = vm.readIndex(code, pc) { pc += it }
        val second = vm.readIndex(code, pc) { pc += it }
        val third = vm.readConst4(code, pc)
        pc += 4
        val fourth = vm.readConst1(code, pc)
        pc += 1
        assertEquals(listOf(0x1234, 5, -2, 200), listOf(first, second, third, fourth))
        assertEquals(code.size, pc)
    }

    private fun assertInvalidCode(block: () -> Unit) {
        val thrown = assertFailsWith<VmThrow> { block() }
        assertEquals(BuiltinExceptionKind.INVALID_CODE, kindOf(thrown.exception))
    }

    @Test
    fun `reading past the end of code is invalid code`() {
        function.append(0x80)
        function.append(1, 2, 3)
        val code = confirmedCode()
        // 2 バイト形式の $n の 2 バイト目が無い
        assertInvalidCode { vm.readIndex(code.copyOf(1), 0) { } }
        assertInvalidCode { vm.readIndex(code, 4) { } }
        assertInvalidCode { vm.readConst1(code, 4) }
        assertInvalidCode { vm.readConst2(code, 3) }
        assertInvalidCode { vm.readConst4(code, 1) }
    }

    @Test
    fun `invalid code from decoder records the given origin`() {
        function.append(1)
        val code = confirmedCode()
        val thrown = assertFailsWith<VmThrow> { vm.readConst2(code, 0, function, 0) }
        assertEquals(BuiltinExceptionKind.INVALID_CODE, kindOf(thrown.exception))
        assertSame(function, vm.originFunction)
        assertEquals(0, vm.originPc)
        assertFailsWith<VmThrow> { vm.readConst1(code, 1) }
        assertNull(vm.originFunction)
        assertEquals(-1, vm.originPc)
    }
}
