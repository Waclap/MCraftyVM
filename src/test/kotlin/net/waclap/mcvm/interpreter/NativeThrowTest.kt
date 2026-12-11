// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.McvmModelException
import net.waclap.mcvm.model.TestModel
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.model.set
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 発生位置が未記録の例外 [NativeThrow] と、それを呼び出し境界で例外オブジェクトに戻す規則
 * （vm-native-throw 要件 1.4, 4.1, 4.5, 4.7, 6.3, 6.4, 7.1）と、送出 API（要件 1.1–1.3, 2.1–2.3, 5.4, 6.1, 6.2, 7.2, 8.3）。
 */
class NativeThrowTest {
    private val vm = Mcvm.create()
    private val target = vm.createClass("a.B")
    private val method = target.createNativeFun("fun(I)")
    private val other = target.createNativeFun("other()")

    init {
        method.setProcess { }
        other.setProcess { }
    }

    private fun kindOf(obj: McvmObject): BuiltinExceptionKind? =
        BuiltinExceptionKind.entries.firstOrNull { vm.builtins[it] === obj.mcvmClass }

    @Test
    fun `native throw of the same vm returns the same object at the given position`() {
        vm.confirm()
        val obj = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "m")
        assertSame(obj, vm.toVmException(NativeThrow(vm, obj), method, 7))
        assertSame(method, vm.originFunction)
        assertEquals(7, vm.originPc)
    }

    @Test
    fun `native throw overwrites a stale position`() {
        vm.confirm()
        val obj = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "m")
        // 直前に別の場所で例外を起こしておく（要件 4.5）
        vm.toVmException(IllegalStateException("earlier"), other, 3)
        assertSame(other, vm.originFunction)

        assertSame(obj, vm.toVmException(NativeThrow(vm, obj), method, 11))
        assertSame(method, vm.originFunction)
        assertEquals(11, vm.originPc)

        // 位置が不明なら null / -1 にする（古い位置を残さない）
        vm.toVmException(IllegalStateException("earlier"), other, 3)
        assertSame(obj, vm.toVmException(NativeThrow(vm, obj)))
        assertNull(vm.originFunction)
        assertEquals(-1, vm.originPc)
    }

    @Test
    fun `native throw from a native process is unwrapped at the call boundary`() {
        val throwing = target.createNativeFun("throwing()")
        var obj: McvmObject? = null
        throwing.setProcess { obj?.let { throw NativeThrow(vm, it) } }
        vm.confirm()
        val created = vm.builtins.create(BuiltinExceptionKind.BASE, "native")
        obj = created
        vm.toVmException(IllegalStateException("earlier"), other, 3)
        val thrown = assertFailsWith<VmThrow> { vm.callNativeTranslated(throwing, method, 5) }
        assertSame(created, thrown.exception)
        assertSame(method, vm.originFunction)
        assertEquals(5, vm.originPc)
    }

    @Test
    fun `native throw of another vm becomes native error`() {
        val foreignVm = Mcvm.create()
        foreignVm.confirm()
        vm.confirm()
        val foreignObject = foreignVm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "/ by zero")
        val translated = vm.toVmException(NativeThrow(foreignVm, foreignObject), method, 2)
        assertNotSame(foreignObject, translated)
        assertEquals(BuiltinExceptionKind.NATIVE_ERROR, kindOf(translated))
        val message = assertNotNull(vm.builtins.messageOf(translated))
        assertTrue("exception thrown by another VM" in message, message)
        assertSame(method, vm.originFunction)
        assertEquals(2, vm.originPc)
    }

    @Test
    fun `native throw from a command executor is not a command failure`() {
        vm.confirm()
        val obj = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "m")
        vm.toVmException(IllegalStateException("earlier"), other, 3)
        vm.commandExecutor = McvmCommandExecutor { throw NativeThrow(vm, obj) }
        val thrown = assertFailsWith<VmThrow> { vm.executeCommandTranslated("c", method, 9) }
        assertSame(obj, thrown.exception)
        assertSame(method, vm.originFunction)
        assertEquals(9, vm.originPc)
    }

    @Test
    fun `native throw of another vm from a command executor is a command failure`() {
        val foreignVm = Mcvm.create()
        foreignVm.confirm()
        vm.confirm()
        val foreignObject = foreignVm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "/ by zero")
        vm.commandExecutor = McvmCommandExecutor { throw NativeThrow(foreignVm, foreignObject) }
        val thrown = assertFailsWith<VmThrow> { vm.executeCommandTranslated("c", method, 9) }
        assertEquals(BuiltinExceptionKind.COMMAND, kindOf(thrown.exception))
    }

    @Test
    fun `native throw has no stack trace`() {
        vm.confirm()
        val obj = vm.builtins.create(BuiltinExceptionKind.BASE, "m")
        assertEquals(0, NativeThrow(vm, obj).stackTrace.size)
    }

    // ---- 送出 API: 例外オブジェクトを指定する形と、組み込み例外の種類を指定する形（要件 1.1–1.3, 2.1–2.3, 5.2, 5.4, 6.1, 6.2, 7.2, 8.3） ----

    /** ネイティブ関数 `thrower()` と、それを例外テーブルの範囲内で呼ぶ `catcher()` を持つ組み立て。 */
    private class ThrowFixture {
        val kit = BytecodeTestKit()
        val vm get() = kit.vm

        /** `thrower()` の処理。テストごとに差し替える。 */
        var process: (McvmModel) -> Unit = { }

        init {
            kit.native("thrower()") { process(it) }
            kit.function("catcher()") { catching("thrower()") }
        }

        /** `catcher()` を実行し、ハンドラーが受け取った例外オブジェクトを返す。 */
        fun runCaught(): McvmObject? {
            kit.run("catcher()")
            val caught = kit.popObjects()
            assertEquals(1, caught.size, "handler should receive exactly one object")
            kit.assertDepths()
            return caught.single()
        }
    }

    @Test
    fun `object form is caught by the caller's exception table as the same object`() {
        val f = ThrowFixture()
        f.kit.confirm()
        val obj = f.vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "made by native")
        f.process = { it.throwException(obj) }
        val caught = f.runCaught()
        assertSame(obj, caught)
        assertEquals("made by native", f.vm.builtins.messageOf(obj))
    }

    @Test
    fun `object form throws an object that is not a descendant of the builtin base`() {
        val f = ThrowFixture()
        val payloadClass = f.vm.createClass("test.Payload")
        f.kit.confirm()
        val payload = payloadClass.newInstance()
        f.process = { it.throwException(payload) }
        val caught = assertNotNull(f.runCaught())
        assertSame(payload, caught)
        assertSame(payloadClass, caught.mcvmClass)
    }

    @Test
    fun `kind form creates the builtin exception of every kind with the message`() {
        val f = ThrowFixture()
        f.kit.confirm()
        for (kind in BuiltinExceptionKind.entries) {
            f.process = { it.throwException(kind, "message of $kind") }
            val caught = assertNotNull(f.runCaught(), "$kind")
            assertSame(f.vm.builtins[kind], caught.mcvmClass, "$kind")
            assertEquals("message of $kind", f.vm.builtins.messageOf(caught), "$kind")
        }
    }

    @Test
    fun `kind form without a message leaves the message null`() {
        val f = ThrowFixture()
        f.kit.confirm()
        for (kind in BuiltinExceptionKind.entries) {
            f.process = { it.throwException(kind) }
            val caught = assertNotNull(f.runCaught(), "$kind")
            assertSame(f.vm.builtins[kind], caught.mcvmClass, "$kind")
            assertNull(f.vm.builtins.messageOf(caught), "$kind")
        }
    }

    @Test
    fun `throwException can be used on the right side of an elvis operator`() {
        val f = ThrowFixture()
        f.kit.native("len(^test.Test)I") { vm ->
            val s = vm.popObject() ?: vm.throwException(BuiltinExceptionKind.NULL_POINTER, "s is null")
            vm.pushInt(s.hashCode())
        }
        f.kit.function("nullLen()") {
            catching("len(^test.Test)I") { append(I.NULL_O) }
        }
        f.kit.run("nullLen()")
        val caught = assertNotNull(f.kit.popObjects().single())
        f.kit.assertDepths()
        assertSame(f.vm.builtins[BuiltinExceptionKind.NULL_POINTER], caught.mcvmClass)
        assertEquals("s is null", f.vm.builtins.messageOf(caught))
    }

    @Test
    fun `throwException outside execution throws a runtime exception directly with an unknown origin`() {
        vm.confirm()
        val obj = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "direct")
        vm.toVmException(IllegalStateException("earlier"), other, 3) // 直前の発生位置を残しておく（要件 4.5）
        assertFalse(vm.isExecuting)

        val e = assertFailsWith<McvmRuntimeException> { vm.throwException(obj) }
        assertSame(obj, e.exception)
        assertEquals(BuiltinExceptionKind.ARITHMETIC.className, e.exceptionClassName)
        assertEquals("direct", e.exceptionMessage)
        assertNull(e.originFunction)
        assertEquals(-1, e.originPc)
        assertSame(vm, e.vm)
        assertTrue(e.stackTrace.isNotEmpty())

        val byKind = assertFailsWith<McvmRuntimeException> { vm.throwException(BuiltinExceptionKind.BASE) }
        assertSame(vm.builtins.base, assertNotNull(byKind.exception).mcvmClass)
        assertNull(byKind.exceptionMessage)
        assertNull(byKind.originFunction)
        assertEquals(-1, byKind.originPc)
        assertTrue(byKind.stackTrace.isNotEmpty())
        assertEquals(List(StackType.entries.size) { 0 }, vm.depths())
    }

    @Test
    fun `throwException on a class model only vm is rejected without changing the stacks`() {
        val model = TestModel()
        model.pushInt(1)
        model.pushString("kept")
        val obj = vm.createClass("a.Payload").newInstance()
        val before = StackType.entries.map(model::stackDepth)

        val byObject = assertFailsWith<IllegalArgumentException> { model.throwException(obj) }
        val byKind = assertFailsWith<IllegalArgumentException> {
            model.throwException(BuiltinExceptionKind.ARITHMETIC, "m")
        }
        for (e in listOf(byObject, byKind)) {
            val message = assertNotNull(e.message)
            assertTrue("MCrafty VM" in message, message)
            assertTrue(e.stackTrace.isNotEmpty())
        }
        assertEquals(before, StackType.entries.map(model::stackDepth))
    }

    @Test
    fun `object form rejects an object of another vm without changing the stacks`() {
        val foreignVm = Mcvm.create()
        foreignVm.confirm()
        vm.confirm()
        val foreignObject = foreignVm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "/ by zero")
        vm.pushInt(1)
        vm.pushObject(null)
        val before = vm.depths()

        val e = assertFailsWith<IllegalArgumentException> { vm.throwException(foreignObject) }
        val message = assertNotNull(e.message)
        assertTrue("another VM" in message, message)
        assertTrue(BuiltinExceptionKind.ARITHMETIC.className in message, message)
        assertTrue(e.stackTrace.isNotEmpty())
        assertEquals(before, vm.depths())
    }

    // ---- 送出 API: 例外クラスを指定する形（要件 3.1–3.4, 3.6, 5.5） ----

    /** [createExceptionClass] で登録したコンストラクターが実行された回数。 */
    private var constructed = 0

    /** 基底クラスの子として [name] のクラスを作り、[signatures] のネイティブのコンストラクターを登録する。 */
    private fun Mcvm.createExceptionClass(name: String, vararg signatures: String): McvmClass {
        val cls = createClass(name, parent = builtins.base)
        for (signature in signatures) {
            when (signature) {
                "()" -> cls.createNativeFun("()").setProcess {
                    constructed++
                    it.popObject()
                }
                "(T)" -> cls.createNativeFun("(T)").setProcess {
                    constructed++
                    val message = it.popString()
                    val receiver = assertNotNull(it.popObject())
                    receiver[0] = message
                }
            }
        }
        return cls
    }

    @Test
    fun `class form creates the exception with the message constructor and is caught by the caller`() {
        val f = ThrowFixture()
        val custom = f.vm.createExceptionClass("lang.MyError", "()", "(T)")
        f.kit.confirm()
        f.process = { it.throwException(custom, "custom message") }
        val caught = assertNotNull(f.runCaught())
        assertSame(custom, caught.mcvmClass)
        assertEquals("custom message", f.vm.builtins.messageOf(caught))
    }

    @Test
    fun `class form without a message uses the no message constructor`() {
        val f = ThrowFixture()
        // `(T)` を持たないクラスでも、メッセージを省略すれば `()` で作れる
        val custom = f.vm.createExceptionClass("lang.MyError", "()")
        f.kit.confirm()
        f.process = { it.throwException(custom) }
        val caught = assertNotNull(f.runCaught())
        assertSame(custom, caught.mcvmClass)
        assertNull(f.vm.builtins.messageOf(caught))
    }

    @Test
    fun `class form outside execution throws a runtime exception directly`() {
        val custom = vm.createExceptionClass("lang.MyError", "(T)")
        vm.confirm()
        val e = assertFailsWith<McvmRuntimeException> { vm.throwException(custom, "direct") }
        assertSame(custom, assertNotNull(e.exception).mcvmClass)
        assertEquals("direct", e.exceptionMessage)
        assertNull(e.originFunction)
        assertEquals(-1, e.originPc)
        assertEquals(List(StackType.entries.size) { 0 }, vm.depths())
    }

    /** [block] が [T] で拒否され、スタックの深さが変わらないことを確かめて、その例外を返す。 */
    private inline fun <reified T : Throwable> assertRejected(block: () -> Unit): T {
        vm.pushInt(1)
        vm.pushString("kept")
        val before = vm.depths()
        val e = assertFailsWith<T> { block() }
        assertEquals(before, vm.depths())
        assertTrue(e.stackTrace.isNotEmpty())
        return e
    }

    @Test
    fun `class form rejects a class that is not a descendant of the builtin base`() {
        val plain = vm.createClass("lang.Plain")
        plain.createNativeFun("(T)").setProcess { error("must not be called") }
        vm.confirm()
        val e = assertRejected<IllegalArgumentException> { vm.throwException(plain, "m") }
        val message = assertNotNull(e.message)
        assertTrue("lang.Plain" in message, message)
    }

    @Test
    fun `class form rejects a class without the constructor and does not inherit it from the parent`() {
        val parent = vm.createExceptionClass("lang.MyError", "()", "(T)")
        val child = vm.createClass("lang.SubError", parent = parent)
        val onlyNoMessage = vm.createExceptionClass("lang.NoMessageOnly", "()")
        vm.confirm()
        val cases = listOf(
            Triple(child, "m", "(T)"),
            Triple(child, null, "()"),
            Triple(onlyNoMessage, "m", "(T)"),
        )
        for ((cls, msg, signature) in cases) {
            val e = assertRejected<IllegalArgumentException> { vm.throwException(cls, msg) }
            val message = assertNotNull(e.message)
            assertTrue(cls.name in message, message)
            assertTrue(signature in message, message)
            assertTrue(e.cause is McvmModelException, "${e.cause}")
        }
        assertEquals(0, constructed, "no constructor is executed")
    }

    @Test
    fun `class form rejects a class of another vm`() {
        val foreignVm = Mcvm.create()
        val foreignClass = foreignVm.createExceptionClass("lang.MyError", "()", "(T)")
        foreignVm.confirm()
        vm.confirm()
        val e = assertRejected<IllegalArgumentException> { vm.throwException(foreignClass, "m") }
        val message = assertNotNull(e.message)
        assertTrue("another VM" in message, message)
        assertTrue("lang.MyError" in message, message)
    }

    @Test
    fun `class form before confirm is rejected as an illegal state`() {
        val custom = vm.createExceptionClass("lang.MyError", "()", "(T)")
        val e = assertRejected<IllegalStateException> { vm.throwException(custom, "m") }
        val message = assertNotNull(e.message)
        assertTrue("throwException" in message, message)
    }
}

/** 例外テーブルの範囲内で [args] の命令に続けて `test.Test` の [signature] を `fun` で呼び、ハンドラーでは受け取った例外オブジェクトを残して戻る。 */
private fun FrameImage.catching(signature: String, args: FrameImage.() -> Unit = {}) {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    val entry = addExceptionHandler(start, end, handler)
    append(I.TRY)
    appendIndex(entry)
    placeAnchor(start)
    args()
    append(I.FUN)
    appendIndex(addClassPool("^test.Test"))
    appendIndex(addSignaturePool(signature))
    placeAnchor(end)
    append(I.RET)
    placeAnchor(handler)
    append(I.RET)
}
