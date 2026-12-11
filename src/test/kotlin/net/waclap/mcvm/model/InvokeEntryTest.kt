// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.McvmConfig
import net.waclap.mcvm.memory.McvmMemoryException
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.MemoryFault
import net.waclap.mcvm.memory.StackType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Kotlin からの呼び出しの入口（`McvmModel.invoke` / `McvmClass.invoke` / `McvmObject.invoke`）と
 * インスタンス作成の入口（`McvmClass.init`）を確かめる（要件 9.5, 11.6, 12.1–12.10, 15.7, 15.12）。
 */
class InvokeEntryTest {
    private val vm = TestModel()
    private val parent = vm.createClass("Parent")
    private val child = vm.createClass("Child", parent)

    private val parentF = parent.createNormalFun("f(I;L)I")
    private val parentCtor = parent.createNormalFun("(I)")
    private val parentH = parent.createNormalFun("h()")
    private val childG = child.createNormalFun("g()")
    private val childMax = child.createNativeFun("max(I;I)I").apply {
        setProcess { vm -> with(vm) { val a = popInt(); val b = popInt(); pushInt(maxOf(a, b)) } }
    }
    private val childF = child.createNormalFun("f(I;L)I")
    private val childObjectMethod = child.createNormalFun("m(^Parent;^Parent)")
    private val childCtor0 = child.createNormalFun("()")
    private val childCtor2 = child.createNormalFun("(^Parent;I;^Parent)")

    private fun depths(): List<Int> = StackType.entries.map { vm.stackDepth(it) }

    private fun initStates(): List<ClassInitState> = vm.classes.map { it.initState }

    // ---- 確定前（要件 12.3） ----

    @Test
    fun `all entries are rejected before confirm without executing or confirming`() {
        val obj = child.newInstance()
        val sig = vm.signature("g()")
        assertFailsWith<IllegalStateException> { vm.invoke(childG) }
        assertFailsWith<IllegalStateException> { child(sig) }
        assertFailsWith<IllegalStateException> { child("g()") }
        assertFailsWith<IllegalStateException> { obj(sig) }
        assertFailsWith<IllegalStateException> { obj("g()") }
        assertTrue(vm.calls.isEmpty())
        assertFalse(vm.isConfirmed)
    }

    @Test
    fun `phase is checked before parsing and resolving`() {
        val obj = child.newInstance()
        assertFailsWith<IllegalStateException> { child("not a signature") }
        assertFailsWith<IllegalStateException> { obj("not a signature") }
        assertFailsWith<IllegalStateException> { child("missing()") }
        assertFailsWith<IllegalStateException> { obj(vm.signature("missing()")) }
        assertTrue(vm.calls.isEmpty())
        assertFalse(vm.isConfirmed)
    }

    // ---- 確定後の解決と委譲（要件 12.1, 12.2, 11.6, 9.5） ----

    @Test
    fun `class call passes the statically resolved function to execute`() {
        vm.confirm()
        child(vm.signature("g()"))
        child("f(I;L)I")
        assertEquals(listOf(TestModel.Call(childG, 0), TestModel.Call(childF, 0)), vm.calls)
    }

    @Test
    fun `class call resolves up to the parent`() {
        vm.confirm()
        child("h()")
        parent("f(I;L)I")
        assertEquals(listOf(TestModel.Call(parentH, 0), TestModel.Call(parentF, 0)), vm.calls)
    }

    @Test
    fun `class call with a constructor signature resolves to the parent constructor with one receiver`() {
        vm.confirm()
        child("(I)")
        assertEquals(listOf(TestModel.Call(parentCtor, 1)), vm.calls)
    }

    @Test
    fun `object call passes the virtually resolved function with one receiver`() {
        vm.confirm()
        val childObj = child.newInstance()
        val parentObj = parent.newInstance()
        childObj("f(I;L)I")
        parentObj(vm.signature("f(I;L)I"))
        assertEquals(listOf(TestModel.Call(childF, 1), TestModel.Call(parentF, 1)), vm.calls)
    }

    @Test
    fun `resolved function call passes receiver count 0 and 1 for constructors`() {
        vm.confirm()
        vm.invoke(childG)
        vm.invoke(parentF)
        vm.invoke(parentCtor)
        assertEquals(
            listOf(TestModel.Call(childG, 0), TestModel.Call(parentF, 0), TestModel.Call(parentCtor, 1)),
            vm.calls,
        )
    }

    @Test
    fun `native and normal functions go through the same entry and resolution`() {
        vm.confirm()
        vm.pushInt(3)
        vm.pushInt(7)
        child("max(I;I)I")
        assertEquals(7, vm.popInt())
        vm.pushInt(9)
        vm.pushInt(2)
        vm.invoke(childMax)
        assertEquals(9, vm.popInt())
        child("g()")
        assertEquals(
            listOf(TestModel.Call(childMax, 0), TestModel.Call(childMax, 0), TestModel.Call(childG, 0)),
            vm.calls,
        )
    }

    // ---- 不正シグネチャ・未発見（要件 12.4, 15.7） ----

    @Test
    fun `invalid signature strings do not execute`() {
        vm.confirm()
        val obj = child.newInstance()
        for (text in listOf("not a signature", "<clinit>", "f(I;L")) {
            val classError = assertFailsWith<McvmDefinitionException> { child(text) }
            assertEquals(DefinitionError.INVALID_SIGNATURE, classError.error)
            val objectError = assertFailsWith<McvmDefinitionException> { obj(text) }
            assertEquals(DefinitionError.INVALID_SIGNATURE, objectError.error)
        }
        assertTrue(vm.calls.isEmpty())
    }

    @Test
    fun `missing functions do not execute`() {
        vm.confirm()
        val parentObj = parent.newInstance()
        val classError = assertFailsWith<McvmModelException> { parent("g()") }
        assertEquals(ModelFault.METHOD_NOT_FOUND, classError.fault)
        assertSame(parent, classError.mcvmClass)
        val objectError = assertFailsWith<McvmModelException> { parentObj(vm.signature("max(I;I)I")) }
        assertEquals(ModelFault.METHOD_NOT_FOUND, objectError.fault)
        assertSame(parent, objectError.mcvmClass)
        assertTrue(vm.calls.isEmpty())
    }

    @Test
    fun `class initializer is not reachable from the entries`() {
        child.createClassInitializer()
        vm.confirm()
        val obj = child.newInstance()
        assertFailsWith<McvmDefinitionException> { child("<clinit>") }
        assertFailsWith<McvmDefinitionException> { obj("<clinit>") }
        assertEquals(ModelFault.METHOD_NOT_FOUND, assertFailsWith<McvmModelException> { child("<clinit>()") }.fault)
        assertEquals(ModelFault.METHOD_NOT_FOUND, assertFailsWith<McvmModelException> { obj("<clinit>()") }.fault)
        assertTrue(vm.calls.isEmpty())
    }

    // ---- スタックと初期化状態（要件 12.5, 12.7, 15.12） ----

    @Test
    fun `entries do not change stack depths or init states`() {
        vm.confirm()
        child.initState = ClassInitState.IN_PROGRESS
        val obj = child.newInstance()
        vm.pushInt(1)
        vm.pushLong(2L)
        vm.pushString("s")
        vm.pushObject(obj)
        vm.pushIntArray(IntArray(1))
        vm.pushLongArray(LongArray(1))
        vm.pushStringArray(arrayOfNulls(1))
        vm.pushObjectArray(arrayOfNulls(1))
        val depthsBefore = depths()
        val statesBefore = initStates()

        child("g()")
        child(vm.signature("(I)"))
        obj("f(I;L)I")
        vm.invoke(parentF)
        vm.invoke(parentCtor)

        assertEquals(5, vm.calls.size)
        assertEquals(depthsBefore, depths())
        assertEquals(statesBefore, initStates())
        assertEquals(listOf(ClassInitState.NOT_INITIALIZED, ClassInitState.IN_PROGRESS), initStates())
    }

    @Test
    fun `object call leaves the receiver and object arguments on the stack`() {
        vm.confirm()
        val receiver = child.newInstance()
        val arg1: McvmObject = parent.newInstance()
        val arg2: McvmObject = child.newInstance()
        vm.pushObject(receiver)
        vm.pushObject(arg1)
        vm.pushObject(arg2)

        receiver("m(^Parent;^Parent)")

        assertEquals(listOf(TestModel.Call(childObjectMethod, 1)), vm.calls)
        assertEquals(3, vm.stackDepth(StackType.OBJECT))
        assertSame(arg2, vm.peekObject(0))
        assertSame(arg1, vm.peekObject(1))
        assertSame(receiver, vm.peekObject(2))
    }

    // ---- インスタンス作成の入口（要件 12.8–12.10） ----

    /** Object 以外の 7 種のスタックに値を 1 つずつ積む。 */
    private fun pushNonObjectValues() {
        vm.pushInt(1)
        vm.pushLong(2L)
        vm.pushString("s")
        vm.pushIntArray(IntArray(1))
        vm.pushLongArray(LongArray(1))
        vm.pushStringArray(arrayOfNulls(1))
        vm.pushObjectArray(arrayOfNulls(1))
    }

    @Test
    fun `init with no object arguments pushes the instance on top and returns it`() {
        vm.confirm()
        val below = parent.newInstance()
        vm.pushObject(below)
        pushNonObjectValues()
        val depthsBefore = depths()

        val created = child.init(vm.signature("()"))

        assertEquals(listOf(TestModel.Call(childCtor0, 1)), vm.calls)
        assertSame(child, created.mcvmClass)
        // TestModel は FrameImage のスタックを消費しないため、差し込んだインスタンスがそのまま残る
        val expected = depthsBefore.toMutableList().also { it[StackType.OBJECT.ordinal] += 1 }
        assertEquals(expected, depths())
        assertSame(created, vm.peekObject(0))
        assertSame(below, vm.peekObject(1))
    }

    @Test
    fun `init inserts the instance directly below the object arguments`() {
        vm.confirm()
        val below = child.newInstance()
        val arg1: McvmObject = parent.newInstance()
        val arg2: McvmObject = child.newInstance()
        vm.pushObject(below)
        vm.pushObject(arg1)
        vm.pushObject(arg2)
        pushNonObjectValues()
        val depthsBefore = depths()

        val created = child.init("(^Parent;I;^Parent)")

        assertEquals(listOf(TestModel.Call(childCtor2, 1)), vm.calls)
        assertSame(child, created.mcvmClass)
        assertNotSame(below, created)
        val expected = depthsBefore.toMutableList().also { it[StackType.OBJECT.ordinal] += 1 }
        assertEquals(expected, depths())
        assertSame(arg2, vm.peekObject(0))
        assertSame(arg1, vm.peekObject(1))
        assertSame(created, vm.peekObject(2))
        assertSame(below, vm.peekObject(3))
    }

    @Test
    fun `init creates a new instance for every call`() {
        vm.confirm()
        val first = child.init("()")
        val second = child.init("()")
        assertNotSame(first, second)
        assertSame(second, vm.peekObject(0))
        assertSame(first, vm.peekObject(1))
        assertEquals(listOf(TestModel.Call(childCtor0, 1), TestModel.Call(childCtor0, 1)), vm.calls)
    }

    @Test
    fun `init is rejected before confirm without inserting or executing`() {
        vm.pushObject(parent.newInstance())
        val depthsBefore = depths()
        assertFailsWith<IllegalStateException> { child.init(vm.signature("()")) }
        assertFailsWith<IllegalStateException> { child.init("()") }
        assertFailsWith<IllegalStateException> { child.init("not a signature") }
        assertFailsWith<IllegalStateException> { child.init("missing()") }
        assertTrue(vm.calls.isEmpty())
        assertFalse(vm.isConfirmed)
        assertEquals(depthsBefore, depths())
    }

    @Test
    fun `init with an invalid signature does not insert or execute`() {
        vm.confirm()
        vm.pushObject(parent.newInstance())
        val depthsBefore = depths()
        for (text in listOf("not a signature", "<clinit>", "(I")) {
            assertEquals(DefinitionError.INVALID_SIGNATURE, assertFailsWith<McvmDefinitionException> { child.init(text) }.error)
        }
        assertTrue(vm.calls.isEmpty())
        assertEquals(depthsBefore, depths())
    }

    @Test
    fun `init with a non-constructor signature is a definition error`() {
        vm.confirm()
        vm.pushObject(parent.newInstance())
        val depthsBefore = depths()
        assertEquals(DefinitionError.INVALID_SIGNATURE, assertFailsWith<McvmDefinitionException> { child.init("g()") }.error)
        assertEquals(
            DefinitionError.INVALID_SIGNATURE,
            assertFailsWith<McvmDefinitionException> { child.init(vm.signature("f(I;L)I")) }.error,
        )
        assertTrue(vm.calls.isEmpty())
        assertEquals(depthsBefore, depths())
    }

    @Test
    fun `init does not resolve the parent constructor`() {
        vm.confirm()
        vm.pushObject(parent.newInstance())
        val depthsBefore = depths()
        val error = assertFailsWith<McvmModelException> { child.init("(I)") }
        assertEquals(ModelFault.METHOD_NOT_FOUND, error.fault)
        assertSame(child, error.mcvmClass)
        assertSame(vm.signature("(I)"), error.signature)
        val missing = assertFailsWith<McvmModelException> { parent.init(vm.signature("()")) }
        assertEquals(ModelFault.METHOD_NOT_FOUND, missing.fault)
        assertSame(parent, missing.mcvmClass)
        assertTrue(vm.calls.isEmpty())
        assertEquals(depthsBefore, depths())
    }

    @Test
    fun `parent init resolves its own constructor`() {
        vm.confirm()
        val created = parent.init("(I)")
        assertEquals(listOf(TestModel.Call(parentCtor, 1)), vm.calls)
        assertSame(parent, created.mcvmClass)
    }

    @Test
    fun `init reports stack overflow when the object stack is full`() {
        val small = TestModel(McvmConfig(objectStackSize = 2))
        val clazz = small.createClass("Small")
        clazz.createNormalFun("()")
        clazz.createNormalFun("(^Small)")
        small.confirm()
        val a = clazz.newInstance()
        val b = clazz.newInstance()
        small.pushObject(a)
        small.pushObject(b)

        assertEquals(MemoryFault.STACK_OVERFLOW, assertFailsWith<McvmMemoryException> { clazz.init("()") }.fault)
        assertEquals(MemoryFault.STACK_OVERFLOW, assertFailsWith<McvmMemoryException> { clazz.init("(^Small)") }.fault)

        assertTrue(small.calls.isEmpty())
        assertEquals(2, small.stackDepth(StackType.OBJECT))
        assertSame(b, small.peekObject(0))
        assertSame(a, small.peekObject(1))
    }

    @Test
    fun `init reports stack underflow when object arguments are missing`() {
        vm.confirm()
        val only = parent.newInstance()
        vm.pushObject(only)
        pushNonObjectValues()
        val depthsBefore = depths()

        val error = assertFailsWith<McvmMemoryException> { child.init("(^Parent;I;^Parent)") }

        assertEquals(MemoryFault.STACK_UNDERFLOW, error.fault)
        assertEquals(StackType.OBJECT, error.type)
        assertEquals(2, error.index)
        assertEquals(1, error.limit)
        assertTrue(vm.calls.isEmpty())
        assertEquals(depthsBefore, depths())
        assertSame(only, vm.peekObject(0))
    }
}
