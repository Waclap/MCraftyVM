// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.McvmPhaseException
import net.waclap.mcvm.model.NativeFunction
import net.waclap.mcvm.model.NativeProcess

/**
 * 読み込みの公開入口 [McvmBinaryReader] のテスト（要件 4.1, 4.5, 4.7, 8.2, 8.3）。
 *
 * 事前検査・登録の詳細は [DefinitionLoaderTest]、復号の詳細は [RecordCodecTest] と [RecordDecoderValidationTest] で確認しているため、
 * ここでは入口としての振る舞いを確認する。
 */
class BinaryReaderTest {
    private val answer = NativeProcess { it.pushInt(42) }
    private val leafInitializer = NativeProcess { }

    private val natives = NativeBinder.fromMap(
        mapOf(("Base" to "n()I") to answer, ("Leaf" to NativeBinder.CLASS_INITIALIZER) to leafInitializer),
    )

    /** Base ← Leaf の 2 クラス（通常関数・ネイティブ関数・ネイティブの初期化子）を確定した VM から書き出したバイト列。 */
    private fun sampleBytes(): ByteArray {
        val vm = BinaryTestModel()
        val base = vm.createClass("Base", memberSize = 1, fieldSize = 1)
        val leaf = vm.createClass("Leaf", base, fieldSize = 2)
        base.createNormalFun("f(I)I", 1, 0, 0, 0, 0, 0, 0, 0).apply {
            append(0x01, 0x02)
            addStringPool("text")
            addClassPool("^Leaf")
        }
        base.createNativeFun("n()I").setProcess(answer)
        leaf.createNormalFun("g()").append(0x00)
        leaf.createNativeClassInitializer().setProcess(leafInitializer)
        vm.confirm()
        return McvmBinaryWriter.write(vm)
    }

    /** ネイティブ関数を持たないクラスだけのバイト列。 */
    private fun plainBytes(): ByteArray {
        val vm = BinaryTestModel()
        vm.createClass("Plain").createNormalFun("p()").append(0x00)
        vm.confirm()
        return McvmBinaryWriter.write(vm)
    }

    /** `close()` の呼び出しを記録する入力元。 */
    private class CloseRecordingInputStream(bytes: ByteArray) : FilterInputStream(ByteArrayInputStream(bytes)) {
        var closed = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }

    /** 確定した [vm] の全クラスを書き出したバイト列（読み込み結果の比較用）。 */
    private fun rewrite(vm: McvmModel): ByteArray = vm.run {
        confirm()
        McvmBinaryWriter.write(this)
    }

    @Test
    fun `bytes written from a confirmed VM are registered into a new VM which stays unconfirmed`() {
        val vm = BinaryTestModel()

        val classes = McvmBinaryReader.read(vm, sampleBytes(), natives)

        assertEquals(listOf("Base", "Leaf"), classes.map { it.name })
        assertEquals(classes, vm.classes)
        val (base, leaf) = classes
        assertSame(base, leaf.parent)
        assertEquals(listOf("f(I)I", "n()I"), base.functions.map { it.signature.text })
        assertEquals(listOf("g()"), leaf.functions.map { it.signature.text })
        assertIs<NativeFunction>(leaf.initializer)

        assertFalse(vm.isConfirmed)
        val normal = assertIs<FrameImage>(base.functions[0])
        assertFailsWith<IllegalStateException> { normal.code }

        vm.confirm()
        assertContentEquals(byteArrayOf(0x01, 0x02), normal.code)
        assertEquals(listOf("text"), normal.stringPool.toList())
        assertSame(leaf, normal.classPool.single())
        assertSame(answer, assertIs<NativeFunction>(base.functions[1]).process)
        assertSame(leafInitializer, assertIs<NativeFunction>(leaf.initializer).process)
    }

    @Test
    fun `the default binder binds no native process`() {
        val plain = BinaryTestModel()
        assertEquals(listOf("Plain"), McvmBinaryReader.read(plain, plainBytes()).map { it.name })

        val vm = BinaryTestModel()
        val error = assertFailsWith<McvmBinaryFormatException> { McvmBinaryReader.read(vm, sampleBytes()) }
        assertEquals(BinaryFormatError.UNBOUND_NATIVE, error.error)
        assertTrue(vm.classes.isEmpty())
    }

    @Test
    fun `reading into a confirmed VM is rejected as a state error and registers nothing`() {
        val vm = BinaryTestModel()
        vm.createClass("Existing")
        vm.confirm()
        val classesBefore = vm.classes.toList()

        assertFailsWith<IllegalStateException> { McvmBinaryReader.read(vm, sampleBytes(), natives) }
        assertFailsWith<IllegalStateException> {
            McvmBinaryReader.read(vm, CloseRecordingInputStream(sampleBytes()), natives)
        }

        assertEquals(classesBefore, vm.classes)
        assertTrue(vm.isConfirmed)
    }

    @Test
    fun `the confirmed state is checked before decoding`() {
        val vm = BinaryTestModel()
        vm.confirm()

        // 形式として誤ったバイト列でも、形式の誤りではなく状態の誤りになる。
        assertFailsWith<IllegalStateException> { McvmBinaryReader.read(vm, byteArrayOf(0x00, 0x01)) }
        assertTrue(vm.classes.isEmpty())
    }

    @Test
    fun `the stream version gives the same result as the byte array version and does not close the stream`() {
        val bytes = sampleBytes()
        val fromBytes = BinaryTestModel()
        val fromStream = BinaryTestModel()
        val input = CloseRecordingInputStream(bytes)

        val bytesResult = McvmBinaryReader.read(fromBytes, bytes, natives)
        val streamResult = McvmBinaryReader.read(fromStream, input, natives)

        assertEquals(bytesResult.map { it.name }, streamResult.map { it.name })
        assertFalse(input.closed)
        assertEquals(-1, input.read())
        val rewritten = rewrite(fromStream)
        assertContentEquals(rewrite(fromBytes), rewritten)
        assertContentEquals(bytes, rewritten)
    }

    @Test
    fun `the stream version reports format errors like the byte array version`() {
        val input = CloseRecordingInputStream(byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x00, 0x01))

        val error = assertFailsWith<McvmBinaryFormatException> { McvmBinaryReader.read(BinaryTestModel(), input) }

        assertEquals(BinaryFormatError.BAD_MAGIC, error.error)
        assertFalse(input.closed)
    }

    @Test
    fun `reading into a confirmed VM is a phase violation with the same message in both versions`() {
        val vm = BinaryTestModel()
        vm.confirm()
        val reads = listOf<() -> Unit>(
            { McvmBinaryReader.read(vm, sampleBytes(), natives) },
            { McvmBinaryReader.read(vm, ByteArrayInputStream(sampleBytes()), natives) },
        )
        for (read in reads) {
            val error = assertFailsWith<IllegalStateException> { read() }
            assertIs<McvmPhaseException>(error)
            assertEquals("VM is already confirmed: read into an unconfirmed VM", error.message)
        }
    }
}
