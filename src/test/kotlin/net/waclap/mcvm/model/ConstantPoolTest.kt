// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/**
 * 定数プール・コマンド配列・アンカー・例外テーブルの番号付け、不正値の拒否、検索の境界、上限を確かめる（要件 7.1–7.10）。
 *
 * プール・アンカー・コマンド配列・例外テーブルとその検索は確定後専用の読み取りのため、
 * 組み立てを終えてから [confirm] で確定して読む（要件 10.8, 10.9）。クラス名の一覧は確定前に読む。
 */
class ConstantPoolTest {
    private val vm = TestModel()
    private val owner = vm.createClass("Owner")
    private val function = owner.createNormalFun("f()")

    /** アンカーがコード内に収まるよう [codeLength] バイトまでコードを埋めてから VM を確定する。 */
    private fun confirm(codeLength: Int = 0) {
        if (codeLength > function.codeSize) function.append(ByteArray(codeLength - function.codeSize))
        vm.confirm()
    }

    // --- シグネチャプール（要件 7.1, 7.2） ---

    @Test
    fun `signature pool assigns consecutive numbers and returns the first`() {
        assertEquals(0, function.addSignaturePool("a()"))
        assertEquals(1, function.addSignaturePools("b(I)L", "c()", "(I)"))
        assertEquals(4, function.addSignaturePool("d()"))
        confirm()
        val pool = function.signaturePool
        assertEquals(listOf("a()", "b(I)L", "c()", "(I)", "d()"), pool.map { it.text })
        assertSame(vm.signature("b(I)L"), pool[1])
    }

    @Test
    fun `invalid signature is rejected and pool is unchanged`() {
        function.addSignaturePool("a()")
        val single = assertFailsWith<McvmDefinitionException> { function.addSignaturePool("a(X)") }
        assertEquals(DefinitionError.INVALID_SIGNATURE, single.error)
        val multi = assertFailsWith<McvmDefinitionException> { function.addSignaturePools("b()", "c(I;)", "d()") }
        assertEquals(DefinitionError.INVALID_SIGNATURE, multi.error)
        assertEquals(1, function.addSignaturePool("e()"))
        confirm()
        assertEquals(listOf("a()", "e()"), function.signaturePool.map { it.text })
    }

    // --- クラスシグネチャプール（要件 7.1, 7.3） ---

    @Test
    fun `class pool assigns consecutive numbers and keeps names`() {
        assertEquals(0, function.addClassPool("^a.B"))
        assertEquals(1, function.addClassPools("^c", "^d.E"))
        assertEquals(3, function.addClassPool("^NotYetRegistered"))
        assertEquals(listOf("a.B", "c", "d.E", "NotYetRegistered"), function.classPoolNames)
    }

    @Test
    fun `invalid class signature is rejected and pool is unchanged`() {
        function.addClassPool("^a")
        for (invalid in listOf("a", "^", "^a;b", "^[a")) {
            val error = assertFailsWith<McvmDefinitionException> { function.addClassPool(invalid) }
            assertEquals(DefinitionError.INVALID_SIGNATURE, error.error)
        }
        val multi = assertFailsWith<McvmDefinitionException> { function.addClassPools("^b", "c", "^d") }
        assertEquals(DefinitionError.INVALID_SIGNATURE, multi.error)
        assertEquals(listOf("a"), function.classPoolNames)
    }

    // --- 文字列・Long プール（要件 7.1） ---

    @Test
    fun `string pool assigns consecutive numbers and returns the first`() {
        assertEquals(0, function.addStringPool("x"))
        assertEquals(1, function.addStringPools("pos[", "]"))
        assertEquals(3, function.addStringPool(""))
        confirm()
        assertContentEquals(arrayOf("x", "pos[", "]", ""), function.stringPool)
    }

    @Test
    fun `long pool assigns consecutive numbers and returns the first`() {
        assertEquals(0, function.addLongPool(1L))
        assertEquals(1, function.addLongPools(Long.MIN_VALUE, Long.MAX_VALUE, -1L))
        assertEquals(4, function.addLongPool(0L))
        confirm()
        assertContentEquals(longArrayOf(1L, Long.MIN_VALUE, Long.MAX_VALUE, -1L, 0L), function.longPool)
    }

    // --- コマンド配列（要件 7.4） ---

    @Test
    fun `command array is kept as one entry and its number is returned`() {
        assertEquals(0, function.addCommandArray("say", "hello"))
        assertEquals(1, function.addCommandArray())
        assertEquals(2, function.addCommandArray("tp"))
        confirm()
        val arrays = function.commandArrays
        assertEquals(3, arrays.size)
        assertContentEquals(arrayOf("say", "hello"), arrays[0])
        assertContentEquals(emptyArray(), arrays[1])
        assertContentEquals(arrayOf("tp"), arrays[2])
    }

    @Test
    fun `command array is not affected by later changes to the source array`() {
        val source = arrayOf("a", "b")
        function.addCommandArray(*source)
        source[0] = "changed"
        confirm()
        assertContentEquals(arrayOf("a", "b"), function.commandArrays[0])
    }

    // --- アンカー（要件 7.5, 7.6） ---

    @Test
    fun `addAnchor records the position and returns its number`() {
        assertEquals(0, function.addAnchor(0))
        assertEquals(1, function.addAnchor(12))
        confirm(codeLength = 12)
        assertContentEquals(intArrayOf(0, 12), function.anchors)
    }

    @Test
    fun `created anchor is placed at the current code end`() {
        val anchor = function.createAnchor()
        assertEquals(0, anchor)
        function.append(1, 2, 3)
        function.placeAnchor(anchor)
        function.append(4)
        confirm()
        assertContentEquals(intArrayOf(3), function.anchors)
    }

    @Test
    fun `setAnchor updates the position`() {
        val created = function.createAnchor()
        val added = function.addAnchor(4)
        function.setAnchor(created, 10)
        function.setAnchor(added, 0)
        confirm(codeLength = 10)
        assertContentEquals(intArrayOf(10, 0), function.anchors)
    }

    @Test
    fun `invalid anchor number and negative position are rejected`() {
        function.addAnchor(5)
        for (invalid in intArrayOf(-1, 1, 100)) {
            assertEquals(
                DefinitionError.INVALID_ANCHOR,
                assertFailsWith<McvmDefinitionException> { function.setAnchor(invalid, 0) }.error,
            )
            assertEquals(
                DefinitionError.INVALID_ANCHOR,
                assertFailsWith<McvmDefinitionException> { function.placeAnchor(invalid) }.error,
            )
        }
        assertEquals(
            DefinitionError.OPERAND_OUT_OF_RANGE,
            assertFailsWith<McvmDefinitionException> { function.setAnchor(0, -1) }.error,
        )
        assertEquals(
            DefinitionError.OPERAND_OUT_OF_RANGE,
            assertFailsWith<McvmDefinitionException> { function.addAnchor(-1) }.error,
        )
        confirm(codeLength = 5)
        assertContentEquals(intArrayOf(5), function.anchors)
    }

    // --- 例外テーブル（要件 7.7, 7.8） ---

    @Test
    fun `exception handlers are kept in insertion order`() {
        val start = function.addAnchor(0)
        val end = function.addAnchor(10)
        val handler = function.addAnchor(20)
        assertEquals(0, function.addExceptionHandler(start, end, handler))
        assertEquals(1, function.addExceptionHandler(start, handler, end))
        confirm(codeLength = 20)
        assertContentEquals(intArrayOf(start, end, handler, start, handler, end), function.exceptionTable)
    }

    @Test
    fun `findHandler includes start and excludes end`() {
        val start = function.addAnchor(4)
        val end = function.addAnchor(8)
        val handler = function.addAnchor(30)
        function.addExceptionHandler(start, end, handler)
        confirm(codeLength = 30)
        assertEquals(-1, function.findHandler(3))
        assertEquals(30, function.findHandler(4))
        assertEquals(30, function.findHandler(7))
        assertEquals(-1, function.findHandler(8))
    }

    @Test
    fun `findHandler returns the first added entry when ranges overlap`() {
        val a0 = function.addAnchor(0)
        val a10 = function.addAnchor(10)
        val a5 = function.addAnchor(5)
        val a20 = function.addAnchor(20)
        val first = function.addAnchor(100)
        val second = function.addAnchor(200)
        function.addExceptionHandler(a5, a20, first)
        function.addExceptionHandler(a0, a10, second)
        confirm(codeLength = 200)
        assertEquals(200, function.findHandler(2))
        assertEquals(100, function.findHandler(5))
        assertEquals(100, function.findHandler(9))
        assertEquals(100, function.findHandler(15))
        assertEquals(-1, function.findHandler(20))
    }

    @Test
    fun `findHandler returns -1 without entries`() {
        confirm()
        assertEquals(-1, function.findHandler(0))
    }

    @Test
    fun `findHandler follows anchors moved later`() {
        val start = function.createAnchor()
        val end = function.createAnchor()
        val handler = function.createAnchor()
        function.addExceptionHandler(start, end, handler)
        function.placeAnchor(start)
        function.append(0, 0, 0, 0)
        function.placeAnchor(end)
        function.placeAnchor(handler)
        confirm()
        assertEquals(4, function.findHandler(0))
        assertEquals(-1, function.findHandler(4))
    }

    @Test
    fun `negative anchor number in exception handler is rejected`() {
        val anchor = function.addAnchor(0)
        for (args in listOf(intArrayOf(-1, anchor, anchor), intArrayOf(anchor, -1, anchor), intArrayOf(anchor, anchor, -1))) {
            val error = assertFailsWith<McvmDefinitionException> {
                function.addExceptionHandler(args[0], args[1], args[2])
            }
            assertEquals(DefinitionError.INVALID_ANCHOR, error.error)
        }
        confirm()
        assertContentEquals(IntArray(0), function.exceptionTable)
    }

    // --- 上限（要件 7.9, 7.10） ---

    private fun assertLimit(block: () -> Unit) {
        assertEquals(DefinitionError.POOL_LIMIT_EXCEEDED, assertFailsWith<McvmDefinitionException> { block() }.error)
    }

    @Test
    fun `signature pool rejects the 0x8000th addition`() {
        assertEquals(0, function.addSignaturePools(*Array(LIMIT - 1) { "a()" }))
        assertLimit { function.addSignaturePools("b()", "c()") }
        assertEquals(LIMIT - 1, function.addSignaturePool("b()"))
        assertLimit { function.addSignaturePool("c()") }
        confirm()
        assertEquals(LIMIT, function.signaturePool.size)
    }

    @Test
    fun `class pool rejects the 0x8000th addition`() {
        assertEquals(0, function.addClassPools(*Array(LIMIT - 1) { "^a" }))
        assertLimit { function.addClassPools("^b", "^c") }
        assertEquals(LIMIT - 1, function.addClassPool("^b"))
        assertLimit { function.addClassPool("^c") }
        assertEquals(LIMIT, function.classPoolNames.size)
    }

    @Test
    fun `anchor table rejects the 0x8000th addition`() {
        repeat(LIMIT / 2) { function.addAnchor(it) }
        repeat(LIMIT / 2) { function.createAnchor() }
        assertLimit { function.addAnchor(0) }
        assertLimit { function.createAnchor() }
        for (anchor in LIMIT / 2..<LIMIT) function.setAnchor(anchor, 0)
        confirm(codeLength = LIMIT / 2)
        assertEquals(LIMIT, function.anchors.size)
    }

    @Test
    fun `command arrays reject the 0x8000th addition`() {
        repeat(LIMIT) { function.addCommandArray("c") }
        assertLimit { function.addCommandArray("c") }
        confirm()
        assertEquals(LIMIT, function.commandArrays.size)
    }

    @Test
    fun `string and long pools accept more than 0x8000 values`() {
        assertEquals(0, function.addStringPools(*Array(LIMIT) { "s" }))
        assertEquals(LIMIT, function.addStringPool("t"))
        assertEquals(0, function.addLongPools(*LongArray(LIMIT) { it.toLong() }))
        assertEquals(LIMIT, function.addLongPool(-1L))
        confirm()
        assertEquals(LIMIT + 1, function.stringPool.size)
        assertEquals(LIMIT + 1, function.longPool.size)
    }

    private companion object {
        const val LIMIT = 0x8000
    }
}
