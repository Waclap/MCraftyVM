// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * VM のフェーズと確定（解決・検証・原子性・詰め）、フェーズ違反を確かめる
 * （要件 9.4, 10.1–10.5, 10.7–10.11, 13.4, 13.6, 15.8）。
 */
class ConfirmTest {
    private val vm = TestModel()
    private val owner = vm.createClass("Owner")

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun assertDefinitionError(expected: DefinitionError, block: () -> Unit): McvmDefinitionException {
        val error = assertFailsWith<McvmDefinitionException> { block() }
        assertEquals(expected, error.error)
        return error
    }

    private fun assertPhaseViolation(operation: String, block: () -> Unit): IllegalStateException {
        val error = assertFailsWith<IllegalStateException> { block() }
        val thrown: Throwable = error
        assertFalse(thrown is McvmDefinitionException)
        assertFalse(thrown is McvmModelException)
        assertContains(error.message.orEmpty(), operation)
        return error
    }

    // --- フェーズの読み取り（要件 10.7） ---

    @Test
    fun `vm starts in registration phase and becomes confirmed`() {
        assertFalse(vm.isConfirmed)
        vm.confirm()
        assertTrue(vm.isConfirmed)
    }

    @Test
    fun `empty vm can be confirmed`() {
        TestModel().confirm()
    }

    // --- 解決（要件 10.1） ---

    @Test
    fun `class pool resolves names including classes registered later`() {
        val function = owner.createNormalFun("f()")
        function.addClassPools("^Owner", "^later.Target", "^Owner")
        val later = vm.createClass("later.Target")
        vm.confirm()
        val pool = function.classPool
        assertEquals(3, pool.size)
        assertSame(owner, pool[0])
        assertSame(later, pool[1])
        assertSame(owner, pool[2])
        assertSame(pool, function.classPool)
    }

    @Test
    fun `unresolved class name is rejected with function and name and can be fixed`() {
        val function = owner.createNormalFun("f(I)")
        function.addClassPools("^Owner", "^Missing")
        val error = assertDefinitionError(DefinitionError.UNRESOLVED_CLASS) { vm.confirm() }
        assertContains(error.detail, "Owner")
        assertContains(error.detail, "f(I)")
        assertContains(error.detail, "Missing")
        assertFalse(vm.isConfirmed)
        assertEquals(listOf("Owner", "Missing"), function.classPoolNames)

        val missing = vm.createClass("Missing")
        vm.confirm()
        assertTrue(vm.isConfirmed)
        assertSame(missing, function.classPool[1])
    }

    // --- アンカー・例外テーブルの検証（要件 10.2, 10.3） ---

    @Test
    fun `unset anchor is rejected and can be fixed`() {
        val function = owner.createNormalFun("f()")
        function.append(1, 2)
        val anchor = function.createAnchor()
        val error = assertDefinitionError(DefinitionError.UNSET_ANCHOR) { vm.confirm() }
        assertContains(error.detail, "f()")
        assertContains(error.detail, "$anchor")
        assertFalse(vm.isConfirmed)
        function.placeAnchor(anchor)
        vm.confirm()
        assertContentEquals(intArrayOf(2), function.anchors)
    }

    @Test
    fun `anchor beyond code length is rejected and anchor at code end is accepted`() {
        val function = owner.createNormalFun("f()")
        function.append(1, 2, 3)
        function.addAnchor(3)
        val beyond = function.addAnchor(4)
        val error = assertDefinitionError(DefinitionError.ANCHOR_OUT_OF_RANGE) { vm.confirm() }
        assertContains(error.detail, "$beyond")
        assertFalse(vm.isConfirmed)
        function.append(4)
        vm.confirm()
        assertContentEquals(intArrayOf(3, 4), function.anchors)
    }

    @Test
    fun `handler referring to missing anchor is rejected for each position`() {
        for (args in listOf(intArrayOf(5, 0, 0), intArrayOf(0, 5, 0), intArrayOf(0, 0, 5))) {
            val model = TestModel()
            val function = model.createClass("C").createNormalFun("f()")
            function.addAnchor(0)
            function.addExceptionHandler(args[0], args[1], args[2])
            val error = assertDefinitionError(DefinitionError.INVALID_HANDLER) { model.confirm() }
            assertContains(error.detail, "f()")
            assertFalse(model.isConfirmed)
        }
    }

    @Test
    fun `handler whose start is after its end is rejected and equal positions are accepted`() {
        val function = owner.createNormalFun("f()")
        function.append(0, 0, 0, 0)
        val a1 = function.addAnchor(1)
        val a3 = function.addAnchor(3)
        function.addExceptionHandler(a1, a1, a3)
        val bad = function.addExceptionHandler(a3, a1, a1)
        val error = assertDefinitionError(DefinitionError.INVALID_HANDLER) { vm.confirm() }
        assertContains(error.detail, "$bad")
        assertFalse(vm.isConfirmed)
        function.setAnchor(a1, 3)
        vm.confirm()
        assertContentEquals(intArrayOf(a1, a1, a3, a3, a1, a1), function.exceptionTable)
    }

    // --- ネイティブ処理の検証（要件 9.4） ---

    @Test
    fun `native function without process is rejected and can be fixed`() {
        val native = owner.createNativeFun("max(I;I)I")
        val error = assertDefinitionError(DefinitionError.MISSING_PROCESS) { vm.confirm() }
        assertContains(error.detail, "Owner")
        assertContains(error.detail, "max(I;I)I")
        assertFalse(vm.isConfirmed)
        val process = NativeProcess { }
        native.setProcess(process)
        vm.confirm()
        assertSame(process, native.process)
    }

    // --- 原子性と最初の問題（要件 10.3, 13.4） ---

    @Test
    fun `failed confirm changes nothing in any function`() {
        val first = owner.createNormalFun("a()")
        first.append(1, 2, 3)
        first.addClassPool("^Owner")
        first.addStringPool("s")
        first.addAnchor(1)
        val second = owner.createNormalFun("b()")
        second.addClassPool("^Missing")
        assertDefinitionError(DefinitionError.UNRESOLVED_CLASS) { vm.confirm() }
        assertFalse(vm.isConfirmed)
        // 登録フェーズのままなので組み立てを続けられ、確定後専用の読み取りは拒否される
        assertPhaseViolation("code") { first.code }
        assertPhaseViolation("classPool") { first.classPool }
        first.append(4)
        first.addStringPool("t")
        assertEquals(4, first.codeSize)
        assertEquals(listOf("Owner"), first.classPoolNames)

        vm.createClass("Missing")
        vm.confirm()
        assertContentEquals(bytes(1, 2, 3, 4), first.code)
        assertContentEquals(arrayOf("s", "t"), first.stringPool)
        assertContentEquals(intArrayOf(1), first.anchors)
    }

    @Test
    fun `first problem in creation order is reported`() {
        owner.createNativeFun("n()")
        val later = owner.createNormalFun("f()")
        later.createAnchor()
        assertDefinitionError(DefinitionError.MISSING_PROCESS) { vm.confirm() }
    }

    // --- 成功時の配列内容と詰め（要件 10.4, 10.8） ---

    @Test
    fun `confirmed function exposes exact arrays and trimmed code`() {
        val function = owner.createNormalFun("f()")
        function.append(1, 2, 3)
        assertEquals(DefinitionError.INVALID_ANCHOR, assertFailsWith<McvmDefinitionException> { function.setAnchor(0, 0) }.error)
        function.addSignaturePools("g(I)L", "(I)")
        function.addClassPool("^Owner")
        function.addStringPools("x", "y")
        function.addLongPools(1L, -1L)
        function.addCommandArray("say", "hi")
        val start = function.addAnchor(0)
        val end = function.addAnchor(2)
        val handler = function.addAnchor(3)
        function.addExceptionHandler(start, end, handler)
        vm.confirm()

        val code = function.code
        assertContentEquals(bytes(1, 2, 3), code)
        assertEquals(function.codeSize, code.size)
        assertSame(code, function.code)
        assertEquals(listOf(vm.signature("g(I)L"), vm.signature("(I)")), function.signaturePool.toList())
        assertSame(function.signaturePool, function.signaturePool)
        assertContentEquals(arrayOf(owner), function.classPool)
        assertContentEquals(arrayOf("x", "y"), function.stringPool)
        assertSame(function.stringPool, function.stringPool)
        assertContentEquals(longArrayOf(1L, -1L), function.longPool)
        assertSame(function.longPool, function.longPool)
        assertEquals(1, function.commandArrays.size)
        assertContentEquals(arrayOf("say", "hi"), function.commandArrays[0])
        assertSame(function.commandArrays, function.commandArrays)
        assertContentEquals(intArrayOf(0, 2, 3), function.anchors)
        assertSame(function.anchors, function.anchors)
        assertContentEquals(intArrayOf(start, end, handler), function.exceptionTable)
        assertSame(function.exceptionTable, function.exceptionTable)
        assertEquals(3, function.findHandler(1))
        assertEquals(-1, function.findHandler(2))
    }

    @Test
    fun `confirm trims untrimmed code of every function`() {
        val a = owner.createNormalFun("a()")
        val b = owner.createNormalFun("b()")
        a.append(ByteArray(17) { it.toByte() })
        b.append(9)
        b.trimCode()
        vm.confirm()
        assertEquals(17, a.code.size)
        assertContentEquals(ByteArray(17) { it.toByte() }, a.code)
        assertContentEquals(bytes(9), b.code)
    }

    @Test
    fun `empty function has empty arrays after confirm`() {
        val function = owner.createNormalFun("f()")
        vm.confirm()
        assertEquals(0, function.code.size)
        assertEquals(0, function.signaturePool.size)
        assertEquals(0, function.classPool.size)
        assertEquals(0, function.stringPool.size)
        assertEquals(0, function.longPool.size)
        assertEquals(0, function.commandArrays.size)
        assertEquals(0, function.anchors.size)
        assertEquals(0, function.exceptionTable.size)
        assertEquals(-1, function.findHandler(0))
    }

    // --- 確定後の作成・変更の拒否（要件 10.5, 13.4, 13.6） ---

    @Test
    fun `creation operations are rejected after confirm before argument checks`() {
        owner.createNormalFun("f()")
        vm.confirm()
        val classes = vm.classes.toList()
        assertPhaseViolation("createClass") { vm.createClass("New") }
        // 引数が不正でもフェーズ違反が先に通知される
        assertPhaseViolation("createClass") { vm.createClass("bad name", owner, -1) }
        assertPhaseViolation("createClass") { vm.createClass("New", "Missing") }
        assertPhaseViolation("createNormalFun") { owner.createNormalFun("g()") }
        assertPhaseViolation("createNormalFun") { owner.createNormalFun("f()", varSize = -1) }
        assertPhaseViolation("createNormalFun") { owner.createNormalFun("bad(X)") }
        assertPhaseViolation("createNativeFun") { owner.createNativeFun("h()") }
        assertPhaseViolation("createNativeFun") { owner.createNativeFun("f()") }
        assertPhaseViolation("createClassInitializer") { owner.createClassInitializer() }
        assertPhaseViolation("createClassInitializer") { owner.createClassInitializer(varSize = -1) }
        assertPhaseViolation("createNativeClassInitializer") { owner.createNativeClassInitializer() }
        assertEquals(classes, vm.classes)
        assertEquals(null, vm.findClass("New"))
        assertEquals(1, owner.functions.size)
        assertEquals(1, vm.allFunctions.size)
        assertEquals(null, owner.initializer)
    }

    @Test
    fun `definition changes are rejected after confirm and nothing changes`() {
        val function = owner.createNormalFun("f()")
        function.append(1, 2)
        function.addSignaturePool("g()")
        function.addClassPool("^Owner")
        function.addStringPool("s")
        function.addLongPool(5L)
        function.addCommandArray("c")
        val anchor = function.addAnchor(0)
        function.addExceptionHandler(anchor, anchor, anchor)
        val native = owner.createNativeFun("n()")
        val process = NativeProcess { }
        native.setProcess(process)
        vm.confirm()

        assertPhaseViolation("append") { function.append(3) }
        assertPhaseViolation("append") { function.append(999) }
        assertPhaseViolation("append") { function.append(bytes(3)) }
        assertPhaseViolation("appendIndex") { function.appendIndex(1) }
        assertPhaseViolation("appendIndex") { function.appendIndex(-1) }
        assertPhaseViolation("appendConst2") { function.appendConst2(1) }
        assertPhaseViolation("appendConst2") { function.appendConst2(-1) }
        assertPhaseViolation("appendConst4") { function.appendConst4(1) }
        assertPhaseViolation("trimCode") { function.trimCode() }
        assertPhaseViolation("addSignaturePool") { function.addSignaturePool("h()") }
        assertPhaseViolation("addSignaturePool") { function.addSignaturePool("bad(X)") }
        assertPhaseViolation("addSignaturePools") { function.addSignaturePools("h()") }
        assertPhaseViolation("addClassPool") { function.addClassPool("^Owner") }
        assertPhaseViolation("addClassPool") { function.addClassPool("bad") }
        assertPhaseViolation("addClassPools") { function.addClassPools("^Owner") }
        assertPhaseViolation("addStringPool") { function.addStringPool("t") }
        assertPhaseViolation("addStringPools") { function.addStringPools("t") }
        assertPhaseViolation("addLongPool") { function.addLongPool(6L) }
        assertPhaseViolation("addLongPools") { function.addLongPools(6L) }
        assertPhaseViolation("addCommandArray") { function.addCommandArray("d") }
        assertPhaseViolation("addAnchor") { function.addAnchor(1) }
        assertPhaseViolation("addAnchor") { function.addAnchor(-1) }
        assertPhaseViolation("createAnchor") { function.createAnchor() }
        assertPhaseViolation("placeAnchor") { function.placeAnchor(anchor) }
        assertPhaseViolation("placeAnchor") { function.placeAnchor(99) }
        assertPhaseViolation("setAnchor") { function.setAnchor(anchor, 1) }
        assertPhaseViolation("setAnchor") { function.setAnchor(99, -1) }
        assertPhaseViolation("addExceptionHandler") { function.addExceptionHandler(anchor, anchor, anchor) }
        assertPhaseViolation("addExceptionHandler") { function.addExceptionHandler(-1, -1, -1) }
        assertPhaseViolation("setProcess") { native.setProcess { } }

        assertContentEquals(bytes(1, 2), function.code)
        assertEquals(2, function.codeSize)
        assertEquals(listOf(vm.signature("g()")), function.signaturePool.toList())
        assertContentEquals(arrayOf(owner), function.classPool)
        assertEquals(listOf("Owner"), function.classPoolNames)
        assertContentEquals(arrayOf("s"), function.stringPool)
        assertContentEquals(longArrayOf(5L), function.longPool)
        assertEquals(1, function.commandArrays.size)
        assertContentEquals(intArrayOf(0), function.anchors)
        assertContentEquals(intArrayOf(anchor, anchor, anchor), function.exceptionTable)
        assertSame(process, native.process)
    }

    @Test
    fun `second confirm is rejected and nothing changes`() {
        val function = owner.createNormalFun("f()")
        function.append(1)
        vm.confirm()
        val code = function.code
        assertPhaseViolation("confirm") { vm.confirm() }
        assertTrue(vm.isConfirmed)
        assertSame(code, function.code)
    }

    // --- 確定前の確定後専用の読み取りの拒否（要件 10.9） ---

    @Test
    fun `confirmed only reads are rejected before confirm and builder reads are allowed`() {
        val function = owner.createNormalFun("f()")
        function.append(1, 2, 3)
        function.addClassPool("^Owner")
        val native = owner.createNativeFun("n()")
        native.setProcess { }

        assertPhaseViolation("code") { function.code }
        assertPhaseViolation("signaturePool") { function.signaturePool }
        assertPhaseViolation("classPool") { function.classPool }
        assertPhaseViolation("stringPool") { function.stringPool }
        assertPhaseViolation("longPool") { function.longPool }
        assertPhaseViolation("anchors") { function.anchors }
        assertPhaseViolation("commandArrays") { function.commandArrays }
        assertPhaseViolation("exceptionTable") { function.exceptionTable }
        assertPhaseViolation("findHandler") { function.findHandler(0) }
        assertPhaseViolation("process") { native.process }

        assertEquals(3, function.codeSize)
        assertEquals(listOf("Owner"), function.classPoolNames)
        assertEquals(0, function.varListSize)
        assertFalse(vm.isConfirmed)
    }

    @Test
    fun `classPoolNames is a read only view in both phases`() {
        val function = owner.createNormalFun("f()")
        function.addClassPool("^Owner")
        val names = function.classPoolNames
        assertFailsWith<UnsupportedOperationException> { (names as MutableList<String>).add("X") }
        function.addClassPool("^Owner")
        assertEquals(2, names.size)
        vm.confirm()
        assertEquals(listOf("Owner", "Owner"), function.classPoolNames)
    }

    // --- 確定後も可変な実行時状態（要件 10.11） ---

    @Test
    fun `runtime state stays mutable after confirm`() {
        val clazz = vm.createClass("State", memberSize = 2, fieldSize = 1)
        vm.confirm()
        clazz[0] = 7
        clazz[1] = "text"
        assertEquals(7, clazz.getInt(0))
        assertEquals("text", clazz.getString(1))
        val instance = clazz.newInstance()
        instance[0] = 42L
        assertEquals(42L, instance.getLong(0))
        clazz.initState = ClassInitState.IN_PROGRESS
        assertEquals(ClassInitState.IN_PROGRESS, clazz.initState)
        clazz.initState = ClassInitState.INITIALIZED
        assertEquals(ClassInitState.INITIALIZED, clazz.initState)
        assertNotNull(vm.findClass("State"))
        assertSame(vm.signature("x()"), vm.signature("x()"))
    }

    // --- 例外の型の区別（要件 13.6） ---

    @Test
    fun `phase violation is distinguishable from definition and runtime errors`() {
        vm.confirm()
        val phase: Throwable = assertFailsWith<IllegalStateException> { vm.createClass("X") }
        assertFalse(phase is McvmDefinitionException)
        assertFalse(phase is McvmModelException)
        val definition: Throwable = assertFailsWith<McvmDefinitionException> { vm.signature("bad(X)") }
        assertFalse(definition is IllegalStateException)
        val runtime: Throwable = assertFailsWith<McvmModelException> { owner.getInt(0) }
        assertFalse(runtime is IllegalStateException)
        assertFalse(runtime is McvmDefinitionException)
    }

    // --- クラス初期化子の確定（要件 15.8） ---

    @Test
    fun `normal initializer is verified confirmed and frozen like other functions`() {
        val init = owner.createClassInitializer(varSize = 1)
        init.append(1, 2)
        init.addClassPool("^Late")
        val error = assertDefinitionError(DefinitionError.UNRESOLVED_CLASS) { vm.confirm() }
        assertContains(error.detail, "<clinit>")
        val late = vm.createClass("Late")
        vm.confirm()
        assertContentEquals(bytes(1, 2), init.code)
        assertContentEquals(arrayOf(late), init.classPool)
        assertPhaseViolation("append") { init.append(3) }
        assertSame(init, owner.initializer)
    }

    @Test
    fun `native initializer without process blocks confirm`() {
        val init = owner.createNativeClassInitializer()
        val error = assertDefinitionError(DefinitionError.MISSING_PROCESS) { vm.confirm() }
        assertContains(error.detail, "<clinit>")
        assertFalse(vm.isConfirmed)
        init.setProcess { }
        vm.confirm()
        assertIs<NativeProcess>(init.process)
        assertPhaseViolation("setProcess") { init.setProcess { } }
    }
}
