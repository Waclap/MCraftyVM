// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.ClassInitState
import net.waclap.mcvm.model.DefinitionError
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmDefinitionException
import net.waclap.mcvm.model.NativeFunction
import net.waclap.mcvm.model.NativeProcess

/**
 * 中間レコードをビルダー API で VM に登録する [DefinitionLoader] のテスト
 * （要件 4.1–4.6, 5.1–5.3, 6.6, 6.7, 9.4–9.7）。
 */
class DefinitionLoaderTest {
    private fun normal(
        signature: String,
        code: ByteArray = byteArrayOf(0x00),
        sizes: IntArray = IntArray(8),
        signaturePool: List<String> = emptyList(),
        classPool: List<String> = emptyList(),
        stringPool: List<String> = emptyList(),
        longPool: LongArray = LongArray(0),
        anchors: IntArray = IntArray(0),
        commandArrays: List<List<String>> = emptyList(),
        exceptionTable: IntArray = IntArray(0),
        offset: Int = -1,
    ) = NormalFunctionRecord(
        signature, sizes, code, signaturePool, classPool, stringPool, longPool, anchors, commandArrays, exceptionTable, offset,
    )

    /** 全種類のプール・アンカー・例外テーブルを持つ通常関数。 */
    private fun fullFunction(signature: String) = normal(
        signature,
        code = byteArrayOf(0x01, 0x02, 0x03),
        sizes = intArrayOf(1, 2, 3, 4, 5, 6, 7, 8),
        signaturePool = listOf("g()", signature),
        classPool = listOf("Leaf", "Base"),
        stringPool = listOf("text", "日本語"),
        longPool = longArrayOf(7L, -1L),
        anchors = intArrayOf(3, 0, 2),
        commandArrays = listOf(listOf("say a", "say b"), emptyList()),
        exceptionTable = intArrayOf(1, 2, 0, 1, 0, 2),
    )

    private val answer = NativeProcess { it.pushInt(42) }

    /** Base ← Leaf の 2 クラス。Base は通常関数・ネイティブ関数・通常の初期化子、Leaf はネイティブの初期化子を持つ。 */
    private val sampleRecords = listOf(
        ClassRecord(
            "Base", null, 2, 1,
            listOf(fullFunction("f(I;^Base)L"), NativeFunctionRecord("n()I")),
            initializer = normal(
                NativeBinder.CLASS_INITIALIZER,
                code = byteArrayOf(0x00, 0x01),
                sizes = intArrayOf(2, 0, 1, 0, 0, 0, 0, 1),
                signaturePool = listOf("g()"),
                classPool = listOf("Base"),
                stringPool = listOf("init"),
                longPool = longArrayOf(42L),
                anchors = intArrayOf(0, 1, 2),
                commandArrays = listOf(listOf("say init")),
                exceptionTable = intArrayOf(0, 1, 2),
            ),
        ),
        ClassRecord("Leaf", "Base", 1, 3, emptyList(), initializer = NativeFunctionRecord(NativeBinder.CLASS_INITIALIZER)),
    )

    private val leafInitializer = NativeProcess { it.findClass("Leaf")?.set(0, 99) }

    private val sampleNatives = NativeBinder.fromMap(
        mapOf(("Base" to "n()I") to answer, ("Leaf" to NativeBinder.CLASS_INITIALIZER) to leafInitializer),
    )

    @Test
    fun `classes are registered in record order and the VM stays unconfirmed`() {
        val vm = BinaryTestModel()

        val loaded = DefinitionLoader.load(vm, sampleRecords, sampleNatives)

        assertEquals(listOf("Base", "Leaf"), loaded.map { it.name })
        assertEquals(loaded, vm.classes)
        assertSame(loaded[0], loaded[1].parent)
        assertEquals(listOf(2, 1), loaded.map { it.memberSize })
        assertEquals(listOf(1, 3), loaded.map { it.fieldSize })
        assertFalse(vm.isConfirmed)
        assertFailsWith<IllegalStateException> { assertIs<FrameImage>(loaded[0].functions[0]).code }
    }

    @Test
    fun `every number matches the records after confirmation`() {
        val vm = BinaryTestModel()
        val loaded = DefinitionLoader.load(vm, sampleRecords, sampleNatives)

        vm.confirm()

        assertEquals(sampleRecords, DefinitionCapture.capture(vm, loaded))
        val function = assertIs<FrameImage>(loaded[0].functions[0])
        assertSame(loaded[1], function.classPool[0])
        assertSame(loaded[0], function.classPool[1])
    }

    @Test
    fun `a class registered in the VM can be the parent`() {
        val vm = BinaryTestModel()
        val existing = vm.createClass("Existing", memberSize = 1)

        val loaded = DefinitionLoader.load(vm, listOf(ClassRecord("Child", "Existing", 0, 1, emptyList())), NativeBinder.NONE)

        assertSame(existing, loaded.single().parent)
        assertEquals(listOf(existing, loaded.single()), vm.classes)
    }

    @Test
    fun `native functions get the process from the binder`() {
        val vm = BinaryTestModel()
        val loaded = DefinitionLoader.load(vm, sampleRecords, sampleNatives)
        vm.confirm()

        loaded[0]("n()I")

        assertEquals(42, vm.popInt())
        assertEquals(0, vm.stackDepth(StackType.INT))
    }

    @Test
    fun `class initializers are registered as initializers and left uninitialized`() {
        val vm = BinaryTestModel()
        val (base, leaf) = DefinitionLoader.load(vm, sampleRecords, sampleNatives)

        assertEquals(listOf("f(I;^Base)L", "n()I"), base.functions.map { it.signature.text })
        assertIs<FrameImage>(base.initializer)
        assertEquals(emptyList(), leaf.functions)
        val nativeInitializer = assertIs<NativeFunction>(leaf.initializer)
        assertEquals(ClassInitState.NOT_INITIALIZED, base.initState)
        assertEquals(ClassInitState.NOT_INITIALIZED, leaf.initState)

        vm.confirm()
        assertSame(leafInitializer, nativeInitializer.process)
        vm.invoke(nativeInitializer)
        assertEquals(99, leaf.getInt(0))
        assertEquals(ClassInitState.NOT_INITIALIZED, leaf.initState)
    }

    // ---- 事前検査（VM を変更しない） ----

    private fun assertRejectedBeforeRegistration(
        records: List<ClassRecord>,
        natives: NativeBinder,
        error: BinaryFormatError,
        offset: Int,
        vararg detailParts: String,
    ) {
        val vm = BinaryTestModel()
        val existing = vm.createClass("Existing")
        val error0 = assertFailsWith<McvmBinaryFormatException> { DefinitionLoader.load(vm, records, natives) }
        assertEquals(error, error0.error, error0.message)
        assertEquals(offset, error0.offset, error0.message)
        detailParts.forEach { assertTrue(it in error0.detail, error0.detail) }
        assertEquals(listOf(existing), vm.classes)
        assertFalse(vm.isConfirmed)
    }

    @Test
    fun `a name repeated in the records is rejected before registration`() {
        assertRejectedBeforeRegistration(
            listOf(
                ClassRecord("A", null, 0, 0, emptyList(), offset = 6),
                ClassRecord("A", null, 0, 0, emptyList(), offset = 30),
            ),
            NativeBinder.NONE,
            BinaryFormatError.DUPLICATE_CLASS, 30, "A",
        )
    }

    @Test
    fun `a name already registered in the VM is rejected before registration`() {
        assertRejectedBeforeRegistration(
            listOf(
                ClassRecord("A", null, 0, 0, emptyList(), offset = 6),
                ClassRecord("Existing", null, 0, 0, emptyList(), offset = 30),
            ),
            NativeBinder.NONE,
            BinaryFormatError.DUPLICATE_CLASS, 30, "Existing",
        )
    }

    @Test
    fun `an unknown parent is rejected before registration`() {
        assertRejectedBeforeRegistration(
            listOf(ClassRecord("A", "Missing", 0, 0, emptyList(), offset = 6)),
            NativeBinder.NONE,
            BinaryFormatError.UNKNOWN_PARENT, 6, "A", "Missing",
        )
        // 親が後ろに記録されていても、先行する定義ではないので未知の親になる
        assertRejectedBeforeRegistration(
            listOf(
                ClassRecord("Child", "Later", 0, 0, emptyList(), offset = 6),
                ClassRecord("Later", null, 0, 0, emptyList(), offset = 30),
            ),
            NativeBinder.NONE,
            BinaryFormatError.UNKNOWN_PARENT, 6, "Child", "Later",
        )
    }

    @Test
    fun `a native function without a process is rejected before registration`() {
        val records = listOf(
            ClassRecord("A", null, 0, 0, listOf(normal("f()", offset = 11)), offset = 6),
            ClassRecord("B", null, 0, 0, listOf(NativeFunctionRecord("n(I)I", offset = 50)), offset = 40),
        )
        assertRejectedBeforeRegistration(records, NativeBinder.NONE, BinaryFormatError.UNBOUND_NATIVE, 50, "B", "n(I)I")
        // 別のクラス・別のシグネチャの処理しかない対応付け
        val other = NativeBinder.fromMap(mapOf(("A" to "n(I)I") to answer, ("B" to "n()I") to answer))
        assertRejectedBeforeRegistration(records, other, BinaryFormatError.UNBOUND_NATIVE, 50, "B", "n(I)I")
    }

    @Test
    fun `a native class initializer without a process is rejected before registration`() {
        val records = listOf(
            ClassRecord("A", null, 0, 0, emptyList(), offset = 6),
            ClassRecord(
                "B", null, 0, 0, emptyList(),
                initializer = NativeFunctionRecord(NativeBinder.CLASS_INITIALIZER, offset = 50),
                offset = 40,
            ),
        )
        assertRejectedBeforeRegistration(
            records, NativeBinder.NONE,
            BinaryFormatError.UNBOUND_NATIVE, 50, "B", NativeBinder.CLASS_INITIALIZER,
        )
    }

    // ---- 登録の拒否（DEFINITION_REJECTED） ----

    @Test
    fun `an invalid signature is rejected with the definition error as the cause`() {
        val vm = BinaryTestModel()
        val records = listOf(
            ClassRecord("A", null, 0, 0, emptyList(), offset = 6),
            ClassRecord("B", null, 0, 0, listOf(normal("bad(", offset = 50)), offset = 40),
        )

        val e = assertFailsWith<McvmBinaryFormatException> { DefinitionLoader.load(vm, records, NativeBinder.NONE) }

        assertEquals(BinaryFormatError.DEFINITION_REJECTED, e.error)
        assertEquals(50, e.offset)
        assertTrue("B" in e.detail && "bad(" in e.detail, e.detail)
        assertEquals(DefinitionError.INVALID_SIGNATURE, assertIs<McvmDefinitionException>(e.cause).error)
        // それまでに登録したクラスは取り消さず、VM は未確定のまま
        assertEquals(listOf("A", "B"), vm.classes.map { it.name })
        assertFalse(vm.isConfirmed)
    }

    @Test
    fun `a normal class initializer with a negative size is rejected with the definition error as the cause`() {
        val vm = BinaryTestModel()
        val records = listOf(
            ClassRecord(
                "A", null, 0, 0, emptyList(),
                initializer = normal(NativeBinder.CLASS_INITIALIZER, sizes = intArrayOf(0, 0, -1, 0, 0, 0, 0, 0), offset = 20),
                offset = 6,
            ),
        )

        val e = assertFailsWith<McvmBinaryFormatException> { DefinitionLoader.load(vm, records, NativeBinder.NONE) }

        assertEquals(BinaryFormatError.DEFINITION_REJECTED, e.error)
        assertEquals(20, e.offset)
        assertTrue("A" in e.detail && NativeBinder.CLASS_INITIALIZER in e.detail, e.detail)
        assertEquals(DefinitionError.NEGATIVE_SIZE, assertIs<McvmDefinitionException>(e.cause).error)
        assertNull(vm.findClass("A")?.initializer)
        assertFalse(vm.isConfirmed)
    }

    @Test
    fun `a class rejected by the class model is reported at the class section`() {
        val vm = BinaryTestModel()
        val records = listOf(ClassRecord("A", null, -1, 0, emptyList(), offset = 6))

        val e = assertFailsWith<McvmBinaryFormatException> { DefinitionLoader.load(vm, records, NativeBinder.NONE) }

        assertEquals(BinaryFormatError.DEFINITION_REJECTED, e.error)
        assertEquals(6, e.offset)
        assertTrue("A" in e.detail, e.detail)
        assertEquals(DefinitionError.NEGATIVE_SIZE, assertIs<McvmDefinitionException>(e.cause).error)
    }
}
