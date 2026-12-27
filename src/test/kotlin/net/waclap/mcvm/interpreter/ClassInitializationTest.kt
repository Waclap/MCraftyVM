// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.model.ClassInitState
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.getObject
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * クラス初期化子の遅延実行（要件 18.11, 21.1–21.9）。
 */
class ClassInitializationTest {
    private val kit = BytecodeTestKit()
    private val vm = kit.vm

    /** 実行された処理の記録（実行順）。 */
    private val log = ArrayList<String>()

    /** 呼び出し命令 [op] とオペランド（可変長インデックス）を書き込む。 */
    private fun FrameImage.call(op: Int, vararg indices: Int) {
        append(op)
        indices.forEach(::appendIndex)
    }

    /** クラス [className] の静的関数 [signature] を `fun` で呼ぶ命令を書き込む。 */
    private fun FrameImage.funOf(className: String, signature: String) =
        call(I.FUN, addClassPool("^$className"), addSignaturePool(signature))

    /** [cls] に、呼ばれると [entry] を記録するネイティブの静的関数 `f()` を登録する。 */
    private fun recorder(cls: McvmClass, entry: String = "${cls.name}.f") = kit.native("f()", owner = cls) { log += entry }

    /** [cls] に、実行されると `<クラス名>.<clinit>` を記録するネイティブのクラス初期化子を登録する。 */
    private fun nativeInitializer(cls: McvmClass, process: () -> Unit = {}) =
        cls.createNativeClassInitializer().apply {
            setProcess {
                log += "${cls.name}.<clinit>"
                process()
            }
        }

    // ---- 初回だけの実行（要件 21.1, 21.3, 21.5） ----

    @Test
    fun `fun runs the class initializer only on the first use`() {
        val a = vm.createClass("test.A")
        nativeInitializer(a)
        recorder(a)
        kit.function {
            funOf("test.A", "f()")
            funOf("test.A", "f()")
            append(I.RET)
        }
        kit.run()
        kit.run()
        assertEquals(listOf("test.A.<clinit>", "test.A.f", "test.A.f", "test.A.f", "test.A.f"), log)
        assertSame(ClassInitState.INITIALIZED, a.initState)
        kit.assertDepths()
    }

    @Test
    fun `init runs the class initializer before the constructor`() {
        val a = vm.createClass("test.A")
        nativeInitializer(a)
        kit.native("()", owner = a) { m ->
            m.popObject()
            log += "test.A.()"
        }
        kit.function {
            call(I.INIT, addClassPool("^test.A"), addSignaturePool("()"))
            call(I.INIT, addClassPool("^test.A"), addSignaturePool("()"))
            append(I.DROP_O, I.DROP_O, I.RET)
        }
        kit.run()
        assertEquals(listOf("test.A.<clinit>", "test.A.()", "test.A.()"), log)
        assertSame(ClassInitState.INITIALIZED, a.initState)
        kit.assertDepths()
    }

    @Test
    fun `a normal class initializer runs in a nested activation and its calls work`() {
        val a = vm.createClass("test.A")
        recorder(a)
        a.createClassInitializer().apply {
            funOf("test.A", "f()")
            append(I.PUSH_1, 5, I.DROP_I, I.RET)
        }
        kit.function {
            append(I.PUSH_1, 1)
            funOf("test.A", "f()")
            append(I.PUSH_1, 2, I.RET)
        }
        kit.run()
        // 初期化子の中の f()（初期化中の再参照）と、test() の f() の 2 回
        assertEquals(listOf("test.A.f", "test.A.f"), log)
        assertEquals(listOf(1, 2), kit.popInts())
        assertSame(ClassInitState.INITIALIZED, a.initState)
        assertEquals(0, vm.frameDepth)
    }

    @Test
    fun `instructions of the initializer are counted in the same total without a second tick reset`() {
        val a = vm.createClass("test.A")
        a.createClassInitializer().apply { append(I.RET) }
        kit.native("f()", owner = a) { }
        kit.function {
            funOf("test.A", "f()")
            append(I.RET)
        }
        kit.run()
        // test の fun・ret と初期化子の ret の 3 命令
        assertEquals(3, vm.instructionCount)
    }

    @Test
    fun `a class without an initializer becomes initialized together with its parents`() {
        val parent = vm.createClass("test.Parent")
        val child = vm.createClass("test.Child", parent = parent)
        recorder(child)
        kit.function {
            funOf("test.Child", "f()")
            append(I.RET)
        }
        kit.run()
        assertSame(ClassInitState.INITIALIZED, parent.initState)
        assertSame(ClassInitState.INITIALIZED, child.initState)
    }

    // ---- 親が先（要件 21.3） ----

    @Test
    fun `the parent is initialized before the child is marked in progress`() {
        val parent = vm.createClass("test.Parent")
        val child = vm.createClass("test.Child", parent = parent)
        val states = ArrayList<ClassInitState>()
        nativeInitializer(parent) { states += parent.initState; states += child.initState }
        nativeInitializer(child) { states += parent.initState; states += child.initState }
        recorder(child)
        kit.function {
            funOf("test.Child", "f()")
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf("test.Parent.<clinit>", "test.Child.<clinit>", "test.Child.f"), log)
        assertEquals(
            listOf(
                ClassInitState.IN_PROGRESS, ClassInitState.NOT_INITIALIZED,
                ClassInitState.INITIALIZED, ClassInitState.IN_PROGRESS,
            ),
            states,
        )
        assertSame(ClassInitState.INITIALIZED, child.initState)
    }

    // ---- 再帰的な参照（要件 21.4） ----

    @Test
    fun `a reference during initialization does not rerun the initializer`() {
        val a = vm.createClass("test.A")
        val states = ArrayList<ClassInitState>()
        kit.native("f()", owner = a) { states += a.initState }
        a.createClassInitializer().apply {
            funOf("test.A", "f()")
            call(I.INIT, addClassPool("^test.A"), addSignaturePool("()"))
            append(I.DROP_O, I.RET)
        }
        kit.native("()", owner = a) { m ->
            m.popObject()
            log += "test.A.()"
        }
        kit.function {
            funOf("test.A", "f()")
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(ClassInitState.IN_PROGRESS, ClassInitState.INITIALIZED), states)
        assertEquals(listOf("test.A.()"), log)
        kit.assertDepths()
    }

    @Test
    fun `passing the initializer itself to execute runs it once and never twice`() {
        val a = vm.createClass("test.A")
        val initializer = nativeInitializer(a) {
            // 初期化中に初期化子そのものの実行を求めても再実行しない（要件 21.4）
            vm.invoke(checkNotNull(a.initializer))
        }
        vm.confirm()
        vm.invoke(initializer)
        vm.invoke(initializer)
        assertEquals(listOf("test.A.<clinit>"), log)
        assertSame(ClassInitState.INITIALIZED, a.initState)
    }

    // ---- 活性化の開始時（要件 21.2） ----

    @Test
    fun `a call from kotlin initializes the owner class of the function and its parents`() {
        val parent = vm.createClass("test.Parent")
        val a = vm.createClass("test.A", parent = parent)
        nativeInitializer(parent)
        nativeInitializer(a)
        val f = recorder(a)
        vm.confirm()
        vm.invoke(f)
        a("f()")
        assertEquals(listOf("test.Parent.<clinit>", "test.A.<clinit>", "test.A.f", "test.A.f"), log)
    }

    // ---- method では確認しない（要件 21.6） ----

    @Test
    fun `method does not check the initialization state`() {
        val a = vm.createClass("test.A")
        nativeInitializer(a)
        kit.native("m()", owner = a) { m ->
            m.popObject()
            log += "test.A.m"
        }
        kit.function("test(^test.A)") {
            call(I.METHOD, addSignaturePool("m()"))
            append(I.RET)
        }
        kit.confirm()
        val obj = a.newInstance()
        kit.run("test(^test.A)") { obj(obj) }
        assertEquals(listOf("test.A.m"), log)
        assertSame(ClassInitState.NOT_INITIALIZED, a.initState)
    }

    // ---- 確定では実行しない（要件 18.11） ----

    @Test
    fun `confirm does not run the initializer and the first use after confirm does`() {
        val a = vm.createClass("test.A")
        nativeInitializer(a)
        recorder(a)
        kit.function {
            funOf("test.A", "f()")
            append(I.RET)
        }
        kit.confirm()
        assertEquals(emptyList(), log)
        assertSame(ClassInitState.NOT_INITIALIZED, a.initState)
        kit.run()
        assertEquals(listOf("test.A.<clinit>", "test.A.f"), log)
    }

    // ---- 失敗（要件 21.7, 21.8） ----

    /** [cls] に、組み込み例外の基底クラスのオブジェクトを [message] 付きで作って `throw` する通常の初期化子を登録する。 */
    private fun throwingInitializer(cls: McvmClass, message: String) = cls.createClassInitializer().apply {
        val text = addStringPool(message)
        append(I.STRING); appendIndex(text)
        call(I.INIT, addClassPool("^" + BuiltinExceptionKind.BASE.className), addSignaturePool("(T)"))
        append(I.THROW)
    }

    @Test
    fun `an uncaught exception from the initializer fails the class with a class init error at the trigger`() {
        val a = vm.createClass("test.A")
        throwingInitializer(a, "boom")
        recorder(a)
        val test = kit.function {
            append(I.PUSH_1, 3) // offset 0–1
            funOf("test.A", "f()") // offset 2
            append(I.RET)
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.CLASS_INIT, "test.A initialization failed", "mcvm.lang.Exception", "boom")
        val exception = assertNotNull(e.exception)
        val cause = assertNotNull(exception.getObject(1), "cause")
        assertSame(vm.builtins.base, cause.mcvmClass)
        assertEquals("boom", vm.builtins.messageOf(cause))
        assertSame(test, e.originFunction)
        assertEquals(2, e.originPc)
        assertSame(ClassInitState.FAILED, a.initState)
        assertEquals(emptyList(), log)
        kit.assertDepths()
        assertEquals(0, vm.frameDepth)
    }

    @Test
    fun `a later reference to a failed class throws the same class init error without rerunning`() {
        val a = vm.createClass("test.A")
        var runs = 0
        a.createNativeClassInitializer().setProcess {
            runs++
            throw IllegalArgumentException("bad")
        }
        recorder(a)
        kit.function {
            funOf("test.A", "f()")
            append(I.RET)
        }
        val first = kit.runFailing()
        val second = kit.runFailing()
        val third = assertFailsWith<McvmRuntimeException> { a("f()") }
        assertEquals(1, runs)
        for (e in listOf(first, second, third)) {
            kit.assertBuiltin(e, BuiltinExceptionKind.CLASS_INIT, "test.A initialization failed", "bad")
        }
        val cause = assertNotNull(assertNotNull(first.exception).getObject(1))
        assertSame(vm.builtins[BuiltinExceptionKind.NATIVE_ERROR], cause.mcvmClass)
        assertSame(cause, assertNotNull(second.exception).getObject(1))
        assertSame(cause, assertNotNull(third.exception).getObject(1))
        assertEquals(first.exceptionMessage, second.exceptionMessage)
        assertSame(ClassInitState.FAILED, a.initState)
        assertEquals(emptyList(), log)
        kit.assertDepths()
    }

    @Test
    fun `a parent failure fails the child with the parent error as the cause`() {
        val parent = vm.createClass("test.Parent")
        val child = vm.createClass("test.Child", parent = parent)
        throwingInitializer(parent, "parent boom")
        nativeInitializer(child)
        recorder(child)
        kit.function {
            funOf("test.Child", "f()")
            append(I.RET)
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.CLASS_INIT, "test.Child initialization failed", "test.Parent initialization failed")
        val cause = assertNotNull(assertNotNull(e.exception).getObject(1))
        assertSame(vm.builtins[BuiltinExceptionKind.CLASS_INIT], cause.mcvmClass)
        assertSame(ClassInitState.FAILED, parent.initState)
        assertSame(ClassInitState.FAILED, child.initState)
        assertEquals(emptyList(), log)
        kit.assertDepths()
    }

    @Test
    fun `a failure of the owner initialization at the start of an activation removes the arguments`() {
        val a = vm.createClass("test.A")
        a.createNativeClassInitializer().setProcess { throw IllegalStateException("owner boom") }
        kit.native("g(I;T)", owner = a) { log += "test.A.g" }
        vm.confirm()
        vm.pushInt(4)
        vm.pushString("x")
        val e = assertFailsWith<McvmRuntimeException> { a("g(I;T)") }
        kit.assertBuiltin(e, BuiltinExceptionKind.CLASS_INIT, "test.A initialization failed", "owner boom")
        assertSame(ClassInitState.FAILED, a.initState)
        assertEquals(emptyList(), log)
        kit.assertDepths()
    }

    // ---- 親の初期化子が子クラスを使う（要件 21.3, 21.8） ----

    @Test
    fun `a child used by its parent initializer is initialized only once when the child is used first`() {
        val parent = vm.createClass("test.Parent")
        val child = vm.createClass("test.Child", memberSize = 1, parent = parent)
        parent.createClassInitializer().apply {
            funOf("test.Child", "f()")
            append(I.RET)
        }
        nativeInitializer(child) { child[0] = 0 }
        kit.native("f()", owner = child) { child[0] = child.getInt(0) + 1 }
        kit.function {
            funOf("test.Child", "f()")
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf("test.Child.<clinit>"), log)
        // 親の初期化子の f() が変えた値が、初期値に戻らない
        assertEquals(2, child.getInt(0))
        assertSame(ClassInitState.INITIALIZED, parent.initState)
        assertSame(ClassInitState.INITIALIZED, child.initState)
        kit.assertDepths()
    }

    @Test
    fun `a child that failed in its parent initializer stays failed and is not rerun`() {
        val parent = vm.createClass("test.Parent")
        val child = vm.createClass("test.Child", parent = parent)
        var caught: McvmRuntimeException? = null
        nativeInitializer(parent) { caught = assertFailsWith<McvmRuntimeException> { child("f()") } }
        var runs = 0
        nativeInitializer(child) { if (++runs == 1) throw IllegalStateException("child boom") }
        recorder(child)
        val test = kit.function {
            append(I.PUSH_1, 3) // offset 0–1
            funOf("test.Child", "f()") // offset 2
            append(I.RET)
        }
        val e = kit.runFailing()
        assertEquals(listOf("test.Parent.<clinit>", "test.Child.<clinit>"), log)
        assertSame(ClassInitState.INITIALIZED, parent.initState)
        assertSame(ClassInitState.FAILED, child.initState)
        kit.assertBuiltin(e, BuiltinExceptionKind.CLASS_INIT, "test.Child initialization failed", "child boom")
        assertSameFailure(assertNotNull(caught), e)
        assertSame(test, e.originFunction)
        assertEquals(2, e.originPc)
        kit.assertDepths()
    }

    @Test
    fun `a grandchild used by the top initializer initializes each class only once`() {
        val parent = vm.createClass("test.Parent")
        val child = vm.createClass("test.Child", parent = parent)
        val grandchild = vm.createClass("test.Grandchild", parent = child)
        nativeInitializer(parent) { grandchild("f()") }
        nativeInitializer(child)
        nativeInitializer(grandchild)
        recorder(grandchild)
        kit.function {
            funOf("test.Grandchild", "f()")
            append(I.RET)
        }
        kit.run()
        assertEquals(
            listOf(
                "test.Parent.<clinit>", "test.Child.<clinit>", "test.Grandchild.<clinit>",
                "test.Grandchild.f", "test.Grandchild.f",
            ),
            log,
        )
        for (cls in listOf(parent, child, grandchild)) assertSame(ClassInitState.INITIALIZED, cls.initState, cls.name)
        kit.assertDepths()
    }

    @Test
    fun `the first failure of a child is kept when its parent fails later`() {
        val parent = vm.createClass("test.Parent")
        val child = vm.createClass("test.Child", parent = parent)
        var caught: McvmRuntimeException? = null
        nativeInitializer(parent) {
            caught = assertFailsWith<McvmRuntimeException> { child("f()") }
            throw IllegalStateException("parent boom")
        }
        nativeInitializer(child) { throw IllegalStateException("child boom") }
        recorder(child)
        recorder(parent)
        kit.function {
            funOf("test.Child", "f()")
            append(I.RET)
        }
        val first = kit.runFailing()
        val second = kit.runFailing()
        assertEquals(listOf("test.Parent.<clinit>", "test.Child.<clinit>"), log)
        kit.assertBuiltin(first, BuiltinExceptionKind.CLASS_INIT, "test.Child initialization failed", "child boom")
        assertSameFailure(assertNotNull(caught), first)
        assertSameFailure(first, second)
        val parentError = assertFailsWith<McvmRuntimeException> { parent("f()") }
        kit.assertBuiltin(parentError, BuiltinExceptionKind.CLASS_INIT, "test.Parent initialization failed", "parent boom")
        assertSame(ClassInitState.FAILED, parent.initState)
        assertSame(ClassInitState.FAILED, child.initState)
        kit.assertDepths()
    }

    /** [actual] が、[expected] と同じ内容（同じメッセージ・同じ原因のオブジェクト）のクラス初期化失敗であることを確認する。 */
    private fun assertSameFailure(expected: McvmRuntimeException, actual: McvmRuntimeException) {
        assertEquals(expected.exceptionMessage, actual.exceptionMessage)
        val cause = assertNotNull(assertNotNull(expected.exception).getObject(1), "cause")
        assertSame(cause, assertNotNull(actual.exception).getObject(1))
    }

    // ---- 打ち切り（要件 21.9） ----

    @Test
    fun `an instruction limit abort during initialization fails the class and propagates`() {
        val limited = BytecodeTestKit(Mcvm.create(maxInstruction = 100))
        val vm = limited.vm
        val parent = vm.createClass("test.Parent")
        val a = vm.createClass("test.A", parent = parent)
        parent.createClassInitializer().apply {
            val loop = createAnchor()
            placeAnchor(loop)
            append(I.JMP); appendIndex(loop)
        }
        limited.native("f()", owner = a) { log += "test.A.f" }
        limited.native("g()", owner = parent) { log += "test.Parent.g" }
        limited.function {
            append(I.PUSH_1, 1)
            funOf("test.A", "f()")
            append(I.RET)
        }
        assertFailsWith<McvmInstructionLimitException> { limited.run() }
        assertSame(ClassInitState.FAILED, parent.initState)
        assertSame(ClassInitState.FAILED, a.initState)
        limited.assertDepths()
        assertEquals(0, vm.frameDepth)

        // 失敗状態のクラスの参照は、初期化子を再実行せずにクラス初期化失敗になる（要件 21.8）
        val countBefore = vm.instructionCount
        val e = limited.runFailing()
        limited.assertBuiltin(e, BuiltinExceptionKind.CLASS_INIT, "test.A initialization failed", "instruction limit")
        assertNull(assertNotNull(e.exception).getObject(1), "an abort has no cause object")
        val parentError = assertFailsWith<McvmRuntimeException> { parent("g()") }
        limited.assertBuiltin(parentError, BuiltinExceptionKind.CLASS_INIT, "test.Parent initialization failed", "instruction limit")
        assertTrue(vm.instructionCount < 100, "the initializer did not loop again (before: $countBefore)")
        assertEquals(emptyList(), log)
        limited.assertDepths()
    }

    // ---- フェーズに合わない操作 ----

    @Test
    fun `a phase violation in an initializer keeps the public type name in the message`() {
        val a = vm.createClass("test.A")
        a.createNativeClassInitializer().setProcess { vm.createClass("test.Late") }
        kit.native("f()", owner = a) { log += "test.A.f" }
        vm.confirm()
        val e = assertFailsWith<McvmRuntimeException> { a("f()") }
        kit.assertBuiltin(
            e,
            BuiltinExceptionKind.CLASS_INIT,
            "java.lang.IllegalStateException: MCrafty VM is already confirmed: createClass(test.Late) is not allowed",
        )
        assertSame(ClassInitState.FAILED, a.initState)
        assertEquals(emptyList(), log)
        kit.assertDepths()
    }
}
