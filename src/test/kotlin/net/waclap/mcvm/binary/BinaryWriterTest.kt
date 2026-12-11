// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import java.io.ByteArrayOutputStream
import java.io.FilterOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.waclap.mcvm.model.McvmClass

/**
 * 書き出しの公開入口 [McvmBinaryWriter] のテスト（要件 1.1, 1.2, 2.3, 8.2, 8.3）。
 *
 * 収集・符号化の詳細は [DefinitionCaptureTest] と [RecordCodecTest] で確認しているため、ここでは入口としての振る舞いを確認する。
 */
class BinaryWriterTest {
    /** Base ← Leaf の 2 クラスを持つ VM。確定は各テストで行う。 */
    private class Fixture {
        val vm = BinaryTestModel()
        val base: McvmClass = vm.createClass("Base", memberSize = 1, fieldSize = 1)
        val leaf: McvmClass = vm.createClass("Leaf", base, fieldSize = 2)

        init {
            base.createNormalFun("f(I)I", 1, 0, 0, 0, 0, 0, 0, 0).apply {
                append(0x01, 0x02)
                addStringPool("text")
            }
            base.createNativeFun("n()I").setProcess { it.pushInt(1) }
            leaf.createNativeClassInitializer().setProcess { }
        }

        fun confirmed(): Fixture = apply { vm.confirm() }
    }

    /** `close()` の呼び出しを記録する出力先。 */
    private class CloseRecordingOutputStream : FilterOutputStream(ByteArrayOutputStream()) {
        var closed = false
            private set

        val bytes: ByteArray get() = (out as ByteArrayOutputStream).toByteArray()

        override fun close() {
            closed = true
            super.close()
        }
    }

    @Test
    fun `all classes of the VM are written by default`() {
        val fixture = Fixture().confirmed()

        val bytes = McvmBinaryWriter.write(fixture.vm)

        assertContentEquals(RecordEncoder.encode(DefinitionCapture.capture(fixture.vm, fixture.vm.classes)), bytes)
        assertEquals(listOf("Base", "Leaf"), RecordDecoder.decode(bytes).map { it.name })
    }

    @Test
    fun `only the specified classes are written`() {
        val fixture = Fixture().confirmed()

        val bytes = McvmBinaryWriter.write(fixture.vm, listOf(fixture.leaf))

        val records = RecordDecoder.decode(bytes)
        assertEquals(listOf("Leaf"), records.map { it.name })
        assertEquals("Base", records.single().parentName)
    }

    @Test
    fun `writing does not change the VM`() {
        val fixture = Fixture().confirmed()
        val classesBefore = fixture.vm.classes.toList()

        McvmBinaryWriter.write(fixture.vm)

        assertTrue(fixture.vm.isConfirmed)
        assertEquals(classesBefore, fixture.vm.classes)
        assertEquals(listOf("f(I)I", "n()I"), fixture.base.functions.map { it.signature.text })
    }

    @Test
    fun `writing an unconfirmed VM is rejected as a state error and writes nothing`() {
        val fixture = Fixture()
        val out = CloseRecordingOutputStream()

        assertFailsWith<IllegalStateException> { McvmBinaryWriter.write(fixture.vm) }
        assertFailsWith<IllegalStateException> { McvmBinaryWriter.write(fixture.vm, out) }

        assertEquals(0, out.bytes.size)
        assertFalse(out.closed)
        assertFalse(fixture.vm.isConfirmed)
    }

    @Test
    fun `the stream version writes the same bytes and does not close the stream`() {
        val fixture = Fixture().confirmed()
        val out = CloseRecordingOutputStream()

        McvmBinaryWriter.write(fixture.vm, out)

        assertContentEquals(McvmBinaryWriter.write(fixture.vm), out.bytes)
        assertFalse(out.closed)
    }

    @Test
    fun `the stream version also honors the specified classes`() {
        val fixture = Fixture().confirmed()
        val out = CloseRecordingOutputStream()

        McvmBinaryWriter.write(fixture.vm, out, listOf(fixture.base))

        assertContentEquals(McvmBinaryWriter.write(fixture.vm, listOf(fixture.base)), out.bytes)
    }
}
