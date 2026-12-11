// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * クラスの作成・登録・検索・列挙と初期化状態を確かめる（要件 2.1–2.9, 15.9, 15.10, 15.11）。
 */
class ClassRegistrationTest {
    @Test
    fun `root class is created, registered and returned with its attributes`() {
        val vm = TestModel()
        val entity = vm.createClass("langmc.basic.Entity", memberSize = 2, fieldSize = 3)
        assertSame(vm, entity.vm)
        assertEquals("langmc.basic.Entity", entity.name)
        assertNull(entity.parent)
        assertEquals(2, entity.memberSize)
        assertEquals(3, entity.fieldSize)
        assertEquals(3, entity.instanceFieldSize)
        assertEquals(0, entity.depth)
        assertSame(entity, vm.findClass("langmc.basic.Entity"))
        assertEquals(listOf(entity), vm.classes)
    }

    @Test
    fun `member and field sizes default to zero`() {
        val vm = TestModel()
        val empty = vm.createClass("Empty")
        assertEquals(0, empty.memberSize)
        assertEquals(0, empty.fieldSize)
        assertEquals(0, empty.instanceFieldSize)
    }

    @Test
    fun `parent given as a class object becomes the parent and fields accumulate`() {
        val vm = TestModel()
        val base = vm.createClass("Base", fieldSize = 2)
        val middle = vm.createClass("Middle", base, fieldSize = 3)
        val leaf = vm.createClass("Leaf", middle, memberSize = 1, fieldSize = 4)
        assertSame(base, middle.parent)
        assertSame(middle, leaf.parent)
        assertEquals(5, middle.instanceFieldSize)
        assertEquals(9, leaf.instanceFieldSize)
        assertEquals(4, leaf.fieldSize)
        assertEquals(1, middle.depth)
        assertEquals(2, leaf.depth)
    }

    @Test
    fun `parent given as a class name resolves to the registered class`() {
        val vm = TestModel()
        val base = vm.createClass("Base", fieldSize = 2)
        val child = vm.createClass("Child", "Base", memberSize = 1, fieldSize = 1)
        assertSame(base, child.parent)
        assertEquals(3, child.instanceFieldSize)
        assertEquals(1, child.memberSize)
        assertEquals(1, child.depth)
    }

    @Test
    fun `unregistered parent name is rejected with the name and leaves the registry unchanged`() {
        val vm = TestModel()
        val base = vm.createClass("Base")
        val error = assertFailsWith<McvmDefinitionException> { vm.createClass("Child", "Missing") }
        assertEquals(DefinitionError.UNKNOWN_PARENT, error.error)
        assertTrue("Missing" in error.detail)
        assertEquals(listOf(base), vm.classes)
        assertNull(vm.findClass("Child"))
    }

    @Test
    fun `parent class from another vm is rejected as unknown parent`() {
        val other = TestModel()
        val foreign = other.createClass("Base")
        val vm = TestModel()
        val error = assertFailsWith<McvmDefinitionException> { vm.createClass("Child", foreign) }
        assertEquals(DefinitionError.UNKNOWN_PARENT, error.error)
        assertTrue("Base" in error.detail)
        assertTrue(vm.classes.isEmpty())
        assertNull(vm.findClass("Child"))
    }

    @Test
    fun `duplicate class name is rejected with the name and the original stays registered`() {
        val vm = TestModel()
        val original = vm.createClass("Dup", fieldSize = 1)
        val error = assertFailsWith<McvmDefinitionException> { vm.createClass("Dup", fieldSize = 5) }
        assertEquals(DefinitionError.DUPLICATE_CLASS, error.error)
        assertTrue("Dup" in error.detail)
        assertSame(original, vm.findClass("Dup"))
        assertEquals(listOf(original), vm.classes)
        assertEquals(1, original.fieldSize)
    }

    @Test
    fun `invalid class names are rejected and nothing is registered`() {
        val vm = TestModel()
        for (name in listOf("", "a;b", "a(b", "a)b", "a[b", "^a", "a b", "a\tb")) {
            val error = assertFailsWith<McvmDefinitionException>(name) { vm.createClass(name) }
            assertEquals(DefinitionError.INVALID_CLASS_NAME, error.error, name)
        }
        assertTrue(vm.classes.isEmpty())
    }

    @Test
    fun `negative member or field size is rejected and nothing is registered`() {
        val vm = TestModel()
        val byMember = assertFailsWith<McvmDefinitionException> { vm.createClass("A", memberSize = -1) }
        assertEquals(DefinitionError.NEGATIVE_SIZE, byMember.error)
        val byField = assertFailsWith<McvmDefinitionException> { vm.createClass("A", fieldSize = -1) }
        assertEquals(DefinitionError.NEGATIVE_SIZE, byField.error)
        assertTrue(vm.classes.isEmpty())
        assertNull(vm.findClass("A"))
    }

    @Test
    fun `checks run in the order name, size, duplicate, parent`() {
        val vm = TestModel()
        vm.createClass("Dup")
        assertEquals(
            DefinitionError.INVALID_CLASS_NAME,
            assertFailsWith<McvmDefinitionException> { vm.createClass("", "Missing", fieldSize = -1) }.error,
        )
        assertEquals(
            DefinitionError.NEGATIVE_SIZE,
            assertFailsWith<McvmDefinitionException> { vm.createClass("Dup", "Missing", memberSize = -1) }.error,
        )
        assertEquals(
            DefinitionError.DUPLICATE_CLASS,
            assertFailsWith<McvmDefinitionException> { vm.createClass("Dup", "Missing") }.error,
        )
        assertEquals(1, vm.classes.size)
    }

    @Test
    fun `findClass returns null for an unregistered name`() {
        val vm = TestModel()
        vm.createClass("A")
        assertNull(vm.findClass("B"))
        assertNull(vm.findClass(""))
    }

    @Test
    fun `classes lists registered classes in registration order and is read only`() {
        val vm = TestModel()
        val c = vm.createClass("C")
        val a = vm.createClass("A", c)
        val b = vm.createClass("B", "C")
        assertEquals(listOf(c, a, b), vm.classes)
        val view = vm.classes
        assertFailsWith<UnsupportedOperationException> { (view as MutableList<McvmClass>).clear() }
        assertEquals(listOf(c, a, b), vm.classes)
    }

    @Test
    fun `signature interns through the vm table`() {
        val vm = TestModel()
        val first = vm.signature("max(I;I)I")
        assertSame(first, vm.signature("max(I;I)I"))
        val error = assertFailsWith<McvmDefinitionException> { vm.signature("max(I;I") }
        assertEquals(DefinitionError.INVALID_SIGNATURE, error.error)
    }

    @Test
    fun `new class starts not initialized`() {
        val vm = TestModel()
        val base = vm.createClass("Base")
        val child = vm.createClass("Child", base)
        assertEquals(ClassInitState.NOT_INITIALIZED, base.initState)
        assertEquals(ClassInitState.NOT_INITIALIZED, child.initState)
    }

    @Test
    fun `all four init states can be written and read back`() {
        val vm = TestModel()
        val clazz = vm.createClass("A")
        val other = vm.createClass("B")
        for (state in ClassInitState.entries) {
            clazz.initState = state
            assertEquals(state, clazz.initState)
        }
        assertEquals(ClassInitState.NOT_INITIALIZED, other.initState)
    }

    @Test
    fun `init state is a plain public field`() {
        val field = McvmClass::class.java.getField("initState")
        assertEquals(ClassInitState::class.java, field.type)
    }

    @Test
    fun `test model starts with no recorded calls`() {
        assertTrue(TestModel().calls.isEmpty())
    }
}
