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
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * クラスメンバーの初期値・8 型の読み書き・親子での独立・範囲外と型不一致の異常を確かめる（要件 4.8, 5.1–5.5, 13.4）。
 */
class ClassMemberTest {
    private class Probe : McvmObject()

    private val vm = TestModel()
    private val parent = vm.createClass("Parent", memberSize = 3)
    private val child = vm.createClass("Child", parent, memberSize = 3)

    private val obj = Probe()
    private val ints = intArrayOf(1, 2)
    private val longs = longArrayOf(3L, 4L)
    private val strings: StringArray = arrayOf("a", null)
    private val objects: McvmObjectArray = arrayOf(obj, null)

    @Test
    fun `primitive members start at zero`() {
        for (i in 0 until 3) {
            assertEquals(0, parent.getInt(i))
            assertEquals(0L, parent.getLong(i))
        }
    }

    @Test
    fun `reference members start as null for every reference type`() {
        for (i in 0 until 3) {
            assertNull(parent.getString(i))
            assertNull(parent.getObject(i))
            assertNull(parent.getIntArray(i))
            assertNull(parent.getLongArray(i))
            assertNull(parent.getStringArray(i))
            assertNull(parent.getObjectArray(i))
        }
    }

    @Test
    fun `int and long round trip`() {
        parent[0] = 42
        assertEquals(42, parent.getInt(0))
        parent[0] = -1
        assertEquals(-1, parent.getInt(0))
        parent[1] = Long.MIN_VALUE
        assertEquals(Long.MIN_VALUE, parent.getLong(1))
    }

    @Test
    fun `reference types round trip`() {
        parent[0] = "text"
        assertEquals("text", parent.getString(0))
        parent[0] = obj
        assertSame(obj, parent.getObject(0))
        parent[0] = ints
        assertSame(ints, parent.getIntArray(0))
        parent[0] = longs
        assertSame(longs, parent.getLongArray(0))
        parent[0] = strings
        assertSame(strings, parent.getStringArray(0))
        parent[0] = objects
        assertSame(objects, parent.getObjectArray(0))
    }

    @Test
    fun `primitive and reference cells of the same index are independent`() {
        parent[2] = 7
        parent[2] = "s"
        assertEquals(7, parent.getInt(2))
        assertEquals("s", parent.getString(2))
    }

    @Test
    fun `writing null clears a reference member`() {
        parent[1] = "s"
        parent[1] = null as String?
        assertNull(parent.getString(1))
        assertNull(parent.getObjectArray(1))
    }

    @Test
    fun `parent and child members are independent`() {
        parent[0] = 10
        child[0] = 20
        parent[1] = "p"
        child[1] = "c"
        assertEquals(10, parent.getInt(0))
        assertEquals(20, child.getInt(0))
        assertEquals("p", parent.getString(1))
        assertEquals("c", child.getString(1))
    }

    @Test
    fun `a class without members rejects every index`() {
        val empty = vm.createClass("Empty")
        val e = assertFailsWith<McvmModelException> { empty.getInt(0) }
        assertEquals(ModelFault.MEMBER_INDEX_OUT_OF_RANGE, e.fault)
        assertSame(empty, e.mcvmClass)
        assertEquals(0, e.index)
    }

    @Test
    fun `out of range reads report the member index fault`() {
        val reads = listOf<(Int) -> Any?>(
            parent::getInt, parent::getLong, parent::getString, parent::getObject,
            parent::getIntArray, parent::getLongArray, parent::getStringArray, parent::getObjectArray,
        )
        for (read in reads) {
            for (index in intArrayOf(-1, 3, Int.MAX_VALUE, Int.MIN_VALUE)) {
                val e = assertFailsWith<McvmModelException> { read(index) }
                assertEquals(ModelFault.MEMBER_INDEX_OUT_OF_RANGE, e.fault)
                assertSame(parent, e.mcvmClass)
                assertNull(e.signature)
                assertEquals(index, e.index)
                assertNull(e.target)
            }
        }
    }

    @Test
    fun `out of range writes report the member index fault and change nothing`() {
        parent[2] = 5
        parent[2] = "keep"
        val writes = listOf<(Int) -> Unit>(
            { parent[it] = 1 },
            { parent[it] = 1L },
            { parent[it] = "x" },
            { parent[it] = obj },
            { parent[it] = ints },
            { parent[it] = longs },
            { parent[it] = strings },
            { parent[it] = objects },
        )
        for (write in writes) {
            for (index in intArrayOf(-1, 3)) {
                val e = assertFailsWith<McvmModelException> { write(index) }
                assertEquals(ModelFault.MEMBER_INDEX_OUT_OF_RANGE, e.fault)
                assertSame(parent, e.mcvmClass)
                assertEquals(index, e.index)
            }
        }
        assertEquals(0, parent.getInt(0))
        assertEquals(0, parent.getInt(1))
        assertEquals(5, parent.getInt(2))
        assertNull(parent.getString(0))
        assertNull(parent.getString(1))
        assertEquals("keep", parent.getString(2))
    }

    @Test
    fun `reading a different reference type reports a mismatch and keeps the value`() {
        child[1] = "text"
        val mismatched = listOf<(Int) -> Any?>(
            child::getObject, child::getIntArray, child::getLongArray, child::getStringArray, child::getObjectArray,
        )
        for (read in mismatched) {
            val e = assertFailsWith<McvmModelException> { read(1) }
            assertEquals(ModelFault.MEMBER_TYPE_MISMATCH, e.fault)
            assertSame(child, e.mcvmClass)
            assertNull(e.signature)
            assertEquals(1, e.index)
        }
        assertEquals("text", child.getString(1))
    }

    @Test
    fun `each reference type is checked against the others`() {
        val values = listOf<(Int) -> Unit>(
            { parent[it] = "s" },
            { parent[it] = obj },
            { parent[it] = ints },
            { parent[it] = longs },
            { parent[it] = strings },
            { parent[it] = objects },
        )
        val reads = listOf<(Int) -> Any?>(
            parent::getString, parent::getObject, parent::getIntArray,
            parent::getLongArray, parent::getStringArray, parent::getObjectArray,
        )
        for ((written, write) in values.withIndex()) {
            write(0)
            for ((readIndex, read) in reads.withIndex()) {
                if (readIndex == written) {
                    read(0)
                } else {
                    val e = assertFailsWith<McvmModelException> { read(0) }
                    assertEquals(ModelFault.MEMBER_TYPE_MISMATCH, e.fault)
                }
            }
        }
    }

    @Test
    fun `string array and object array are distinguished`() {
        parent[0] = strings
        assertEquals(ModelFault.MEMBER_TYPE_MISMATCH, assertFailsWith<McvmModelException> { parent.getObjectArray(0) }.fault)
        assertSame(strings, parent.getStringArray(0))

        parent[1] = objects
        assertEquals(ModelFault.MEMBER_TYPE_MISMATCH, assertFailsWith<McvmModelException> { parent.getStringArray(1) }.fault)
        assertSame(objects, parent.getObjectArray(1))
    }

    @Test
    fun `an empty string array is still a string array`() {
        val empty: StringArray = arrayOfNulls(0)
        parent[0] = empty
        assertSame(empty, parent.getStringArray(0))
        assertEquals(ModelFault.MEMBER_TYPE_MISMATCH, assertFailsWith<McvmModelException> { parent.getObjectArray(0) }.fault)
    }

    @Test
    fun `members survive a memory reset`() {
        parent[0] = 9
        parent[0] = "s"
        vm.reset()
        assertEquals(9, parent.getInt(0))
        assertEquals("s", parent.getString(0))
    }

    @Test
    fun `member reads and writes do not touch the typed stacks`() {
        vm.pushInt(1)
        vm.pushObject(obj)
        val before = StackType.entries.map { vm.stackDepth(it) }
        parent[0] = 5
        parent[1] = 6L
        parent[2] = "s"
        parent.getInt(0)
        parent.getLong(1)
        parent.getString(2)
        parent[0] = obj
        parent.getObject(0)
        parent[0] = ints
        parent.getIntArray(0)
        parent[0] = longs
        parent.getLongArray(0)
        parent[0] = strings
        parent.getStringArray(0)
        parent[0] = objects
        parent.getObjectArray(0)
        assertEquals(before, StackType.entries.map { vm.stackDepth(it) })
        assertEquals(1, vm.popInt())
        assertSame(obj, vm.popObject())
    }
}
