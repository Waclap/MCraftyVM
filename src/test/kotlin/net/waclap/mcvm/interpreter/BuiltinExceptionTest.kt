// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.DefinitionError
import net.waclap.mcvm.model.McvmDefinitionException
import net.waclap.mcvm.model.NativeFunction
import net.waclap.mcvm.model.getObject
import net.waclap.mcvm.model.getString
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.model.set

/**
 * 組み込み例外クラスの登録・名前・継承・コンストラクター・メッセージの読み取り（要件 15.1, 15.2, 15.6, 15.7, 15.8, 18.10）。
 */
class BuiltinExceptionTest {
    private class Foreign : McvmObject()

    private val expectedNames = listOf(
        "mcvm.lang.Exception",
        "mcvm.lang.ArithmeticException",
        "mcvm.lang.IndexOutOfBoundsException",
        "mcvm.lang.NullPointerException",
        "mcvm.lang.ClassCastException",
        "mcvm.lang.MethodNotFoundException",
        "mcvm.lang.NegativeArraySizeException",
        "mcvm.lang.StackOverflowException",
        "mcvm.lang.InvalidCodeException",
        "mcvm.lang.CommandException",
        "mcvm.lang.NativeException",
        "mcvm.lang.ClassInitializationException",
    )

    @Test
    fun `twelve kinds have the specified class names`() {
        assertEquals(12, BuiltinExceptionKind.entries.size)
        assertEquals(expectedNames, BuiltinExceptionKind.entries.map { it.className })
        assertEquals("mcvm.lang.InvalidCodeException", BuiltinExceptionKind.INVALID_CODE.className)
    }

    @Test
    fun `builtin classes are registered right after creation and the vm stays unconfirmed`() {
        val vm = Mcvm.create()
        assertFalse(vm.isConfirmed)
        assertEquals(expectedNames, vm.classes.map { it.name })
        for (kind in BuiltinExceptionKind.entries) {
            assertSame(vm.findClass(kind.className), vm.builtins[kind])
        }
        assertSame(vm.builtins[BuiltinExceptionKind.BASE], vm.builtins.base)
    }

    @Test
    fun `builtin classes are registered before user classes`() {
        val vm = Mcvm()
        val user = vm.createClass("user.Main")
        assertEquals(expectedNames + "user.Main", vm.classes.map { it.name })
        assertSame(user, vm.classes.last())
    }

    @Test
    fun `inheritance and field layout follow the design`() {
        val vm = Mcvm.create()
        val base = vm.builtins.base
        assertNull(base.parent)
        assertEquals(1, base.fieldSize)
        assertEquals(1, base.instanceFieldSize)
        for (kind in BuiltinExceptionKind.entries) {
            val cls = vm.builtins[kind]
            assertEquals(kind.className, cls.name)
            assertTrue(cls isChildOf base, "${kind.className} must descend from the base class")
            if (kind == BuiltinExceptionKind.BASE) continue
            assertSame(base, cls.parent, "${kind.className} must be a direct child of the base class")
            val expectedOwnFields = if (kind == BuiltinExceptionKind.CLASS_INIT) 1 else 0
            assertEquals(expectedOwnFields, cls.fieldSize, kind.className)
            assertEquals(1 + expectedOwnFields, cls.instanceFieldSize, kind.className)
        }
    }

    @Test
    fun `each builtin class has native no-message and message constructors`() {
        val vm = Mcvm.create()
        for (kind in BuiltinExceptionKind.entries) {
            val cls = vm.builtins[kind]
            assertIs<NativeFunction>(cls.findDeclared(vm.signature("()")), kind.className)
            assertIs<NativeFunction>(cls.findDeclared(vm.signature("(T)")), kind.className)
        }
    }

    @Test
    fun `confirming with a user class also confirms builtin classes`() {
        val vm = Mcvm.create()
        val user = vm.createClass("user.Main")
        user.createNativeFun("f()").setProcess { }
        val noMessage = vm.builtins.base.findDeclared(vm.signature("()"))
        assertIs<NativeFunction>(noMessage)
        assertFailsWith<IllegalStateException> { noMessage.process }
        vm.confirm()
        assertTrue(vm.isConfirmed)
        for (kind in BuiltinExceptionKind.entries) {
            val cls = vm.builtins[kind]
            val withMessage = cls.findDeclared(vm.signature("(T)"))
            assertIs<NativeFunction>(withMessage)
            assertNotNull(withMessage.process)
        }
    }

    @Test
    fun `registering a class with a builtin name is rejected as duplicate`() {
        val vm = Mcvm.create()
        for (name in expectedNames) {
            val error = assertFailsWith<McvmDefinitionException> { vm.createClass(name) }
            assertEquals(DefinitionError.DUPLICATE_CLASS, error.error)
        }
        assertEquals(12, vm.classes.size)
    }

    @Test
    fun `user exception class can extend a builtin class`() {
        val vm = Mcvm.create()
        val custom = vm.createClass("my.lang.MyError", parent = vm.builtins.base, fieldSize = 1)
        val byName = vm.createClass("my.lang.MyArith", parent = BuiltinExceptionKind.ARITHMETIC.className)
        vm.confirm()
        assertTrue(custom isChildOf vm.builtins.base)
        assertTrue(byName isChildOf vm.builtins[BuiltinExceptionKind.ARITHMETIC])
        val obj = custom.newInstance()
        obj[0] = "custom"
        assertEquals("custom", vm.builtins.messageOf(obj))
    }

    @Test
    fun `message constructor pops message then receiver and stores the message`() {
        val vm = Mcvm.create()
        vm.confirm()
        for (kind in BuiltinExceptionKind.entries) {
            val cls = vm.builtins[kind]
            val ctor = cls.findDeclared(vm.signature("(T)"))
            assertIs<NativeFunction>(ctor)
            val receiver = cls.newInstance()
            vm.pushObject(receiver)
            vm.pushString("boom")
            ctor.process.execute(vm)
            assertEquals("boom", receiver.getString(0))
            assertEquals("boom", vm.builtins.messageOf(receiver))
            assertEquals(0, vm.stackDepth(StackType.OBJECT))
            assertEquals(0, vm.stackDepth(StackType.STRING))
        }
    }

    @Test
    fun `no-message constructor only pops the receiver`() {
        val vm = Mcvm.create()
        vm.confirm()
        val cls = vm.builtins[BuiltinExceptionKind.NULL_POINTER]
        val ctor = cls.findDeclared(vm.signature("()"))
        assertIs<NativeFunction>(ctor)
        val receiver = cls.newInstance()
        vm.pushObject(receiver)
        ctor.process.execute(vm)
        assertNull(vm.builtins.messageOf(receiver))
        assertEquals(0, vm.stackDepth(StackType.OBJECT))
    }

    @Test
    fun `create builds an instance of the kind with the message`() {
        val vm = Mcvm.create()
        val obj = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "/ by zero")
        assertSame(vm.builtins[BuiltinExceptionKind.ARITHMETIC], obj.mcvmClass)
        assertEquals("/ by zero", vm.builtins.messageOf(obj))
    }

    @Test
    fun `class init exception keeps its cause in field 1`() {
        val vm = Mcvm.create()
        val cause = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "/ by zero")
        val obj = vm.builtins.create(BuiltinExceptionKind.CLASS_INIT, "init failed", cause)
        assertSame(vm.builtins[BuiltinExceptionKind.CLASS_INIT], obj.mcvmClass)
        assertEquals("init failed", vm.builtins.messageOf(obj))
        assertSame(cause, obj.getObject(1))
        val noCause = vm.builtins.create(BuiltinExceptionKind.CLASS_INIT, "failed state", null)
        assertNull(noCause.getObject(1))
    }

    @Test
    fun `messageOf returns null for non builtin objects`() {
        val vm = Mcvm.create()
        val other = vm.createClass("user.Plain", fieldSize = 1)
        val obj = other.newInstance()
        obj[0] = "not a message"
        assertNull(vm.builtins.messageOf(obj))
        assertNull(vm.builtins.messageOf(Foreign()))
    }

    @Test
    fun `create with null message leaves field 0 null`() {
        val vm = Mcvm.create()
        val obj = vm.builtins.create(BuiltinExceptionKind.NULL_POINTER, null)
        assertSame(vm.builtins[BuiltinExceptionKind.NULL_POINTER], obj.mcvmClass)
        assertNull(obj.getString(0))
        assertNull(vm.builtins.messageOf(obj))
    }

    @Test
    fun `held constructor signatures are the interned message and no-message signatures`() {
        val vm = Mcvm.create()
        assertSame(vm.signature("(T)"), vm.builtins.messageConstructor)
        assertSame(vm.signature("()"), vm.builtins.noMessageConstructor)
        assertSame(vm.builtins.messageConstructor, vm.builtins.messageConstructor)
    }

    @Test
    fun `held constructor signatures resolve a constructor of every builtin class`() {
        val vm = Mcvm.create()
        vm.confirm()
        for (kind in BuiltinExceptionKind.entries) {
            val cls = vm.builtins[kind]
            assertIs<NativeFunction>(cls.resolveConstructor(vm.builtins.messageConstructor), kind.className)
            assertIs<NativeFunction>(cls.resolveConstructor(vm.builtins.noMessageConstructor), kind.className)
        }
    }

    @Test
    fun `toRuntimeException builds the exception leaving the vm with class name and message`() {
        val vm = Mcvm.create()
        val obj = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "/ by zero")
        val error = vm.toRuntimeException(obj)
        assertSame(obj, error.exception)
        assertEquals("mcvm.lang.ArithmeticException", error.exceptionClassName)
        assertEquals("/ by zero", error.exceptionMessage)
        assertNull(error.originFunction)
        assertEquals(-1, error.originPc)
    }
}
