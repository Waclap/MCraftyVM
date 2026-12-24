// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue
import net.waclap.mcvm.model.ClassInitState
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmPhaseException

/**
 * VM の定義を中間レコードとして収集する [DefinitionCapture] のテスト
 * （要件 1.1–1.7, 2.1–2.4, 3.3, 9.1–9.4）。
 */
class DefinitionCaptureTest {
    /** 3 段継承（Base ← Middle ← Leaf）と、各種の関数・初期化子を持つ確定済みの VM。 */
    private class Fixture {
        val vm = BinaryTestModel()
        val base: McvmClass = vm.createClass("Base", memberSize = 2, fieldSize = 1)
        val middle: McvmClass = vm.createClass("Middle", base, memberSize = 1, fieldSize = 2)
        val leaf: McvmClass = vm.createClass("Leaf", middle, fieldSize = 3)
        val normal: FrameImage = base.createNormalFun("f(I;^Base)L", 1, 2, 3, 4, 5, 6, 7, 8)
        val normalInitializer: FrameImage = middle.createClassInitializer(2, 0, 1, 0, 0, 0, 0, 1)

        init {
            normal.append(0x01, 0x02, 0x03)
            normal.addSignaturePools("f(I;^Base)L", "g()")
            normal.addClassPools("^Leaf", "^Base")
            normal.addStringPools("text", "日本語")
            normal.addLongPools(7L, -1L)
            normal.addCommandArray("say a", "say b")
            normal.addCommandArray()
            val start = normal.addAnchor(0)
            val end = normal.addAnchor(2)
            val handler = normal.addAnchor(3)
            normal.addExceptionHandler(start, end, handler)
            base.createNativeFun("n(I)I").setProcess { }

            normalInitializer.append(0x00, 0x01)
            normalInitializer.addSignaturePool("g()")
            normalInitializer.addClassPool("^Middle")
            normalInitializer.addStringPool("init")
            normalInitializer.addLongPool(42L)
            normalInitializer.addCommandArray("say init")
            val initStart = normalInitializer.addAnchor(0)
            val initEnd = normalInitializer.addAnchor(1)
            val initHandler = normalInitializer.addAnchor(2)
            normalInitializer.addExceptionHandler(initStart, initEnd, initHandler)
            middle.createNormalFun("m()").append(0x00)

            leaf.createNativeClassInitializer().setProcess { }
            vm.confirm()
        }

        fun capture(vararg classes: McvmClass): List<ClassRecord> = DefinitionCapture.capture(vm, classes.toList())
    }

    @Test
    fun `all classes of the VM are captured in registration order`() {
        val fixture = Fixture()

        val records = DefinitionCapture.capture(fixture.vm, fixture.vm.classes)

        assertEquals(listOf("Base", "Middle", "Leaf"), records.map { it.name })
        assertEquals(listOf(null, "Base", "Middle"), records.map { it.parentName })
        assertEquals(listOf(2, 1, 0), records.map { it.memberSize })
        assertEquals(listOf(1, 2, 3), records.map { it.fieldSize })
    }

    @Test
    fun `only the specified classes are captured`() {
        val fixture = Fixture()

        val records = fixture.capture(fixture.base, fixture.middle)

        assertEquals(listOf("Base", "Middle"), records.map { it.name })
    }

    @Test
    fun `a class specified twice is captured once`() {
        val fixture = Fixture()

        val records = fixture.capture(fixture.middle, fixture.base, fixture.middle, fixture.base)

        assertEquals(listOf("Base", "Middle"), records.map { it.name })
    }

    @Test
    fun `ancestors in the targets come before their children even if specified later`() {
        val fixture = Fixture()

        assertEquals(listOf("Base", "Middle", "Leaf"), fixture.capture(fixture.leaf, fixture.middle, fixture.base).map { it.name })
        // 対象外の Middle を挟んでも、対象に含まれる祖先 Base が先に来る。
        assertEquals(listOf("Base", "Leaf"), fixture.capture(fixture.leaf, fixture.base).map { it.name })
    }

    @Test
    fun `a parent outside the targets is recorded by name only`() {
        val fixture = Fixture()

        val records = fixture.capture(fixture.leaf)

        assertEquals(listOf("Leaf"), records.map { it.name })
        assertEquals("Middle", records.single().parentName)
    }

    @Test
    fun `a class of another VM is rejected with its name`() {
        val fixture = Fixture()
        val other = BinaryTestModel()
        val foreign = other.createClass("Foreign")
        other.confirm()

        val error = assertFailsWith<McvmBinaryFormatException> { fixture.capture(fixture.base, foreign) }

        assertEquals(BinaryFormatError.FOREIGN_CLASS, error.error)
        assertEquals(-1, error.offset)
        assertTrue("Foreign" in error.detail, error.detail)
    }

    @Test
    fun `a class with the same name in another VM is rejected`() {
        val fixture = Fixture()
        val other = BinaryTestModel()
        val sameName = other.createClass("Base")
        other.confirm()

        val error = assertFailsWith<McvmBinaryFormatException> { fixture.capture(sameName) }

        assertEquals(BinaryFormatError.FOREIGN_CLASS, error.error)
        assertTrue("Base" in error.detail, error.detail)
    }

    @Test
    fun `member values and initialization state do not affect the records`() {
        val fixture = Fixture()
        val before = DefinitionCapture.capture(fixture.vm, fixture.vm.classes)

        fixture.base[0] = 123
        fixture.base[1] = 456L
        fixture.middle[0] = 789
        fixture.vm.classes.forEach { it.initState = ClassInitState.INITIALIZED }
        val after = DefinitionCapture.capture(fixture.vm, fixture.vm.classes)

        assertEquals(before, after)
    }

    @Test
    fun `an unconfirmed VM is rejected before any other check and stays unconfirmed`() {
        val vm = BinaryTestModel()
        val clazz = vm.createClass("Pending")
        clazz.createNormalFun("run()").append(0x00)
        val other = BinaryTestModel()
        val foreign = other.createClass("Foreign")

        assertFailsWith<IllegalStateException> { DefinitionCapture.capture(vm, listOf(clazz)) }
        // 他 VM のクラスを含んでいても、状態の誤りが先に通知される。
        assertFailsWith<IllegalStateException> { DefinitionCapture.capture(vm, listOf(foreign)) }
        assertFalse(vm.isConfirmed)
    }

    @Test
    fun `every item of a normal function and the signature of a native function are recorded`() {
        val fixture = Fixture()

        val base = fixture.capture(fixture.base).single()

        val expected = NormalFunctionRecord(
            "f(I;^Base)L",
            intArrayOf(1, 2, 3, 4, 5, 6, 7, 8),
            byteArrayOf(0x01, 0x02, 0x03),
            listOf("f(I;^Base)L", "g()"),
            listOf("Leaf", "Base"),
            listOf("text", "日本語"),
            longArrayOf(7L, -1L),
            intArrayOf(0, 2, 3),
            listOf(listOf("say a", "say b"), emptyList()),
            intArrayOf(0, 1, 2),
        )
        assertEquals(listOf(expected, NativeFunctionRecord("n(I)I")), base.functions)
        assertNull(base.initializer)
    }

    @Test
    fun `records hold copies of the internal arrays of the class model`() {
        val fixture = Fixture()
        val record = assertIs<NormalFunctionRecord>(fixture.capture(fixture.base).single().functions[0])

        assertNotSame(fixture.normal.code, record.code)
        assertNotSame(fixture.normal.longPool, record.longPool)
        assertNotSame(fixture.normal.anchors, record.anchors)
        assertNotSame(fixture.normal.exceptionTable, record.exceptionTable)

        record.code[0] = 0x7F
        record.longPool[0] = 0L
        record.anchors[0] = 99
        record.exceptionTable[0] = 99

        assertContentEquals(byteArrayOf(0x01, 0x02, 0x03), fixture.normal.code)
        assertContentEquals(longArrayOf(7L, -1L), fixture.normal.longPool)
        assertContentEquals(intArrayOf(0, 2, 3), fixture.normal.anchors)
        assertContentEquals(intArrayOf(0, 1, 2), fixture.normal.exceptionTable)
    }

    @Test
    fun `a normal class initializer is recorded apart from the functions with every item`() {
        val fixture = Fixture()

        val middle = fixture.capture(fixture.middle).single()

        val expected = NormalFunctionRecord(
            NativeBinder.CLASS_INITIALIZER,
            intArrayOf(2, 0, 1, 0, 0, 0, 0, 1),
            byteArrayOf(0x00, 0x01),
            listOf("g()"),
            listOf("Middle"),
            listOf("init"),
            longArrayOf(42L),
            intArrayOf(0, 1, 2),
            listOf(listOf("say init")),
            intArrayOf(0, 1, 2),
        )
        assertEquals(expected, middle.initializer)
        assertEquals(listOf("m()"), middle.functions.map { it.signature })
    }

    @Test
    fun `a native class initializer is recorded by kind only`() {
        val fixture = Fixture()

        val leaf = fixture.capture(fixture.leaf).single()

        assertEquals(NativeFunctionRecord(NativeBinder.CLASS_INITIALIZER), leaf.initializer)
        assertEquals(emptyList(), leaf.functions)
    }

    @Test
    fun `the reserved name matches the signature text of a class initializer`() {
        val fixture = Fixture()

        assertEquals(NativeBinder.CLASS_INITIALIZER, fixture.normalInitializer.signature.text)
        assertEquals(NativeBinder.CLASS_INITIALIZER, fixture.leaf.initializer?.signature?.text)
    }

    @Test
    fun `capturing an unconfirmed VM is a phase violation with the same message`() {
        val error = assertFailsWith<IllegalStateException> { DefinitionCapture.capture(BinaryTestModel(), emptyList()) }
        assertIs<McvmPhaseException>(error)
        assertEquals("VM is not confirmed: confirm() before writing", error.message)
    }
}
