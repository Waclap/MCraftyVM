// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmConfig
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.ClassInitState
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmDefinitionException
import net.waclap.mcvm.model.getInt
import net.waclap.mcvm.model.invoke
import net.waclap.mcvm.model.set

/**
 * VM 本体の作成の入口と作成直後の状態（要件 7.8, 18.1, 18.10）、
 * クラスモデルの入口のレシーバー数と未捕捉の例外の後始末（要件 17.3, 18.9）、
 * Kotlin からの静的呼び出し・メソッド呼び出しの入口（要件 17.6, 18.2–18.5, 18.7–18.9, 18.11, 21.2）。
 */
class InvokeApiTest {
    /** [McvmConfig] の全 19 項目を名前つきで並べる。 */
    private fun McvmConfig.items(): List<Pair<String, Int>> = listOf(
        "maxInstruction" to maxInstruction,
        "intStackSize" to intStackSize,
        "longStackSize" to longStackSize,
        "stringStackSize" to stringStackSize,
        "objectStackSize" to objectStackSize,
        "intArrayStackSize" to intArrayStackSize,
        "longArrayStackSize" to longArrayStackSize,
        "stringArrayStackSize" to stringArrayStackSize,
        "objectArrayStackSize" to objectArrayStackSize,
        "varListSize" to varListSize,
        "longHolderSize" to longHolderSize,
        "stringHolderSize" to stringHolderSize,
        "objectHolderSize" to objectHolderSize,
        "intArrayHolderSize" to intArrayHolderSize,
        "longArrayHolderSize" to longArrayHolderSize,
        "stringArrayHolderSize" to stringArrayHolderSize,
        "objectArrayHolderSize" to objectArrayHolderSize,
        "maxFrameDepth" to maxFrameDepth,
        "maxStackMarks" to maxStackMarks,
    )

    @Test
    fun `create with config uses that config`() {
        val config = McvmConfig(maxInstruction = 10, intStackSize = 7)
        val vm = Mcvm.create(config)
        assertSame(config, vm.config)
        assertFalse(vm.isConfirmed)
    }

    @Test
    fun `constructor with default config is available`() {
        val vm = Mcvm()
        assertEquals(McvmConfig().items(), vm.config.items())
        assertEquals(12, vm.classes.size)
    }

    @Test
    fun `create without arguments uses memory defaults`() {
        val vm = Mcvm.create()
        assertEquals(McvmConfig().items(), vm.config.items())
        assertFalse(vm.isConfirmed)
    }

    @Test
    fun `create with named arguments forwards every item`() {
        val vm = Mcvm.create(
            maxInstruction = 1,
            intStackSize = 2,
            longStackSize = 3,
            stringStackSize = 4,
            objectStackSize = 5,
            intArrayStackSize = 6,
            longArrayStackSize = 7,
            stringArrayStackSize = 8,
            objectArrayStackSize = 9,
            varListSize = 10,
            longHolderSize = 11,
            stringHolderSize = 12,
            objectHolderSize = 13,
            intArrayHolderSize = 14,
            longArrayHolderSize = 15,
            stringArrayHolderSize = 16,
            objectArrayHolderSize = 17,
            maxFrameDepth = 18,
            maxStackMarks = 19,
        )
        assertEquals((1..19).toList(), vm.config.items().map { it.second })
        assertFalse(vm.isConfirmed)
        assertEquals(12, vm.classes.size)
    }

    @Test
    fun `create with named arguments keeps defaults for omitted items`() {
        val vm = Mcvm.create(objectStackSize = 3)
        val expected = McvmConfig(objectStackSize = 3).items()
        assertEquals(expected, vm.config.items())
    }

    @Test
    fun `invalid named argument is rejected by config validation`() {
        assertFailsWith<IllegalArgumentException> { Mcvm.create(maxInstruction = 0) }
    }

    @Test
    fun `runtime state has its initial values right after creation`() {
        val vm = Mcvm.create()
        assertFalse(vm.flag)
        assertEquals(0, vm.instructionCount)
        assertEquals(0, vm.activationDepth)
        assertFalse(vm.isExecuting)
        assertNull(vm.originFunction)
        assertEquals(-1, vm.originPc)
        assertNull(vm.commandExecutor)
        assertNull(vm.tickClock)
    }

    @Test
    fun `command executor and tick clock can be set and instruction count reset`() {
        val vm = Mcvm.create()
        val executor = McvmCommandExecutor { 1 }
        val clock = McvmTickClock { 5L }
        vm.commandExecutor = executor
        vm.tickClock = clock
        assertSame(executor, vm.commandExecutor)
        assertSame(clock, vm.tickClock)
        vm.instructionCount = 42
        assertEquals(42, vm.instructionCount)
        vm.resetInstructionCount()
        assertEquals(0, vm.instructionCount)
    }
    @Test
    fun `object entry removes the receiver together with the arguments`() {
        val kit = BytecodeTestKit()
        kit.function("m(I;^test.Test)") { append(0xFF) }
        kit.confirm()
        val vm = kit.vm
        val below = kit.testClass.newInstance()
        val receiver = kit.testClass.newInstance()
        val arg = kit.testClass.newInstance()
        vm.pushObject(below)
        vm.pushObject(receiver)
        vm.pushObject(arg)
        vm.pushInt(1)
        assertFailsWith<McvmRuntimeException> { receiver("m(I;^test.Test)") }
        kit.assertDepths(obj = 1)
        assertEquals(0, vm.frameDepth)
        assertEquals(listOf(below), kit.popObjects())
    }

    @Test
    fun `class entry of a non constructor removes only the arguments`() {
        val kit = BytecodeTestKit()
        kit.function("f(I;^test.Test)") { append(0xFF) }
        kit.confirm()
        val vm = kit.vm
        val below = kit.testClass.newInstance()
        val arg = kit.testClass.newInstance()
        vm.pushObject(below)
        vm.pushObject(arg)
        vm.pushInt(1)
        assertFailsWith<McvmRuntimeException> { kit.testClass("f(I;^test.Test)") }
        assertEquals(listOf(below), kit.popObjects())
        kit.assertDepths()
    }

    @Test
    fun `model entry of a non constructor removes only the arguments`() {
        val kit = BytecodeTestKit()
        val fn = kit.function("f(^test.Test)") { append(0xFF) }
        kit.confirm()
        val vm = kit.vm
        val below = kit.testClass.newInstance()
        vm.pushObject(below)
        vm.pushObject(null)
        assertFailsWith<McvmRuntimeException> { vm.invoke(fn) }
        assertEquals(listOf(below), kit.popObjects())
    }

    @Test
    fun `class entry of a constructor removes the receiver too`() {
        val kit = BytecodeTestKit()
        kit.function("(I)") { append(0xFF) }
        kit.confirm()
        val vm = kit.vm
        val below = kit.testClass.newInstance()
        vm.pushObject(below)
        vm.pushObject(kit.testClass.newInstance())
        vm.pushInt(1)
        assertFailsWith<McvmRuntimeException> { kit.testClass("(I)") }
        assertEquals(listOf(below), kit.popObjects())
        kit.assertDepths()
    }

    @Test
    fun `successful object entry leaves stacks to the callee`() {
        val kit = BytecodeTestKit()
        kit.function("m()") { append(McvmPrimitiveInstructions.RET) }
        kit.confirm()
        val vm = kit.vm
        val receiver = kit.testClass.newInstance()
        vm.pushObject(receiver)
        receiver("m()")
        assertEquals(listOf(receiver), kit.popObjects())
        assertEquals(0, vm.frameDepth)
    }

    // ---- Kotlin からの入口の補助 ----

    /** 入口のテストの土台。実行された関数・初期化子・コマンドを [log] に記録する。 */
    private class EntryFixture {
        val kit = BytecodeTestKit()
        val vm: Mcvm get() = kit.vm
        val log = ArrayList<String>()

        /** [cls] に、呼ばれると `<クラス名>.<シグネチャ>` を記録するネイティブ関数を登録する。 */
        fun recorder(cls: McvmClass, signature: String, body: (Mcvm) -> Unit = {}) =
            kit.native(signature, owner = cls) { vm ->
                log += "${cls.name}.$signature"
                body(vm as Mcvm)
            }

        /** [cls] に、実行されると `<クラス名>.<clinit>` を記録するネイティブのクラス初期化子を登録する。 */
        fun initializer(cls: McvmClass) = cls.createNativeClassInitializer().apply {
            setProcess { log += "${cls.name}.<clinit>" }
        }

        /** 2 つの Int を取り出して和を積む `add(I;I)I` を [cls] に登録する。 */
        fun adder(cls: McvmClass = kit.testClass) = recorder(cls, "add(I;I)I") { vm ->
            val b = vm.popInt()
            val a = vm.popInt()
            vm.pushInt(a + b)
        }
    }

    /** [e] が実行前の失敗（例外オブジェクトなし）で、メッセージに [parts] を含むことを確認する。 */
    private fun assertNoObject(e: McvmRuntimeException, vararg parts: String) {
        assertNull(e.exception)
        assertNull(e.exceptionClassName)
        val message = e.message
        for (part in parts) assertTrue(message != null && part in message, "'$part' not in '$message'")
    }

    // ---- クラス名とシグネチャの静的呼び出し（要件 18.2, 18.5, 21.2） ----

    @Test
    fun `invokeStatic with class name passes arguments and leaves the return value`() {
        val f = EntryFixture()
        f.adder()
        f.kit.confirm()
        f.vm.pushInt(2)
        f.vm.pushInt(3)
        f.vm.invokeStatic("test.Test", "add(I;I)I")
        assertEquals(listOf(5), f.kit.popInts())
        f.kit.assertDepths()
        assertEquals(listOf("test.Test.add(I;I)I"), f.log)
    }

    @Test
    fun `invokeStatic runs a bytecode function and returns through ret`() {
        val kit = BytecodeTestKit()
        kit.function("id(I;^test.Test)I;^test.Test") { append(McvmPrimitiveInstructions.RET) }
        kit.confirm()
        val obj = kit.testClass.newInstance()
        kit.vm.pushInt(7)
        kit.vm.pushObject(obj)
        kit.vm.invokeStatic("test.Test", "id(I;^test.Test)I;^test.Test")
        assertEquals(listOf(7), kit.popInts())
        assertEquals(listOf(obj), kit.popObjects())
        assertEquals(0, kit.vm.frameDepth)
        assertFalse(kit.vm.isExecuting)
    }

    @Test
    fun `invokeStatic with class name searches parent classes`() {
        val f = EntryFixture()
        val parent = f.vm.createClass("test.Parent")
        val child = f.vm.createClass("test.Child", parent)
        f.adder(parent)
        f.kit.confirm()
        f.vm.pushInt(4)
        f.vm.pushInt(5)
        f.vm.invokeStatic("test.Child", "add(I;I)I")
        assertEquals(listOf(9), f.kit.popInts())
        assertEquals(listOf("test.Parent.add(I;I)I"), f.log)
        assertSame(ClassInitState.INITIALIZED, child.initState)
    }

    @Test
    fun `invokeStatic initializes the specified class before running even if the function is inherited`() {
        val f = EntryFixture()
        val parent = f.vm.createClass("test.Parent")
        val child = f.vm.createClass("test.Child", parent)
        f.initializer(parent)
        f.initializer(child)
        f.recorder(parent, "f()")
        f.kit.confirm()
        assertSame(ClassInitState.NOT_INITIALIZED, child.initState)
        f.vm.invokeStatic("test.Child", "f()")
        f.vm.invokeStatic("test.Child", "f()")
        assertEquals(
            listOf("test.Parent.<clinit>", "test.Child.<clinit>", "test.Parent.f()", "test.Parent.f()"),
            f.log,
        )
        assertSame(ClassInitState.INITIALIZED, child.initState)
    }

    @Test
    fun `invokeStatic counts instructions of the initializer in the same outermost call`() {
        val kit = BytecodeTestKit()
        val a = kit.vm.createClass("test.A")
        a.createClassInitializer().apply { append(McvmPrimitiveInstructions.RET) }
        kit.function("f()", owner = a) { append(McvmPrimitiveInstructions.RET) }
        kit.confirm()
        kit.vm.instructionCount = 100
        kit.vm.invokeStatic("test.A", "f()")
        // 最も外側の判定は 1 回だけで、初期化子の ret と f の ret の 2 命令が合算される（要件 16.5）
        assertEquals(2, kit.vm.instructionCount)
    }

    @Test
    fun `invokeStatic with an unknown class reports method not found without running`() {
        val f = EntryFixture()
        f.adder()
        f.kit.confirm()
        f.vm.pushInt(1)
        f.vm.pushInt(2)
        val e = assertFailsWith<McvmRuntimeException> { f.vm.invokeStatic("test.Missing", "add(I;I)I") }
        f.kit.assertBuiltin(e, BuiltinExceptionKind.METHOD_NOT_FOUND, "test.Missing", "add(I;I)I")
        assertNull(e.originFunction)
        assertEquals(-1, e.originPc)
        assertEquals(listOf(1, 2), f.kit.popInts())
        assertTrue(f.log.isEmpty())
    }

    @Test
    fun `invokeStatic with an unknown function reports method not found without running`() {
        val f = EntryFixture()
        f.adder()
        f.kit.confirm()
        f.vm.pushInt(1)
        val e = assertFailsWith<McvmRuntimeException> { f.vm.invokeStatic("test.Test", "nope(I)") }
        f.kit.assertBuiltin(e, BuiltinExceptionKind.METHOD_NOT_FOUND, "test.Test", "nope(I)")
        assertEquals(listOf(1), f.kit.popInts())
        assertTrue(f.log.isEmpty())
    }

    @Test
    fun `invokeStatic with an invalid signature reports the definition error as the cause`() {
        val f = EntryFixture()
        f.adder()
        f.kit.confirm()
        f.vm.pushInt(1)
        val e = assertFailsWith<McvmRuntimeException> { f.vm.invokeStatic("test.Test", "bad(") }
        assertNoObject(e, "bad(")
        assertIs<McvmDefinitionException>(e.cause)
        assertEquals(listOf(1), f.kit.popInts())
        assertTrue(f.log.isEmpty())
    }

    @Test
    fun `invokeStatic rejects the reserved class initializer signature`() {
        val f = EntryFixture()
        f.initializer(f.kit.testClass)
        f.kit.confirm()
        val e = assertFailsWith<McvmRuntimeException> { f.vm.invokeStatic("test.Test", "<clinit>") }
        assertIs<McvmDefinitionException>(e.cause)
        assertTrue(f.log.isEmpty())
        assertSame(ClassInitState.NOT_INITIALIZED, f.kit.testClass.initState)
    }

    // ---- シグネチャのみの静的呼び出し（要件 18.3） ----

    @Test
    fun `invokeStatic with only a signature runs the single declaring class`() {
        val f = EntryFixture()
        val other = f.vm.createClass("test.Other")
        f.adder(other)
        f.vm.createClass("test.Sub", other)
        f.kit.confirm()
        f.vm.pushInt(10)
        f.vm.pushInt(20)
        f.vm.invokeStatic("add(I;I)I")
        assertEquals(listOf(30), f.kit.popInts())
        assertEquals(listOf("test.Other.add(I;I)I"), f.log)
    }

    @Test
    fun `invokeStatic with only a signature reports method not found when no class declares it`() {
        val f = EntryFixture()
        f.adder()
        f.kit.confirm()
        f.vm.pushInt(1)
        val e = assertFailsWith<McvmRuntimeException> { f.vm.invokeStatic("missing(I)") }
        f.kit.assertBuiltin(e, BuiltinExceptionKind.METHOD_NOT_FOUND, "missing(I)")
        assertEquals(listOf(1), f.kit.popInts())
        assertTrue(f.log.isEmpty())
    }

    @Test
    fun `invokeStatic with only a signature reports an ambiguous entry point without running`() {
        val f = EntryFixture()
        val other = f.vm.createClass("test.Other")
        f.initializer(other)
        f.adder()
        f.adder(other)
        f.kit.confirm()
        f.vm.pushInt(1)
        f.vm.pushInt(2)
        val e = assertFailsWith<McvmRuntimeException> { f.vm.invokeStatic("add(I;I)I") }
        assertNoObject(e, "ambiguous entry point", "add(I;I)I", "test.Test", "test.Other")
        assertEquals(listOf(1, 2), f.kit.popInts())
        assertTrue(f.log.isEmpty())
        assertSame(ClassInitState.NOT_INITIALIZED, other.initState)
    }

    @Test
    fun `invokeStatic with only a signature reports an invalid signature`() {
        val f = EntryFixture()
        f.kit.confirm()
        val e = assertFailsWith<McvmRuntimeException> { f.vm.invokeStatic("bad name()") }
        assertNoObject(e, "bad name()")
        assertIs<McvmDefinitionException>(e.cause)
    }

    // ---- クラスとシグネチャの静的呼び出し（要件 18.2, 18.9） ----

    @Test
    fun `invokeStatic with a class object runs the resolved function`() {
        val f = EntryFixture()
        val parent = f.vm.createClass("test.Parent")
        val child = f.vm.createClass("test.Child", parent)
        f.adder(parent)
        f.kit.confirm()
        f.vm.pushInt(6)
        f.vm.pushInt(7)
        f.vm.invokeStatic(child, f.vm.signature("add(I;I)I"))
        assertEquals(listOf(13), f.kit.popInts())
        assertSame(ClassInitState.INITIALIZED, child.initState)
    }

    @Test
    fun `invokeStatic with a class object reports method not found without running`() {
        val f = EntryFixture()
        f.adder()
        f.kit.confirm()
        f.vm.pushInt(1)
        val e = assertFailsWith<McvmRuntimeException> {
            f.vm.invokeStatic(f.kit.testClass, f.vm.signature("other(I)"))
        }
        f.kit.assertBuiltin(e, BuiltinExceptionKind.METHOD_NOT_FOUND, "other(I)")
        assertEquals(listOf(1), f.kit.popInts())
    }

    @Test
    fun `static entry of a constructor uses one receiver`() {
        val f = EntryFixture()
        f.recorder(f.kit.testClass, "(I)") { vm ->
            val value = vm.popInt()
            val self = vm.popObject()
            if (self != null) self[0] = value
        }
        f.kit.confirm()
        val obj = f.kit.testClass.newInstance()
        f.vm.pushObject(obj)
        f.vm.pushInt(42)
        f.vm.invokeStatic("test.Test", "(I)")
        assertEquals(42, obj.getInt(0))
        f.kit.assertDepths()
    }

    @Test
    fun `uncaught exception from a static constructor entry removes the receiver too`() {
        val kit = BytecodeTestKit()
        kit.function("(I)") { append(0xFF) }
        kit.confirm()
        val below = kit.testClass.newInstance()
        kit.vm.pushObject(below)
        kit.vm.pushObject(kit.testClass.newInstance())
        kit.vm.pushInt(1)
        assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic(kit.testClass, kit.vm.signature("(I)")) }
        assertEquals(listOf(below), kit.popObjects())
        kit.assertDepths()
    }

    @Test
    fun `uncaught exception from a static entry removes only the arguments`() {
        val kit = BytecodeTestKit()
        kit.function("f(I;^test.Test)") { append(0xFF) }
        kit.confirm()
        val below = kit.testClass.newInstance()
        kit.vm.pushObject(below)
        kit.vm.pushObject(null)
        kit.vm.pushInt(1)
        val e = assertFailsWith<McvmRuntimeException> { kit.vm.invokeStatic("f(I;^test.Test)") }
        kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE)
        assertEquals(listOf(below), kit.popObjects())
        kit.assertDepths()
        assertEquals(0, kit.vm.frameDepth)
        assertEquals(0, kit.vm.activationDepth)
    }

    // ---- メソッド呼び出し（要件 18.4, 18.9） ----

    @Test
    fun `invokeMethod resolves from the runtime class of the receiver`() {
        val f = EntryFixture()
        val parent = f.vm.createClass("test.Parent")
        val child = f.vm.createClass("test.Child", parent)
        f.recorder(parent, "m(I)I") { vm -> vm.pushInt(vm.popInt() + 1); vm.popObject() }
        f.recorder(child, "m(I)I") { vm -> vm.pushInt(vm.popInt() * 10); vm.popObject() }
        f.kit.confirm()
        val receiver = child.newInstance()
        f.vm.pushObject(receiver)
        f.vm.pushInt(3)
        f.vm.invokeMethod("m(I)I")
        assertEquals(listOf(30), f.kit.popInts())
        assertEquals(listOf("test.Child.m(I)I"), f.log)
        f.kit.assertDepths()
    }

    @Test
    fun `invokeMethod finds the receiver below the object arguments`() {
        val f = EntryFixture()
        val seen = ArrayList<McvmObject?>()
        f.recorder(f.kit.testClass, "m(^test.Test;^test.Test)") { vm ->
            seen += vm.popObject()
            seen += vm.popObject()
            seen += vm.popObject()
        }
        f.kit.confirm()
        val receiver = f.kit.testClass.newInstance()
        val a = f.kit.testClass.newInstance()
        f.vm.pushObject(receiver)
        f.vm.pushObject(a)
        f.vm.pushObject(null)
        f.vm.invokeMethod(f.vm.signature("m(^test.Test;^test.Test)"))
        assertEquals(listOf(null, a, receiver), seen)
        f.kit.assertDepths()
    }

    @Test
    fun `invokeMethod with a null receiver reports null pointer without running`() {
        val f = EntryFixture()
        f.recorder(f.kit.testClass, "m()")
        f.kit.confirm()
        f.vm.pushObject(null)
        val e = assertFailsWith<McvmRuntimeException> { f.vm.invokeMethod("m()") }
        f.kit.assertBuiltin(e, BuiltinExceptionKind.NULL_POINTER, "m()")
        assertEquals(listOf<McvmObject?>(null), f.kit.popObjects())
        assertTrue(f.log.isEmpty())
    }

    @Test
    fun `invokeMethod without enough objects reports invalid code without changing stacks`() {
        val f = EntryFixture()
        f.recorder(f.kit.testClass, "m(^test.Test)")
        f.kit.confirm()
        val only = f.kit.testClass.newInstance()
        f.vm.pushObject(only)
        f.vm.pushInt(9)
        val e = assertFailsWith<McvmRuntimeException> { f.vm.invokeMethod("m(^test.Test)") }
        f.kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE)
        f.kit.assertDepths(int = 1, obj = 1)
        assertEquals(listOf(only), f.kit.popObjects())
        assertTrue(f.log.isEmpty())
    }

    @Test
    fun `invokeMethod reports method not found and invalid signature without running`() {
        val f = EntryFixture()
        f.recorder(f.kit.testClass, "m()")
        f.kit.confirm()
        val receiver = f.kit.testClass.newInstance()
        f.vm.pushObject(receiver)
        val missing = assertFailsWith<McvmRuntimeException> { f.vm.invokeMethod("other()") }
        f.kit.assertBuiltin(missing, BuiltinExceptionKind.METHOD_NOT_FOUND, "test.Test", "other()")
        val invalid = assertFailsWith<McvmRuntimeException> { f.vm.invokeMethod("m(") }
        assertNoObject(invalid, "m(")
        assertIs<McvmDefinitionException>(invalid.cause)
        assertEquals(listOf(receiver), f.kit.popObjects())
        assertTrue(f.log.isEmpty())
    }

    @Test
    fun `uncaught exception from invokeMethod removes the receiver too`() {
        val kit = BytecodeTestKit()
        kit.function("m(I;^test.Test)") { append(0xFF) }
        kit.confirm()
        for (call in listOf<(Mcvm) -> Unit>(
            { it.invokeMethod("m(I;^test.Test)") },
            { it.invokeMethod(it.signature("m(I;^test.Test)")) },
        )) {
            val below = kit.testClass.newInstance()
            kit.vm.pushObject(below)
            kit.vm.pushObject(kit.testClass.newInstance())
            kit.vm.pushObject(kit.testClass.newInstance())
            kit.vm.pushInt(1)
            val e = assertFailsWith<McvmRuntimeException> { call(kit.vm) }
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE)
            assertEquals(listOf(below), kit.popObjects())
            kit.assertDepths()
            assertEquals(0, kit.vm.frameDepth)
        }
    }

    @Test
    fun `invokeMethod initializes the owner class of the resolved function`() {
        val f = EntryFixture()
        f.initializer(f.kit.testClass)
        f.recorder(f.kit.testClass, "m()") { vm -> vm.popObject() }
        f.kit.confirm()
        f.vm.pushObject(f.kit.testClass.newInstance())
        f.vm.invokeMethod("m()")
        assertEquals(listOf("test.Test.<clinit>", "test.Test.m()"), f.log)
    }

    @Test
    fun `invokeMethod with a non instance receiver reports invalid code without running`() {
        val f = EntryFixture()
        f.recorder(f.kit.testClass, "m()")
        f.kit.confirm()
        val foreign = object : McvmObject() {}
        f.vm.pushInt(7)
        f.vm.pushObject(foreign)
        val e = assertFailsWith<McvmRuntimeException> { f.vm.invokeMethod("m()") }
        // 上流の FOREIGN_OBJECT は不正コードになり、実行前の失敗なのでスタックは変わらない（要件 15.3, 17.6）
        f.kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "FOREIGN_OBJECT")
        assertNull(e.originFunction)
        assertEquals(-1, e.originPc)
        assertEquals(listOf<McvmObject?>(foreign), f.kit.popObjects())
        assertEquals(listOf(7), f.kit.popInts())
        assertTrue(f.log.isEmpty())
        assertEquals(0, f.vm.activationDepth)
    }

    // ---- 静的な入口での初期化子の失敗（要件 17.3, 21.2, 21.3, 21.7, 21.8） ----

    @Test
    fun `invokeStatic of an inherited function fails both classes when the parent initializer fails`() {
        val f = EntryFixture()
        val parent = f.vm.createClass("test.Parent")
        val child = f.vm.createClass("test.Child", parent)
        var parentRuns = 0
        parent.createNativeClassInitializer().setProcess {
            parentRuns++
            throw IllegalArgumentException("bad parent")
        }
        f.initializer(child)
        f.adder(parent)
        f.kit.confirm()

        f.vm.pushInt(9) // 呼び出しの引数より下の値は残る
        f.vm.pushInt(4)
        f.vm.pushInt(5)
        val e = assertFailsWith<McvmRuntimeException> { f.vm.invokeStatic("test.Child", "add(I;I)I") }
        f.kit.assertBuiltin(
            e, BuiltinExceptionKind.CLASS_INIT,
            "test.Child initialization failed", "test.Parent initialization failed", "bad parent",
        )
        // Kotlin からの入口がきっかけなので発生位置は不明（null / -1）
        assertNull(e.originFunction)
        assertEquals(-1, e.originPc)
        assertSame(ClassInitState.FAILED, parent.initState)
        assertSame(ClassInitState.FAILED, child.initState)
        assertEquals(emptyList(), f.log) // 子の初期化子も関数も実行されない
        assertEquals(listOf(9), f.kit.popInts())
        f.kit.assertDepths()
        assertEquals(0, f.vm.frameDepth)
        assertEquals(0, f.vm.activationDepth)

        // 以後の呼び出しも初期化子を再実行せずに同じ内容のクラス初期化失敗になる（要件 21.8）
        f.vm.pushInt(1)
        f.vm.pushInt(2)
        val again = assertFailsWith<McvmRuntimeException> { f.vm.invokeStatic("test.Child", "add(I;I)I") }
        f.kit.assertBuiltin(again, BuiltinExceptionKind.CLASS_INIT, "test.Child initialization failed", "bad parent")
        assertEquals(e.exceptionMessage, again.exceptionMessage)
        f.vm.pushInt(3)
        f.vm.pushInt(4)
        val parentAgain = assertFailsWith<McvmRuntimeException> { f.vm.invokeStatic("test.Parent", "add(I;I)I") }
        f.kit.assertBuiltin(parentAgain, BuiltinExceptionKind.CLASS_INIT, "test.Parent initialization failed", "bad parent")
        assertEquals(1, parentRuns)
        assertEquals(emptyList(), f.log)
        f.kit.assertDepths()
        assertEquals(0, f.vm.frameDepth)
    }

    // ---- 確定前の拒否（要件 18.8） ----

    /** 確定前のすべての入口が状態異常の例外になり、何も実行・変更しないことを確認する。 */
    private fun assertAllEntriesRejected(f: EntryFixture, executor: RecordingCommandExecutor) {
        val vm = f.vm
        val cls = f.kit.testClass
        val receiver = cls.newInstance()
        val fn = cls.findDeclared(vm.signature("add(I;I)I"))
        val entries: List<Pair<String, () -> Unit>> = listOf(
            "invokeStatic(name, sig)" to { vm.invokeStatic("test.Test", "add(I;I)I") },
            "invokeStatic(name, invalid)" to { vm.invokeStatic("test.Missing", "bad(") },
            "invokeStatic(sig)" to { vm.invokeStatic("add(I;I)I") },
            "invokeStatic(cls, sig)" to { vm.invokeStatic(cls, vm.signature("add(I;I)I")) },
            "invokeMethod(String)" to { vm.invokeMethod("m()") },
            "invokeMethod(MethodSignature)" to { vm.invokeMethod(vm.signature("m()")) },
            "run" to { vm.run("say hi") },
            "McvmModel.invoke" to { if (fn != null) vm.invoke(fn) },
            "McvmClass.invoke" to { cls("add(I;I)I") },
            "McvmObject.invoke" to { receiver("m()") },
        )
        assertTrue(fn != null)
        vm.instructionCount = 7
        vm.pushObject(receiver)
        vm.pushInt(1)
        vm.pushInt(2)
        val before = vm.depths()
        for ((name, entry) in entries) {
            // IllegalStateException は McvmRuntimeException の上位型でないため、VM 外への例外ではないことも確かめられる
            assertFailsWith<IllegalStateException>(name) { entry() }
            assertEquals(before, vm.depths(), name)
            assertEquals(7, vm.instructionCount, name)
            assertSame(ClassInitState.NOT_INITIALIZED, cls.initState, name)
            assertEquals(0, vm.activationDepth, name)
            assertEquals(0, vm.frameDepth, name)
        }
        assertTrue(f.log.isEmpty(), "executed: ${f.log}")
        assertTrue(executor.commands.isEmpty())
        assertEquals(listOf(2, 1), listOf(vm.popInt(), vm.popInt()))
        assertSame(receiver, vm.popObject())
    }

    @Test
    fun `every entry before confirmation is rejected without running or changing anything`() {
        val f = EntryFixture()
        f.initializer(f.kit.testClass)
        f.adder()
        f.recorder(f.kit.testClass, "m()")
        val executor = RecordingCommandExecutor(1)
        f.vm.commandExecutor = executor
        assertAllEntriesRejected(f, executor)
        assertFalse(f.vm.isConfirmed)
    }

    @Test
    fun `every entry after a failed confirmation is rejected without running or changing anything`() {
        val f = EntryFixture()
        f.initializer(f.kit.testClass)
        f.adder()
        f.recorder(f.kit.testClass, "m()")
        f.kit.testClass.createNativeFun("broken()")
        assertFailsWith<McvmDefinitionException> { f.kit.confirm() }
        assertFalse(f.vm.isConfirmed)
        val executor = RecordingCommandExecutor(1)
        f.vm.commandExecutor = executor
        assertAllEntriesRejected(f, executor)
    }

    // ---- 確定後の設定と実行時の状態（要件 18.11） ----

    @Test
    fun `runtime state stays changeable after confirmation and initializers run on first use`() {
        val f = EntryFixture()
        val cls = f.kit.testClass
        f.initializer(cls)
        f.recorder(cls, "read()I") { vm -> vm.pushInt(cls.getInt(1)) }
        f.kit.confirm()
        // 確定の時点では初期化子を実行しない
        assertTrue(f.log.isEmpty())
        assertSame(ClassInitState.NOT_INITIALIZED, cls.initState)
        val executor = RecordingCommandExecutor(3)
        val clock = FixedTickClock(9L)
        f.vm.commandExecutor = executor
        f.vm.tickClock = clock
        assertSame(executor, f.vm.commandExecutor)
        assertSame(clock, f.vm.tickClock)
        cls[1] = 55
        assertEquals(55, cls.getInt(1))
        val obj = cls.newInstance()
        obj[2] = 8
        assertEquals(8, obj.getInt(2))
        f.vm.invokeStatic("test.Test", "read()I")
        assertEquals(listOf(55), f.kit.popInts())
        assertEquals(listOf("test.Test.<clinit>", "test.Test.read()I"), f.log)
        assertEquals(3, f.vm.run("say hi"))
        assertEquals(listOf("say hi"), executor.commands)
        f.vm.instructionCount = 5
        f.vm.resetInstructionCount()
        assertEquals(0, f.vm.instructionCount)
        f.vm.commandExecutor = null
        f.vm.tickClock = null
        assertNull(f.vm.commandExecutor)
        assertNull(f.vm.tickClock)
    }

    // ---- 同期的な完了（要件 18.7） ----

    @Test
    fun `entries complete synchronously on the calling thread`() {
        val f = EntryFixture()
        val threads = ArrayList<Thread>()
        val executing = ArrayList<Boolean>()
        f.recorder(f.kit.testClass, "s()") { vm ->
            threads += Thread.currentThread()
            executing += vm.isExecuting
        }
        f.recorder(f.kit.testClass, "m()") { vm ->
            threads += Thread.currentThread()
            executing += vm.isExecuting
            vm.popObject()
        }
        f.kit.confirm()
        f.vm.invokeStatic("test.Test", "s()")
        assertFalse(f.vm.isExecuting)
        f.vm.invokeStatic("s()")
        f.vm.invokeStatic(f.kit.testClass, f.vm.signature("s()"))
        f.vm.pushObject(f.kit.testClass.newInstance())
        f.vm.invokeMethod("m()")
        assertEquals(4, f.log.size)
        assertEquals(List(4) { Thread.currentThread() }, threads)
        assertEquals(List(4) { true }, executing)
        assertFalse(f.vm.isExecuting)
        assertEquals(0, f.vm.activationDepth)
        f.kit.assertDepths()
        assertEquals(0, f.vm.stackDepth(StackType.OBJECT))
    }
}
