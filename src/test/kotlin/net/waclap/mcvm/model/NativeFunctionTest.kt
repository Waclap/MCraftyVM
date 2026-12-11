// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.FrameLayout
import net.waclap.mcvm.memory.StackType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * ネイティブ関数の作成と登録・領域サイズ 0・処理の設定と置き換え・処理内からの push / pop を確かめる（要件 9.1, 9.2, 9.3, 9.6）。
 */
class NativeFunctionTest {
    private val vm = TestModel()
    private val clazz = vm.createClass("Math")

    @Test
    fun `native function is created and registered`() {
        val function = clazz.createNativeFun("max(I;I)I")
        assertSame(clazz, function.owner)
        assertSame(vm.signature("max(I;I)I"), function.signature)
        assertEquals(listOf<McvmFunction>(function), clazz.functions)
        assertEquals(listOf<McvmFunction>(function), vm.allFunctions)
    }

    @Test
    fun `native and normal functions are registered in creation order`() {
        val a = clazz.createNormalFun("a()")
        val b = clazz.createNativeFun("b()")
        val c = clazz.createNormalFun("c()")
        assertEquals(listOf<McvmFunction>(a, b, c), clazz.functions)
        assertEquals(listOf<McvmFunction>(a, b, c), vm.allFunctions)
    }

    @Test
    fun `all sizes are zero`() {
        val layout: FrameLayout = clazz.createNativeFun("f(I;L)I")
        assertEquals(0, layout.varListSize)
        assertEquals(0, layout.longHolderSize)
        assertEquals(0, layout.stringHolderSize)
        assertEquals(0, layout.objectHolderSize)
        assertEquals(0, layout.intArrayHolderSize)
        assertEquals(0, layout.longArrayHolderSize)
        assertEquals(0, layout.stringArrayHolderSize)
        assertEquals(0, layout.objectArrayHolderSize)
    }

    @Test
    fun `duplicate with existing normal function is rejected and not registered`() {
        val normal = clazz.createNormalFun("f(I)I")
        val e = assertFailsWith<McvmDefinitionException> { clazz.createNativeFun("f(I)I") }
        assertEquals(DefinitionError.DUPLICATE_FUNCTION, e.error)
        assertEquals(listOf<McvmFunction>(normal), clazz.functions)
        assertEquals(listOf<McvmFunction>(normal), vm.allFunctions)
    }

    @Test
    fun `duplicate native function is rejected and normal function cannot shadow it`() {
        val native = clazz.createNativeFun("f()")
        assertEquals(
            DefinitionError.DUPLICATE_FUNCTION,
            assertFailsWith<McvmDefinitionException> { clazz.createNativeFun("f()") }.error,
        )
        assertEquals(
            DefinitionError.DUPLICATE_FUNCTION,
            assertFailsWith<McvmDefinitionException> { clazz.createNormalFun("f()") }.error,
        )
        assertEquals(listOf<McvmFunction>(native), vm.allFunctions)
    }

    @Test
    fun `invalid signature is rejected and not registered`() {
        val e = assertFailsWith<McvmDefinitionException> { clazz.createNativeFun("f(X)") }
        assertEquals(DefinitionError.INVALID_SIGNATURE, e.error)
        assertTrue(clazz.functions.isEmpty())
        assertTrue(vm.allFunctions.isEmpty())
    }

    @Test
    fun `child class can define native function with parent's signature`() {
        val child = vm.createClass("Child", clazz)
        val parentFun = clazz.createNativeFun("f()")
        val childFun = child.createNativeFun("f()")
        assertEquals(listOf<McvmFunction>(childFun), child.functions)
        assertEquals(listOf<McvmFunction>(parentFun, childFun), vm.allFunctions)
    }

    @Test
    fun `process is held and can be replaced`() {
        val function = clazz.createNativeFun("f()")
        val first = NativeProcess { }
        val second = NativeProcess { }
        function.setProcess(first)
        function.setProcess(second)
        vm.confirm()
        assertSame(second, function.process)
    }

    @Test
    fun `reading process before confirm throws IllegalStateException`() {
        val function = clazz.createNativeFun("f()")
        assertFailsWith<IllegalStateException> { function.process }
        function.setProcess { }
        assertFailsWith<IllegalStateException> { function.process }
    }

    @Test
    fun `process can use push and pop of the vm`() {
        val max = clazz.createNativeFun("max(I;I)I")
        max.setProcess { vm ->
            with(vm) {
                val a = popInt()
                val b = popInt()
                pushInt(maxOf(a, b))
            }
        }
        vm.confirm()
        vm.pushInt(3)
        vm.pushInt(7)
        max.process.execute(vm)
        assertEquals(7, vm.popInt())
        assertEquals(0, vm.stackDepth(StackType.INT))
    }

    @Test
    fun `process can call another function through the vm entry`() {
        val double = clazz.createNativeFun("double(I)I")
        double.setProcess { vm -> with(vm) { pushInt(popInt() * 2) } }
        val quad = clazz.createNativeFun("quad(I)I")
        quad.setProcess { vm ->
            with(vm) {
                invoke(double)
                clazz("double(I)I")
            }
        }
        vm.confirm()
        vm.pushInt(5)
        clazz("quad(I)I")
        assertEquals(20, vm.popInt())
        assertEquals(0, vm.stackDepth(StackType.INT))
        assertEquals(listOf<McvmFunction>(quad, double, double), vm.calls.map { it.function })
    }
}
