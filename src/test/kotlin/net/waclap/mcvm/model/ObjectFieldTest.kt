// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.McvmObjectArray
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.memory.StringArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * オブジェクトの生成・フィールド番号・8 型の読み書き・異常・実行時クラス・McvmInstance 以外の拒否・
 * 型別スタックを変えないことを確かめる（要件 4.1–4.8, 13.4）。
 */
class ObjectFieldTest {
    /** McvmInstance 以外の McvmObject。 */
    private class Foreign : McvmObject()

    private val vm = TestModel()
    private val grand = vm.createClass("Grand", fieldSize = 2)
    private val parent = vm.createClass("Parent", grand, fieldSize = 1)
    private val child = vm.createClass("Child", parent, fieldSize = 3)

    private val obj = child.newInstance()
    private val other = parent.newInstance()
    private val ints = intArrayOf(1, 2)
    private val longs = longArrayOf(3L, 4L)
    private val strings: StringArray = arrayOf("a", null)
    private val objects: McvmObjectArray = arrayOf(other, null)

    @Test
    fun `a new instance has its class as the runtime class and is a McvmInstance`() {
        assertTrue(obj is McvmInstance)
        assertSame(child, obj.mcvmClass)
        assertSame(parent, other.mcvmClass)
        assertNotSame(obj, child.newInstance())
    }

    @Test
    fun `three level inheritance numbers fields contiguously from parent to child`() {
        assertEquals(2, grand.instanceFieldSize)
        assertEquals(3, parent.instanceFieldSize)
        assertEquals(6, child.instanceFieldSize)
        // 親の番号 0..1、中間の番号 2、子の番号 3..5 がすべて使え、6 は範囲外
        for (i in 0 until 6) {
            obj[i] = i * 10
            obj[i] = "f$i"
        }
        for (i in 0 until 6) {
            assertEquals(i * 10, obj.getInt(i))
            assertEquals("f$i", obj.getString(i))
        }
        assertEquals(ModelFault.FIELD_INDEX_OUT_OF_RANGE, assertFailsWith<McvmModelException> { obj.getInt(6) }.fault)
        // 中間クラスのインスタンスは 0..2 だけを持つ
        other[2] = 7
        assertEquals(7, other.getInt(2))
        assertEquals(ModelFault.FIELD_INDEX_OUT_OF_RANGE, assertFailsWith<McvmModelException> { other.getInt(3) }.fault)
    }

    @Test
    fun `a class without fields creates an instance that rejects every index`() {
        val empty = vm.createClass("Empty").newInstance()
        val e = assertFailsWith<McvmModelException> { empty.getInt(0) }
        assertEquals(ModelFault.FIELD_INDEX_OUT_OF_RANGE, e.fault)
        assertEquals(0, e.index)
    }

    @Test
    fun `fields start at zero and null`() {
        for (i in 0 until 6) {
            assertEquals(0, obj.getInt(i))
            assertEquals(0L, obj.getLong(i))
            assertNull(obj.getString(i))
            assertNull(obj.getObject(i))
            assertNull(obj.getIntArray(i))
            assertNull(obj.getLongArray(i))
            assertNull(obj.getStringArray(i))
            assertNull(obj.getObjectArray(i))
        }
    }

    @Test
    fun `eight types round trip`() {
        obj[0] = -5
        assertEquals(-5, obj.getInt(0))
        obj[1] = Long.MAX_VALUE
        assertEquals(Long.MAX_VALUE, obj.getLong(1))
        obj[2] = "text"
        assertEquals("text", obj.getString(2))
        obj[3] = other
        assertSame(other, obj.getObject(3))
        obj[4] = ints
        assertSame(ints, obj.getIntArray(4))
        obj[5] = longs
        assertSame(longs, obj.getLongArray(5))
        obj[0] = strings
        assertSame(strings, obj.getStringArray(0))
        obj[1] = objects
        assertSame(objects, obj.getObjectArray(1))
        obj[2] = null as String?
        assertNull(obj.getString(2))
    }

    @Test
    fun `instances do not share fields`() {
        val second = child.newInstance()
        obj[0] = 1
        obj[0] = "a"
        assertEquals(0, second.getInt(0))
        assertNull(second.getString(0))
    }

    @Test
    fun `out of range reads report the field index fault`() {
        val reads = listOf<(Int) -> Any?>(
            obj::getInt, obj::getLong, obj::getString, obj::getObject,
            obj::getIntArray, obj::getLongArray, obj::getStringArray, obj::getObjectArray,
        )
        for (read in reads) {
            for (index in intArrayOf(-1, 6, Int.MAX_VALUE, Int.MIN_VALUE)) {
                val e = assertFailsWith<McvmModelException> { read(index) }
                assertEquals(ModelFault.FIELD_INDEX_OUT_OF_RANGE, e.fault)
                assertSame(child, e.mcvmClass)
                assertNull(e.signature)
                assertEquals(index, e.index)
                assertNull(e.target)
            }
        }
    }

    @Test
    fun `out of range writes report the field index fault and change nothing`() {
        obj[5] = 5
        obj[5] = "keep"
        val writes = listOf<(Int) -> Unit>(
            { obj[it] = 1 },
            { obj[it] = 1L },
            { obj[it] = "x" },
            { obj[it] = other },
            { obj[it] = ints },
            { obj[it] = longs },
            { obj[it] = strings },
            { obj[it] = objects },
        )
        for (write in writes) {
            for (index in intArrayOf(-1, 6)) {
                val e = assertFailsWith<McvmModelException> { write(index) }
                assertEquals(ModelFault.FIELD_INDEX_OUT_OF_RANGE, e.fault)
                assertSame(child, e.mcvmClass)
                assertEquals(index, e.index)
            }
        }
        for (i in 0 until 5) {
            assertEquals(0L, obj.getLong(i))
            assertNull(obj.getString(i))
        }
        assertEquals(5, obj.getInt(5))
        assertEquals("keep", obj.getString(5))
    }

    @Test
    fun `reading a different reference type reports a mismatch and keeps the value`() {
        obj[4] = "text"
        val mismatched = listOf<(Int) -> Any?>(
            obj::getObject, obj::getIntArray, obj::getLongArray, obj::getStringArray, obj::getObjectArray,
        )
        for (read in mismatched) {
            val e = assertFailsWith<McvmModelException> { read(4) }
            assertEquals(ModelFault.FIELD_TYPE_MISMATCH, e.fault)
            assertSame(child, e.mcvmClass)
            assertNull(e.signature)
            assertEquals(4, e.index)
        }
        assertEquals("text", obj.getString(4))
    }

    @Test
    fun `string array and object array fields are distinguished`() {
        obj[0] = strings
        assertEquals(ModelFault.FIELD_TYPE_MISMATCH, assertFailsWith<McvmModelException> { obj.getObjectArray(0) }.fault)
        assertSame(strings, obj.getStringArray(0))
        obj[1] = objects
        assertEquals(ModelFault.FIELD_TYPE_MISMATCH, assertFailsWith<McvmModelException> { obj.getStringArray(1) }.fault)
        assertSame(objects, obj.getObjectArray(1))
    }

    @Test
    fun `foreign objects are rejected by every model operation`() {
        val foreign: McvmObject = Foreign()
        val operations = listOf<() -> Any?>(
            { foreign.mcvmClass },
            { foreign isinst child },
            { foreign.checkCast(child) },
            { foreign[0] = 1 }, { foreign[0] = 1L }, { foreign[0] = "s" }, { foreign[0] = other },
            { foreign[0] = ints }, { foreign[0] = longs }, { foreign[0] = strings }, { foreign[0] = objects },
            { foreign.getInt(0) }, { foreign.getLong(0) }, { foreign.getString(0) }, { foreign.getObject(0) },
            { foreign.getIntArray(0) }, { foreign.getLongArray(0) }, { foreign.getStringArray(0) },
            { foreign.getObjectArray(0) },
        )
        for (operation in operations) {
            val e = assertFailsWith<McvmModelException> { operation() }
            assertEquals(ModelFault.FOREIGN_OBJECT, e.fault)
            assertNull(e.mcvmClass)
            assertEquals(-1, e.index)
        }
    }

    @Test
    fun `field access, isinst and checkCast do not change the typed stacks`() {
        vm.pushInt(1)
        vm.pushLong(2L)
        vm.pushString("s")
        vm.pushObject(other)
        vm.pushIntArray(ints)
        vm.pushLongArray(longs)
        vm.pushStringArray(strings)
        vm.pushObjectArray(objects)
        val before = StackType.entries.map { vm.stackDepth(it) }

        obj[0] = 1; obj.getInt(0)
        obj[1] = 2L; obj.getLong(1)
        obj[2] = "s"; obj.getString(2)
        obj[3] = other; obj.getObject(3)
        obj[4] = ints; obj.getIntArray(4)
        obj[5] = longs; obj.getLongArray(5)
        obj[0] = strings; obj.getStringArray(0)
        obj[1] = objects; obj.getObjectArray(1)
        obj isinst parent
        obj isinst vm.createClass("Unrelated")
        obj.checkCast(grand)
        assertFailsWith<McvmModelException> { other.checkCast(child) }
        assertFailsWith<McvmModelException> { obj.getInt(6) }
        assertFailsWith<McvmModelException> { obj.getObjectArray(0) }
        obj.mcvmClass

        assertEquals(before, StackType.entries.map { vm.stackDepth(it) })
        assertFalse(before.any { it != 1 })
    }
}
