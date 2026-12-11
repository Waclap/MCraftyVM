// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.McvmObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * 呼び出し先の解決（静的・仮想・コンストラクター）を確かめる（要件 11.1–11.4, 11.6, 15.7）。
 */
class CallResolutionTest {
    private class Foreign : McvmObject()

    private val vm = TestModel()
    private val root = vm.createClass("Root")
    private val parent = vm.createClass("Parent", root)
    private val child = vm.createClass("Child", parent)

    private val rootF = root.createNormalFun("f(I;L)I")
    private val parentG = parent.createNativeFun("g()")
    private val parentF = parent.createNormalFun("f(I;L)I")
    private val parentCtor = parent.createNormalFun("(I)")
    private val rootCtor = root.createNormalFun("(I)")
    private val childH = child.createNormalFun("h()")

    @Test
    fun `findDeclared looks only at the own class`() {
        assertSame(parentF, parent.findDeclared(vm.signature("f(I;L)I")))
        assertSame(parentG, parent.findDeclared(vm.signature("g()")))
        assertNull(child.findDeclared(vm.signature("g()")))
        assertNull(child.findDeclared(vm.signature("f(I;L)I")))
    }

    @Test
    fun `static resolution finds the own function first`() {
        assertSame(childH, child.resolveStatic(vm.signature("h()")))
        assertSame(parentF, parent.resolveStatic(vm.signature("f(I;L)I")))
    }

    @Test
    fun `static resolution walks up to the parent and grandparent`() {
        assertSame(parentG, child.resolveStatic(vm.signature("g()")))
        assertSame(parentF, child.resolveStatic(vm.signature("f(I;L)I")))
        assertSame(rootF, root.resolveStatic(vm.signature("f(I;L)I")))
    }

    @Test
    fun `static resolution with a constructor signature returns the parent constructor when the own class lacks one`() {
        assertSame(parentCtor, child.resolveStatic(vm.signature("(I)")))
    }

    @Test
    fun `static resolution with a constructor signature prefers the own constructor`() {
        assertSame(parentCtor, parent.resolveStatic(vm.signature("(I)")))
        assertSame(rootCtor, root.resolveStatic(vm.signature("(I)")))
    }

    @Test
    fun `virtual resolution prefers the child override`() {
        val other = TestModel()
        val base = other.createClass("Base")
        val derived = other.createClass("Derived", base)
        val baseF = base.createNormalFun("f(I;L)I")
        val derivedF = derived.createNormalFun("f(I;L)I")
        val baseG = base.createNativeFun("g()")
        val signature = other.signature("f(I;L)I")

        assertSame(derivedF, other.resolveVirtual(derived.newInstance(), signature))
        assertSame(baseF, other.resolveVirtual(base.newInstance(), signature))
        assertSame(baseG, other.resolveVirtual(derived.newInstance(), other.signature("g()")))
    }

    @Test
    fun `virtual resolution starts from the runtime class of the receiver`() {
        assertSame(childH, vm.resolveVirtual(child.newInstance(), vm.signature("h()")))
        assertSame(rootF, vm.resolveVirtual(root.newInstance(), vm.signature("f(I;L)I")))
        assertSame(parentF, vm.resolveVirtual(child.newInstance(), vm.signature("f(I;L)I")))
    }

    @Test
    fun `constructor resolution returns the own constructor`() {
        assertSame(parentCtor, parent.resolveConstructor(vm.signature("(I)")))
        assertSame(rootCtor, root.resolveConstructor(vm.signature("(I)")))
    }

    @Test
    fun `constructor resolution does not inherit from the parent`() {
        val signature = vm.signature("(I)")
        val error = assertFailsWith<McvmModelException> { child.resolveConstructor(signature) }
        assertEquals(ModelFault.METHOD_NOT_FOUND, error.fault)
        assertSame(child, error.mcvmClass)
        assertSame(signature, error.signature)
    }

    @Test
    fun `static resolution reports METHOD_NOT_FOUND with the start class and signature`() {
        val signature = vm.signature("missing(I)L")
        val error = assertFailsWith<McvmModelException> { child.resolveStatic(signature) }
        assertEquals(ModelFault.METHOD_NOT_FOUND, error.fault)
        assertSame(child, error.mcvmClass)
        assertSame(signature, error.signature)
        assertEquals(-1, error.index)
        assertNull(error.target)
    }

    @Test
    fun `static resolution does not look at descendants`() {
        val signature = vm.signature("h()")
        val error = assertFailsWith<McvmModelException> { parent.resolveStatic(signature) }
        assertEquals(ModelFault.METHOD_NOT_FOUND, error.fault)
        assertSame(parent, error.mcvmClass)
        assertSame(signature, error.signature)
    }

    @Test
    fun `virtual resolution reports METHOD_NOT_FOUND with the runtime class and signature`() {
        val signature = vm.signature("missing()")
        val error = assertFailsWith<McvmModelException> { vm.resolveVirtual(child.newInstance(), signature) }
        assertEquals(ModelFault.METHOD_NOT_FOUND, error.fault)
        assertSame(child, error.mcvmClass)
        assertSame(signature, error.signature)
    }

    @Test
    fun `virtual resolution on a non-instance receiver reports FOREIGN_OBJECT`() {
        val error = assertFailsWith<McvmModelException> { vm.resolveVirtual(Foreign(), vm.signature("h()")) }
        assertEquals(ModelFault.FOREIGN_OBJECT, error.fault)
    }

    @Test
    fun `no resolver returns the class initializer`() {
        val initializer = child.createClassInitializer()
        root.createNativeClassInitializer()
        val reserved = vm.signatureTable.classInitializer

        assertNull(child.findDeclared(reserved))
        assertNull(root.findDeclared(reserved))
        for (resolve in listOf<() -> McvmFunction>(
            { child.resolveStatic(reserved) },
            { child.resolveConstructor(reserved) },
            { root.resolveStatic(reserved) },
            { vm.resolveVirtual(child.newInstance(), reserved) },
        )) {
            val error = assertFailsWith<McvmModelException> { resolve() }
            assertEquals(ModelFault.METHOD_NOT_FOUND, error.fault)
            assertSame(reserved, error.signature)
        }
        assertSame(initializer, child.initializer)
    }

    @Test
    fun `a normal function named clinit is resolved separately from the class initializer`() {
        val initializer = child.createClassInitializer()
        val clinit = child.createNormalFun("<clinit>()")
        val signature = vm.signature("<clinit>()")

        assertNotSame(vm.signatureTable.classInitializer, signature)
        assertSame(clinit, child.findDeclared(signature))
        assertSame(clinit, child.resolveStatic(signature))
        assertSame(clinit, vm.resolveVirtual(child.newInstance(), signature))
        assertNotSame<McvmFunction>(initializer, child.resolveStatic(signature))
        assertNull(child.findDeclared(vm.signatureTable.classInitializer))
    }

    @Test
    fun `resolution remains available after confirm`() {
        val confirmed = TestModel()
        val base = confirmed.createClass("Base")
        val derived = confirmed.createClass("Derived", base)
        val baseF = base.createNativeFun("f(I;L)I")
        baseF.setProcess { }
        val ctor = derived.createNativeFun("(I)")
        ctor.setProcess { }
        confirmed.confirm()

        val signature = confirmed.signature("f(I;L)I")
        assertSame(baseF, derived.resolveStatic(signature))
        assertSame(baseF, confirmed.resolveVirtual(derived.newInstance(), signature))
        assertSame(ctor, derived.resolveConstructor(confirmed.signature("(I)")))
        assertSame(baseF, base.findDeclared(signature))
    }
}
