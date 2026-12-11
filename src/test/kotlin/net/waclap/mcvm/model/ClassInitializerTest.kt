// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.StackType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * クラス初期化子の作成・拒否・読み取り・関数一覧からの除外と、初期化状態が操作で変わらないことを確かめる
 * （要件 15.1, 15.2, 15.3, 15.4, 15.6, 15.7, 15.12）。
 */
class ClassInitializerTest {
    private val vm = TestModel()
    private val clazz = vm.createClass("Init", memberSize = 2, fieldSize = 2)

    @Test
    fun `initializer is null when none is created`() {
        assertNull(clazz.initializer)
    }

    @Test
    fun `normal initializer is created with sizes and readable`() {
        val init = clazz.createClassInitializer(
            varSize = 1, longHolderSize = 2, stringHolderSize = 3, objectHolderSize = 4,
            intArrayHolderSize = 5, longArrayHolderSize = 6, stringArrayHolderSize = 7, objectArrayHolderSize = 8,
        )
        assertSame(init, clazz.initializer)
        assertSame(clazz, init.owner)
        assertEquals(1, init.varListSize)
        assertEquals(2, init.longHolderSize)
        assertEquals(3, init.stringHolderSize)
        assertEquals(4, init.objectHolderSize)
        assertEquals(5, init.intArrayHolderSize)
        assertEquals(6, init.longArrayHolderSize)
        assertEquals(7, init.stringArrayHolderSize)
        assertEquals(8, init.objectArrayHolderSize)
    }

    @Test
    fun `normal initializer sizes default to zero`() {
        val init = clazz.createClassInitializer()
        assertEquals(0, init.varListSize)
        assertEquals(0, init.longHolderSize)
        assertEquals(0, init.objectArrayHolderSize)
    }

    @Test
    fun `native initializer is created and readable`() {
        val init = clazz.createNativeClassInitializer()
        assertSame(init, clazz.initializer)
        assertSame(clazz, init.owner)
        assertIs<NativeFunction>(clazz.initializer)
    }

    @Test
    fun `initializer uses reserved signature without args or returns`() {
        val normal = clazz.createClassInitializer()
        val native = vm.createClass("Other").createNativeClassInitializer()
        for (init in listOf<McvmFunction>(normal, native)) {
            assertTrue(init.signature.isClassInitializer)
            assertSame(vm.signatureTable.classInitializer, init.signature)
            assertTrue(init.signature.params.isEmpty())
            assertTrue(init.signature.returns.isEmpty())
            for (type in StackType.entries) {
                assertEquals(0, init.signature.argCount(type))
                assertEquals(0, init.signature.returnCount(type))
            }
        }
    }

    @Test
    fun `initializer is registered in all functions but not in functions`() {
        val f = clazz.createNormalFun("f()")
        val init = clazz.createClassInitializer()
        assertEquals(listOf<McvmFunction>(f), clazz.functions)
        assertEquals(listOf<McvmFunction>(f, init), vm.allFunctions)
    }

    @Test
    fun `native initializer is registered in all functions but not in functions`() {
        val init = clazz.createNativeClassInitializer()
        assertTrue(clazz.functions.isEmpty())
        assertEquals(listOf<McvmFunction>(init), vm.allFunctions)
    }

    @Test
    fun `second normal initializer is rejected and state unchanged`() {
        val first = clazz.createClassInitializer()
        val error = assertFailsWith<McvmDefinitionException> { clazz.createClassInitializer(varSize = 1) }
        assertEquals(DefinitionError.DUPLICATE_CLASS_INITIALIZER, error.error)
        assertTrue(error.message.orEmpty().contains("Init"))
        assertSame(first, clazz.initializer)
        assertEquals(listOf<McvmFunction>(first), vm.allFunctions)
    }

    @Test
    fun `native after normal initializer is rejected and state unchanged`() {
        val first = clazz.createClassInitializer()
        val error = assertFailsWith<McvmDefinitionException> { clazz.createNativeClassInitializer() }
        assertEquals(DefinitionError.DUPLICATE_CLASS_INITIALIZER, error.error)
        assertTrue(error.message.orEmpty().contains("Init"))
        assertSame(first, clazz.initializer)
        assertEquals(listOf<McvmFunction>(first), vm.allFunctions)
    }

    @Test
    fun `normal after native initializer is rejected and state unchanged`() {
        val first = clazz.createNativeClassInitializer()
        val error = assertFailsWith<McvmDefinitionException> { clazz.createClassInitializer() }
        assertEquals(DefinitionError.DUPLICATE_CLASS_INITIALIZER, error.error)
        assertTrue(error.message.orEmpty().contains("Init"))
        assertSame(first, clazz.initializer)
        assertEquals(listOf<McvmFunction>(first), vm.allFunctions)
    }

    @Test
    fun `negative size is rejected and initializer stays null`() {
        val sizes = listOf<() -> Unit>(
            { clazz.createClassInitializer(varSize = -1) },
            { clazz.createClassInitializer(longHolderSize = -1) },
            { clazz.createClassInitializer(stringHolderSize = -1) },
            { clazz.createClassInitializer(objectHolderSize = -1) },
            { clazz.createClassInitializer(intArrayHolderSize = -1) },
            { clazz.createClassInitializer(longArrayHolderSize = -1) },
            { clazz.createClassInitializer(stringArrayHolderSize = -1) },
            { clazz.createClassInitializer(objectArrayHolderSize = -1) },
        )
        for (create in sizes) {
            val error = assertFailsWith<McvmDefinitionException> { create() }
            assertEquals(DefinitionError.NEGATIVE_SIZE, error.error)
            assertNull(clazz.initializer)
            assertTrue(vm.allFunctions.isEmpty())
        }
    }

    @Test
    fun `negative size is checked before duplicate`() {
        val first = clazz.createClassInitializer()
        val error = assertFailsWith<McvmDefinitionException> { clazz.createClassInitializer(varSize = -1) }
        assertEquals(DefinitionError.NEGATIVE_SIZE, error.error)
        assertSame(first, clazz.initializer)
    }

    @Test
    fun `normal function named clinit with parens does not collide with initializer`() {
        val init = clazz.createClassInitializer()
        val clinit = clazz.createNormalFun("<clinit>()")
        assertFalse(clinit.signature.isClassInitializer)
        assertNotSame(init.signature, clinit.signature)
        assertSame(init, clazz.initializer)
        assertEquals(listOf<McvmFunction>(clinit), clazz.functions)
        assertEquals(listOf<McvmFunction>(init, clinit), vm.allFunctions)
    }

    @Test
    fun `initializer can be created after normal function named clinit`() {
        val clinit = clazz.createNativeFun("<clinit>()")
        val init = clazz.createNativeClassInitializer()
        assertSame(init, clazz.initializer)
        assertEquals(listOf<McvmFunction>(clinit), clazz.functions)
    }

    @Test
    fun `initializers of different classes are independent`() {
        val other = vm.createClass("Child", clazz)
        val parentInit = clazz.createClassInitializer()
        assertNull(other.initializer)
        val childInit = other.createNativeClassInitializer()
        assertSame(parentInit, clazz.initializer)
        assertSame(childInit, other.initializer)
    }

    @Test
    fun `init state is not changed by initializer creation, instance creation, and member access`() {
        assertEquals(ClassInitState.NOT_INITIALIZED, clazz.initState)
        clazz.createClassInitializer()
        assertEquals(ClassInitState.NOT_INITIALIZED, clazz.initState)
        val instance = clazz.newInstance()
        assertEquals(ClassInitState.NOT_INITIALIZED, clazz.initState)
        clazz[0] = 42
        clazz[1] = "text"
        assertEquals(42, clazz.getInt(0))
        assertEquals("text", clazz.getString(1))
        instance[0] = 7L
        assertEquals(7L, instance.getLong(0))
        assertEquals(ClassInitState.NOT_INITIALIZED, clazz.initState)
    }

    @Test
    fun `initializer creation does not check init state`() {
        clazz.initState = ClassInitState.INITIALIZED
        val init = clazz.createNativeClassInitializer()
        assertSame(init, clazz.initializer)
        assertEquals(ClassInitState.INITIALIZED, clazz.initState)
    }
}
