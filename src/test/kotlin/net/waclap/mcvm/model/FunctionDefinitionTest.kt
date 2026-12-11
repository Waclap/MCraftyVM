// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.FrameLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 通常関数の作成・領域サイズ・拒否時の未登録・子クラスでの同一シグネチャ・登録順を確かめる（要件 6.1–6.6）。
 */
class FunctionDefinitionTest {
    private val vm = TestModel()
    private val parent = vm.createClass("Parent")
    private val child = vm.createClass("Child", parent)

    @Test
    fun `eight sizes are readable as FrameLayout`() {
        val function = parent.createNormalFun(
            "f(I)",
            varSize = 1,
            longHolderSize = 2,
            stringHolderSize = 3,
            objectHolderSize = 4,
            intArrayHolderSize = 5,
            longArrayHolderSize = 6,
            stringArrayHolderSize = 7,
            objectArrayHolderSize = 8,
        )
        val layout: FrameLayout = function
        assertEquals(1, layout.varListSize)
        assertEquals(2, layout.longHolderSize)
        assertEquals(3, layout.stringHolderSize)
        assertEquals(4, layout.objectHolderSize)
        assertEquals(5, layout.intArrayHolderSize)
        assertEquals(6, layout.longArrayHolderSize)
        assertEquals(7, layout.stringArrayHolderSize)
        assertEquals(8, layout.objectArrayHolderSize)
    }

    @Test
    fun `omitted sizes are zero`() {
        val function = parent.createNormalFun("f()", varSize = 3)
        assertEquals(3, function.varListSize)
        assertEquals(0, function.longHolderSize)
        assertEquals(0, function.stringHolderSize)
        assertEquals(0, function.objectHolderSize)
        assertEquals(0, function.intArrayHolderSize)
        assertEquals(0, function.longArrayHolderSize)
        assertEquals(0, function.stringArrayHolderSize)
        assertEquals(0, function.objectArrayHolderSize)
        val bare = parent.createNormalFun("g()")
        assertEquals(0, bare.varListSize)
    }

    @Test
    fun `function carries owner and interned signature`() {
        val function = parent.createNormalFun("f(I;L)T")
        assertSame(parent, function.owner)
        assertSame(vm.signature("f(I;L)T"), function.signature)
        assertIs<McvmFunction>(function)
        assertSame(function, parent.functions.single())
    }

    @Test
    fun `constructor signature is accepted as a normal function`() {
        val constructor = parent.createNormalFun("(I)", varSize = 1)
        assertTrue(constructor.signature.isConstructor)
        assertEquals(listOf<McvmFunction>(constructor), parent.functions)
    }

    @Test
    fun `duplicate signature in the same class is rejected and not registered`() {
        val first = parent.createNormalFun("f(I)")
        val e = assertFailsWith<McvmDefinitionException> { parent.createNormalFun("f(I)", varSize = 2) }
        assertEquals(DefinitionError.DUPLICATE_FUNCTION, e.error)
        assertTrue("f(I)" in e.detail)
        assertEquals(listOf<McvmFunction>(first), parent.functions)
        assertEquals(listOf<McvmFunction>(first), vm.allFunctions)
    }

    @Test
    fun `same name with different signature is not a duplicate`() {
        val a = parent.createNormalFun("f(I)")
        val b = parent.createNormalFun("f(L)")
        val c = parent.createNormalFun("f(I)I")
        assertEquals(listOf<McvmFunction>(a, b, c), parent.functions)
    }

    @Test
    fun `invalid signature is rejected and not registered`() {
        for (text in listOf("f", "f(Q)", "(I)I", "", "f(I")) {
            val e = assertFailsWith<McvmDefinitionException>(text) { parent.createNormalFun(text) }
            assertEquals(DefinitionError.INVALID_SIGNATURE, e.error)
        }
        assertTrue(parent.functions.isEmpty())
        assertTrue(vm.allFunctions.isEmpty())
    }

    @Test
    fun `negative size is rejected and not registered`() {
        val attempts: List<() -> Unit> = listOf(
            { parent.createNormalFun("f()", varSize = -1) },
            { parent.createNormalFun("f()", longHolderSize = -1) },
            { parent.createNormalFun("f()", stringHolderSize = -1) },
            { parent.createNormalFun("f()", objectHolderSize = -1) },
            { parent.createNormalFun("f()", intArrayHolderSize = -1) },
            { parent.createNormalFun("f()", longArrayHolderSize = -1) },
            { parent.createNormalFun("f()", stringArrayHolderSize = -1) },
            { parent.createNormalFun("f()", objectArrayHolderSize = -1) },
        )
        for (attempt in attempts) {
            val e = assertFailsWith<McvmDefinitionException> { attempt() }
            assertEquals(DefinitionError.NEGATIVE_SIZE, e.error)
        }
        assertTrue(parent.functions.isEmpty())
        assertTrue(vm.allFunctions.isEmpty())
        // 拒否の後でも同じシグネチャを定義できる（重複として残っていない）
        parent.createNormalFun("f()")
        assertEquals(1, parent.functions.size)
    }

    @Test
    fun `invalid signature is checked before negative size`() {
        val e = assertFailsWith<McvmDefinitionException> { parent.createNormalFun("bad", varSize = -1) }
        assertEquals(DefinitionError.INVALID_SIGNATURE, e.error)
    }

    @Test
    fun `negative size is checked before duplicate`() {
        parent.createNormalFun("f()")
        val e = assertFailsWith<McvmDefinitionException> { parent.createNormalFun("f()", varSize = -1) }
        assertEquals(DefinitionError.NEGATIVE_SIZE, e.error)
    }

    @Test
    fun `child class may define the same signature as its parent`() {
        val inParent = parent.createNormalFun("f(I)")
        val inChild = child.createNormalFun("f(I)")
        assertNotSame<McvmFunction>(inParent, inChild)
        assertSame(inParent.signature, inChild.signature)
        assertSame(child, inChild.owner)
        assertEquals(listOf<McvmFunction>(inParent), parent.functions)
        assertEquals(listOf<McvmFunction>(inChild), child.functions)
    }

    @Test
    fun `functions are listed in registration order`() {
        val a = parent.createNormalFun("b()")
        val b = parent.createNormalFun("a()")
        val c = parent.createNormalFun("(I)")
        val d = parent.createNormalFun("c(L)L")
        assertEquals(listOf<McvmFunction>(a, b, c, d), parent.functions)
    }

    @Test
    fun `functions is a read-only view`() {
        val view = parent.functions
        assertTrue(view.isEmpty())
        val a = parent.createNormalFun("f()")
        assertEquals(listOf<McvmFunction>(a), view)
        @Suppress("UNCHECKED_CAST")
        val mutable = view as MutableList<McvmFunction>
        assertFailsWith<UnsupportedOperationException> { mutable.add(a) }
        assertFailsWith<UnsupportedOperationException> { mutable.clear() }
        assertEquals(listOf<McvmFunction>(a), parent.functions)
    }

    @Test
    fun `vm keeps all functions in creation order across classes`() {
        val a = parent.createNormalFun("f()")
        val b = child.createNormalFun("f()")
        val c = parent.createNormalFun("g()")
        assertEquals(listOf<McvmFunction>(a, b, c), vm.allFunctions)
    }
}
