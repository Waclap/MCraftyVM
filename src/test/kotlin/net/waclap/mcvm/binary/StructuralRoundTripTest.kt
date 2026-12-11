// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.NativeFunction

/**
 * 構造とバイト列の往復のテスト（要件 7.1, 7.2, 7.3, 7.5, 9.9）。
 *
 * vm-interpreter に依存せず、テスト用 VM [BinaryTestModel] と共通ヘルパー [BinaryFixtures] だけで確認する。
 */
class StructuralRoundTripTest {
    /** 書き出し元と読み込み先の、どちらも確定済みの VM の組。 */
    private class RoundTrip {
        val source = BinaryTestModel()
        val sourceClasses: List<McvmClass> = BinaryFixtures.build(source)
        val bytes: ByteArray
        val loaded = BinaryTestModel()
        val loadedClasses: List<McvmClass>

        init {
            source.confirm()
            bytes = McvmBinaryWriter.write(source)
            loadedClasses = McvmBinaryReader.read(loaded, bytes, BinaryFixtures.binder)
            loaded.confirm()
        }
    }

    private fun McvmModel.records(): List<ClassRecord> = DefinitionCapture.capture(this, classes)

    private fun McvmModel.clazz(name: String): McvmClass = checkNotNull(findClass(name)) { "class $name is not registered" }

    /** 全種類の型別スタックの深さ。 */
    private fun McvmModel.depths(): List<Int> = StackType.entries.map { stackDepth(it) }

    @Test
    fun `the fixture covers every kind of definition`() {
        val trip = RoundTrip()
        val records = trip.source.records()

        assertEquals(listOf(BinaryFixtures.BASE, BinaryFixtures.MIDDLE, BinaryFixtures.LEAF), records.map { it.name })
        val (base, middle, leaf) = records
        assertEquals(null, base.initializer)
        assertIs<NormalFunctionRecord>(middle.initializer)
        assertEquals(NativeFunctionRecord(NativeBinder.CLASS_INITIALIZER), leaf.initializer)

        val run = assertIs<NormalFunctionRecord>(base.functions.first())
        assertTrue(run.signaturePool.isNotEmpty() && run.classPool.isNotEmpty())
        assertTrue(run.stringPool.isNotEmpty() && run.longPool.isNotEmpty() && run.commandArrays.isNotEmpty())
        assertTrue(run.exceptionTable.isNotEmpty())
        assertContentEquals(intArrayOf(2, 6, 8, 9), run.anchors)
        assertTrue(run.stringPool.any { text -> text.any { it.code > 0x7F } })
        assertTrue(records.flatMap { it.functions }.any { it is NativeFunctionRecord })
    }

    @Test
    fun `records captured from both VMs are equal including initializers`() {
        val trip = RoundTrip()

        assertEquals(trip.source.records(), trip.loaded.records())
        assertEquals(trip.sourceClasses.map { it.name }, trip.loadedClasses.map { it.name })
        assertEquals(trip.sourceClasses.map { it.parent?.name }, trip.loadedClasses.map { it.parent?.name })
    }

    @Test
    fun `rewriting the loaded VM yields identical bytes`() {
        val trip = RoundTrip()

        val rewritten = McvmBinaryWriter.write(trip.loaded)

        assertContentEquals(trip.bytes, rewritten)
    }

    @Test
    fun `native functions bound to the same processes leave the same values on the stack`() {
        val trip = RoundTrip()

        listOf(trip.source, trip.loaded).forEach { vm ->
            vm.pushInt(20)
            vm.clazz(BinaryFixtures.BASE)(BinaryFixtures.TWICE)
            vm.pushLong(Long.MAX_VALUE)
            // Leaf から親 Middle のネイティブ関数を解決する。
            vm.clazz(BinaryFixtures.LEAF)(BinaryFixtures.NEGATE)
            vm.clazz(BinaryFixtures.LEAF)(BinaryFixtures.GREET)
        }

        assertEquals(trip.source.depths(), trip.loaded.depths())
        assertEquals(listOf(1, 1, 1, 0, 0, 0, 0, 0), trip.loaded.depths())
        assertEquals(trip.source.popString(), trip.loaded.popString())
        assertEquals(trip.source.popLong(), trip.loaded.popLong())
        assertEquals(trip.source.popInt(), trip.loaded.popInt())
        assertEquals(trip.source.depths(), trip.loaded.depths())
    }

    @Test
    fun `native functions of the loaded VM produce the values of the source VM`() {
        val trip = RoundTrip()

        trip.loaded.pushInt(20)
        trip.loaded.clazz(BinaryFixtures.BASE)(BinaryFixtures.TWICE)
        trip.loaded.clazz(BinaryFixtures.LEAF)(BinaryFixtures.GREET)

        assertEquals(BinaryFixtures.GREETING, trip.loaded.popString())
        assertEquals(41, trip.loaded.popInt())
        // 読み込み先でも実行の依頼は VM に届き、元と同じ処理が結び付いている。
        val twice = assertIs<NativeFunction>(trip.loaded.calls.first())
        val sourceTwice = trip.source.clazz(BinaryFixtures.BASE).findDeclared(trip.source.signature(BinaryFixtures.TWICE))
        assertNotSame(sourceTwice, twice)
        assertSame(assertIs<NativeFunction>(sourceTwice).process, twice.process)
    }

    @Test
    fun `a native class initializer passed to the execution sets the same member values`() {
        val trip = RoundTrip()

        val members = listOf(trip.source, trip.loaded).map { vm ->
            val leaf = vm.clazz(BinaryFixtures.LEAF)
            val initializer = assertIs<NativeFunction>(leaf.initializer)
            vm.invoke(initializer)
            assertSame(initializer, vm.calls.last())
            Triple(leaf.getInt(0), leaf.getLong(1), leaf.getString(2))
        }

        assertEquals(members[0], members[1])
        assertEquals(Triple(BinaryFixtures.LEAF_INT, BinaryFixtures.LEAF_LONG, BinaryFixtures.LEAF_STRING), members[1])
    }
}
