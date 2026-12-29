// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.model.ClassInitState
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.getObject
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.model.set
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 送出 API の発生位置・伝達・入れ子の経路を、実際の呼び出しの組み合わせで確かめる統合テスト
 * （vm-native-throw 要件 1.4, 3.5, 4.2–4.7, 5.1–5.3, 6.3, 6.4）。
 */
class NativeThrowIntegrationTest {
    private val kit = BytecodeTestKit()
    private val vm = kit.vm

    /** 0 除算で失敗する関数 `divide()` を登録し、失敗する `idiv` の位置を返す。 */
    private fun installDivide(): Pair<FrameImage, Int> {
        var faultPc = -1
        val divide = kit.function("divide()") {
            append(I.PUSH_1, 1, I.PUSH_1, 0)
            faultPc = codeSize
            append(I.IDIV, I.RET)
        }
        return divide to faultPc
    }

    /** `test.Test` の [signature] を `fun` で呼ぶだけの関数 [name] を登録し、その関数と呼び出し命令の位置を返す。 */
    private fun installCaller(name: String, signature: String): Pair<FrameImage, Int> {
        var callPc = -1
        val caller = kit.function(name) {
            append(I.PUSH_1, 7) // 呼び出しの前に積んだ値（後始末で取り除かれる）
            callPc = codeSize
            callTest(signature)
            append(I.RET)
        }
        return caller to callPc
    }

    /** [e] の発生位置が [function] の [pc] であることを確かめる。 */
    private fun assertOrigin(function: McvmFunction?, pc: Int, e: McvmRuntimeException) {
        assertSame(function, e.originFunction, "originFunction")
        assertEquals(pc, e.originPc, "originPc")
    }

    /** 実行後にスタック・フレームが残っていないことを確かめる。 */
    private fun assertClean() {
        kit.assertDepths()
        assertEquals(0, vm.frameDepth)
        assertFalse(vm.isExecuting)
    }

    // ---- 発生位置と VM の外への伝達（要件 4.2, 4.5, 4.6, 5.1, 5.2） ----

    @Test
    fun `uncaught exception reports the calling instruction as its origin and leaves no stale position`() {
        val (divide, divideFaultPc) = installDivide()
        kit.native("thrower()") { m ->
            m.pushInt(42) // 送出の前に積んだ値（活性化の後始末で取り除かれる）
            // 入れ子の呼び出しで別の場所の例外を起こし、発生位置を記録させておく（要件 4.5）
            val earlier = assertFailsWith<McvmRuntimeException> { vm.invokeStatic("test.Test", "divide()") }
            assertOrigin(divide, divideFaultPc, earlier)
            m.throwException(BuiltinExceptionKind.ARITHMETIC, "boom")
        }
        val (caller, callPc) = installCaller("caller()", "thrower()")
        kit.function { callTest("caller()"); append(I.RET) }
        kit.confirm()
        // 直前の実行でも別の場所の例外を起こしておく
        assertOrigin(divide, divideFaultPc, kit.runFailing("divide()"))

        val e = kit.runFailing { int(100) } // 100 は入口の引数ではない（活性化の基準位置より下に残る）
        assertOrigin(caller, callPc, e)
        kit.assertBuiltin(e, BuiltinExceptionKind.ARITHMETIC, "boom")
        assertEquals(BuiltinExceptionKind.ARITHMETIC.className, e.exceptionClassName)
        assertEquals("boom", e.exceptionMessage)
        assertSame(vm, e.vm)
        assertTrue(e.stackTrace.isNotEmpty())
        assertEquals(listOf(100), kit.popInts(), "activate の基準位置まで戻す")
        assertClean()
    }

    @Test
    fun `uncaught exception is caught by the exception table of an outer frame with the stack restored`() {
        val outerError = vm.createClass("lang.OuterError", parent = vm.builtins.base)
        val thrown = ArrayList<McvmObject>()
        kit.native("thrower()") { m ->
            m.pushInt(42)
            m.pushString("left by native")
            val obj = outerError.newInstance()
            thrown += obj
            m.throwException(obj)
        }
        installCaller("caller()", "thrower()") // 例外テーブルを持たない中間のフレーム
        kit.function {
            append(I.PUSH_1, 3) // try より前の値
            val start = createAnchor()
            val end = createAnchor()
            val handler = createAnchor()
            op(I.TRY, addExceptionHandler(start, end, handler))
            placeAnchor(start)
            append(I.PUSH_1, 9) // try の後に積んだ値（捕捉で取り除かれる）
            callTest("caller()")
            placeAnchor(end)
            append(I.PUSH_1, 0, I.RET)
            placeAnchor(handler)
            op(I.ISINST, addClassPool("^lang.OuterError"))
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(3, 1), kit.popInts(), "外側のハンドラーで捕捉し、isinst で送出したクラスと判定する")
        assertEquals(emptyList(), kit.popStrings())
        assertEquals(1, thrown.size)
        assertEquals(emptyList(), kit.popObjects(), "isinst が例外オブジェクトを消費する")
        assertClean()
    }

    @Test
    fun `native function called directly from the kotlin entry has an unknown origin`() {
        installDivide()
        kit.native("thrower()") { m -> m.throwException(BuiltinExceptionKind.NULL_POINTER, "direct") }
        kit.confirm()
        kit.runFailing("divide()") // 直前の発生位置を残しておく（要件 4.5）

        val e = assertFailsWith<McvmRuntimeException> { vm.invokeStatic("test.Test", "thrower()") }
        assertNull(e.originFunction)
        assertEquals(-1, e.originPc)
        kit.assertBuiltin(e, BuiltinExceptionKind.NULL_POINTER, "direct")
        assertClean()
    }

    // ---- 入れ子の呼び出しの例外を捕まえてからの送出（要件 1.4, 5.3） ----

    @Test
    fun `native replaces an exception caught from a nested call and the new one reaches the caller`() {
        installDivide()
        val wrapper = vm.createClass("lang.WrappedError", parent = vm.builtins.base)
        wrapper.createNativeFun("(T)").setProcess { m ->
            val message = m.popString()
            val receiver = assertNotNull(m.popObject())
            receiver[0] = message
        }
        val caught = ArrayList<McvmObject?>()
        kit.native("replace()") { m ->
            try {
                vm.invokeStatic("test.Test", "divide()")
            } catch (e: McvmRuntimeException) {
                caught += e.exception
                m.throwException(wrapper, "wrapped: ${e.exceptionMessage}")
            } finally {
                m.pushInt(5) // Kotlin の finally は送出の後にも実行される（積んだ値は後始末で取り除かれる）
            }
        }
        val (caller, callPc) = installCaller("caller()", "replace()")
        kit.confirm()

        val e = kit.runFailing("caller()")
        val obj = assertNotNull(e.exception)
        assertSame(wrapper, obj.mcvmClass)
        assertEquals("lang.WrappedError", e.exceptionClassName)
        val message = assertNotNull(e.exceptionMessage)
        assertTrue(message.startsWith("wrapped: "), message)
        assertEquals(1, caught.size)
        assertEquals("wrapped: ${vm.builtins.messageOf(assertNotNull(caught[0]))}", message)
        assertNotSame(caught[0], obj)
        assertOrigin(caller, callPc, e)
        assertClean()
    }

    @Test
    fun `rethrowing the caught object moves its origin to the call of the native function`() {
        val (divide, divideFaultPc) = installDivide()
        val caught = ArrayList<McvmObject?>()
        kit.native("rethrow()") { m ->
            try {
                vm.invokeStatic("test.Test", "divide()")
            } catch (e: McvmRuntimeException) {
                val obj = e.exception ?: fail("nested exception has no object")
                caught += obj
                m.throwException(obj) // 新たな送出として扱う（要件 1.4）
            }
        }
        kit.native("passThrough()") { _ ->
            try {
                vm.invokeStatic("test.Test", "divide()")
            } catch (e: McvmRuntimeException) {
                caught += e.exception
                throw e // 比較: Kotlin の throw で投げ直すと元の発生位置に戻る（vm-interpreter 要件 17.4）
            }
        }
        val (rethrowCaller, rethrowPc) = installCaller("rethrowCaller()", "rethrow()")
        installCaller("passCaller()", "passThrough()")
        kit.confirm()

        val rethrown = kit.runFailing("rethrowCaller()")
        assertSame(caught.single(), rethrown.exception)
        kit.assertBuiltin(rethrown, BuiltinExceptionKind.ARITHMETIC)
        assertOrigin(rethrowCaller, rethrowPc, rethrown)
        assertClean()

        caught.clear()
        val passed = kit.runFailing("passCaller()")
        assertSame(caught.single(), passed.exception)
        assertOrigin(divide, divideFaultPc, passed)
        assertClean()
    }

    // ---- 例外クラスを指定する形のコンストラクターから出た例外（要件 3.5, 6.4） ----

    @Test
    fun `exception thrown by the bytecode constructor arrives with its own origin`() {
        val broken = vm.createClass("lang.BrokenError", parent = vm.builtins.base)
        var throwPc = -1
        val constructor = kit.function("(T)", owner = broken) {
            op(I.STRING, addStringPool("constructor failed"))
            op(I.INIT, addClassPool("^" + BuiltinExceptionKind.BASE.className), addSignaturePool("(T)"))
            throwPc = codeSize
            append(I.THROW)
        }
        kit.native("thrower()") { m -> m.throwException(broken, "never used") }
        kit.native("caught()I") { m ->
            // 捕捉される経路でも、指定したクラスの代わりにコンストラクターの例外が届く
            try {
                m.throwException(broken, "never used")
            } catch (e: McvmRuntimeException) {
                assertSame(vm.builtins.base, assertNotNull(e.exception).mcvmClass)
                assertOrigin(constructor, throwPc, e)
                m.pushInt(1)
            }
        }
        installCaller("caller()", "thrower()")
        kit.confirm()

        val e = kit.runFailing("caller()")
        kit.assertBuiltin(e, BuiltinExceptionKind.BASE, "constructor failed")
        assertOrigin(constructor, throwPc, e)
        assertClean()

        kit.run("caught()I")
        assertEquals(listOf(1), kit.popInts())
        assertClean()
    }

    @Test
    fun `instruction limit inside the constructor propagates unchanged through the caller's handler`() {
        val limited = BytecodeTestKit(Mcvm.create(maxInstruction = 50))
        val looping = limited.vm.createClass("lang.LoopingError", parent = limited.vm.builtins.base)
        limited.function("()", owner = looping) {
            val loop = createAnchor()
            placeAnchor(loop)
            op(I.JMP, loop)
        }
        limited.native("thrower()") { m -> m.throwException(looping) }
        limited.function {
            val start = createAnchor()
            val end = createAnchor()
            val handler = createAnchor()
            op(I.TRY, addExceptionHandler(start, end, handler))
            placeAnchor(start)
            callTest("thrower()")
            placeAnchor(end)
            append(I.RET)
            placeAnchor(handler)
            append(I.PUSH_1, 1, I.RET) // 打ち切りはハンドラーで捕捉されない
        }
        limited.confirm()

        val e = assertFailsWith<McvmInstructionLimitException> { limited.run() }
        assertEquals(50, e.limit)
        assertNull(e.exception)
        limited.assertDepths()
        assertEquals(0, limited.vm.frameDepth)
    }

    // ---- コマンドの実行・クラスの初期化からの入れ子の経路（要件 4.7） ----

    @Test
    fun `throw from a command executor is caught at the command instruction`() {
        val thrown = ArrayList<McvmObject>()
        vm.commandExecutor = McvmCommandExecutor { command ->
            val obj = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "rejected: $command")
            thrown += obj
            vm.throwException(obj)
        }
        var commandPc = -1
        val runner = kit.function("runner()") {
            op(I.STRING, addStringPool("say hi"))
            commandPc = codeSize
            append(I.RUN)
            append(I.RET)
        }
        kit.function("catcher()") {
            val start = createAnchor()
            val end = createAnchor()
            val handler = createAnchor()
            op(I.TRY, addExceptionHandler(start, end, handler))
            placeAnchor(start)
            op(I.STRING, addStringPool("say caught"))
            append(I.RUN)
            placeAnchor(end)
            append(I.RET)
            placeAnchor(handler)
            append(I.RET)
        }
        kit.confirm()

        val e = kit.runFailing("runner()")
        assertSame(thrown.single(), e.exception, "コマンド失敗にならず、送出したオブジェクトが届く")
        assertEquals("rejected: say hi", e.exceptionMessage)
        assertOrigin(runner, commandPc, e)
        assertClean()

        thrown.clear()
        kit.run("catcher()")
        assertEquals(listOf<McvmObject?>(thrown.single()), kit.popObjects())
        assertClean()
    }

    @Test
    fun `throw from a native class initializer fails the class with the thrown object as the cause`() {
        val a = vm.createClass("test.A")
        val thrown = ArrayList<McvmObject>()
        a.createNativeClassInitializer().setProcess { m ->
            val obj = vm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "init boom")
            thrown += obj
            m.throwException(obj)
        }
        kit.native("f()", owner = a) { }
        var triggerPc = -1
        val trigger = kit.function {
            append(I.PUSH_1, 3)
            triggerPc = codeSize
            op(I.FUN, addClassPool("^test.A"), addSignaturePool("f()"))
            append(I.RET)
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.CLASS_INIT, "test.A initialization failed", "init boom")
        val cause = assertNotNull(assertNotNull(e.exception).getObject(1), "cause")
        assertSame(thrown.single(), cause)
        assertOrigin(trigger, triggerPc, e)
        assertSame(ClassInitState.FAILED, a.initState)
        assertClean()
    }

    // ---- 別の VM と、拒否の例外（要件 4.7, 6.3） ----

    @Test
    fun `throwing with an idle vm from a native of another vm is a native failure`() {
        val other = BytecodeTestKit()
        other.native("throwOther()") { _ -> vm.throwException(BuiltinExceptionKind.ARITHMETIC, "from idle vm") }
        other.function("catcher()") { catchCall("throwOther()") }
        vm.confirm()
        other.confirm()

        other.run("catcher()")
        val caught = assertNotNull(other.popObjects().single())
        assertSame(other.vm.builtins[BuiltinExceptionKind.NATIVE_ERROR], caught.mcvmClass)
        val message = assertNotNull(other.vm.builtins.messageOf(caught))
        assertTrue("from idle vm" in message, message)
        other.assertDepths()
        assertClean()
    }

    @Test
    fun `throwing with an executing vm from a native of another vm is a native failure`() {
        val other = BytecodeTestKit()
        other.native("throwOther()") { _ -> vm.throwException(BuiltinExceptionKind.ARITHMETIC, "from executing vm") }
        val seen = ArrayList<McvmRuntimeException>()
        kit.native("bridge()") { _ ->
            assertTrue(vm.isExecuting)
            try {
                other.vm.invokeStatic("test.Test", "throwOther()")
            } catch (e: McvmRuntimeException) {
                seen += e
            }
        }
        installCaller("caller()", "bridge()")
        vm.confirm()
        other.confirm()

        kit.run("caller()")
        assertEquals(listOf(7), kit.popInts(), "この VM の実行は例外なく続く")
        val e = seen.single()
        assertSame(other.vm, e.vm)
        other.assertBuiltin(e, BuiltinExceptionKind.NATIVE_ERROR, "exception thrown by another VM")
        other.assertDepths()
        assertClean()
    }

    @Test
    fun `rejection escaping the native process is caught as a native failure with its message`() {
        val plain = vm.createClass("lang.Plain")
        val foreignVm = Mcvm.create()
        foreignVm.confirm()
        val foreignObject = foreignVm.builtins.create(BuiltinExceptionKind.ARITHMETIC, "foreign")
        kit.native("rejectClass()") { m -> m.throwException(plain, "m") }
        kit.native("rejectObject()") { m -> m.throwException(foreignObject) }
        kit.function("catchClass()") { catchCall("rejectClass()") }
        kit.function("catchObject()") { catchCall("rejectObject()") }
        kit.confirm()

        val cases = listOf(
            "catchClass()" to listOf("IllegalArgumentException", "lang.Plain"),
            "catchObject()" to listOf("IllegalArgumentException", "another VM", BuiltinExceptionKind.ARITHMETIC.className),
        )
        for ((signature, parts) in cases) {
            kit.run(signature)
            val caught = assertNotNull(kit.popObjects().single(), signature)
            assertSame(vm.builtins[BuiltinExceptionKind.NATIVE_ERROR], caught.mcvmClass, signature)
            val message = assertNotNull(vm.builtins.messageOf(caught), signature)
            for (part in parts) assertTrue(part in message, "$signature: '$part' not in '$message'")
            assertClean()
        }
    }

    // ---- 捕捉した例外の発生位置の読み取りと、発生位置を残した投げ直し（vm-interpreter 要件 17.2, 17.4） ----

    /** 読み取った発生位置（関数と命令の位置）を [origins] に加えるネイティブ関数 [name] を [owner] に登録する。 */
    private fun installSaveOrigin(
        origins: MutableList<Pair<McvmFunction?, Int>>,
        name: String = "saveOrigin()",
        owner: McvmClass = kit.testClass,
    ) {
        kit.native(name, owner) { origins += vm.originFunction to vm.originPc }
    }

    /** 受け取った例外オブジェクトを [thrown] に加え、[origins] の最初の発生位置で投げ直すネイティブ関数を登録する。 */
    private fun installRethrow(origins: List<Pair<McvmFunction?, Int>>, thrown: MutableList<McvmObject?>) {
        kit.native("rethrow(^mcvm.lang.Exception)") { m ->
            val exception = m.popObject()
            thrown += exception
            val (function, pc) = origins.first()
            throw McvmRuntimeException(
                message = "rethrow", exception = exception, exceptionClassName = null, exceptionMessage = null,
                originFunction = function, originPc = pc, vm = vm,
            )
        }
    }

    @Test
    fun `handler reads the origin of an exception raised in the same function`() {
        val origins = ArrayList<Pair<McvmFunction?, Int>>()
        installSaveOrigin(origins)
        var faultPc = -1
        val fn = kit.function {
            catching(
                body = {
                    append(I.PUSH_1, 1, I.PUSH_1, 0)
                    faultPc = codeSize
                    append(I.IDIV)
                },
                handler = {
                    callTest("saveOrigin()")
                    append(I.DROP_O)
                },
            )
        }
        kit.run()
        assertEquals(listOf<Pair<McvmFunction?, Int>>(fn to faultPc), origins)
        assertClean()
    }

    @Test
    fun `handler reads the origin of an exception raised in a called function`() {
        val origins = ArrayList<Pair<McvmFunction?, Int>>()
        installSaveOrigin(origins)
        val (divide, divideFaultPc) = installDivide()
        installCaller("caller()", "divide()") // 例外テーブルを持たない中間のフレーム
        kit.function {
            catching(
                body = { callTest("caller()") },
                handler = {
                    callTest("saveOrigin()")
                    append(I.DROP_O)
                },
            )
        }
        kit.run()
        assertEquals(listOf<Pair<McvmFunction?, Int>>(divide to divideFaultPc), origins)
        assertClean()
    }

    @Test
    fun `rethrowing with the saved origin keeps the object and its origin across outer handlers`() {
        val origins = ArrayList<Pair<McvmFunction?, Int>>()
        val thrown = ArrayList<McvmObject?>()
        installSaveOrigin(origins)
        installRethrow(origins, thrown)
        val (divide, divideFaultPc) = installDivide()
        kit.function("inner()") {
            catching(
                body = { callTest("divide()") },
                handler = {
                    callTest("saveOrigin()")
                    callTest("rethrow(^mcvm.lang.Exception)")
                },
            )
        }
        kit.function("outer()") {
            catching(
                body = { callTest("inner()") },
                handler = { callTest("saveOrigin()") }, // 捕捉した例外オブジェクトを残して戻る
            )
        }
        kit.confirm()

        val e = kit.runFailing("inner()")
        assertOrigin(divide, divideFaultPc, e)
        kit.assertBuiltin(e, BuiltinExceptionKind.ARITHMETIC)
        assertSame(thrown.single(), e.exception)
        assertClean()

        origins.clear()
        thrown.clear()
        kit.run("outer()")
        val expected: Pair<McvmFunction?, Int> = divide to divideFaultPc
        assertEquals(listOf(expected, expected), origins, "投げ直した後に外側で捕捉しても同じ発生位置を読み取れる")
        assertSame(thrown.single(), kit.popObjects().single())
        assertClean()
    }

    @Test
    fun `saved origin survives another exception caught before the rethrow`() {
        val origins = ArrayList<Pair<McvmFunction?, Int>>()
        val thrown = ArrayList<McvmObject?>()
        installSaveOrigin(origins)
        installRethrow(origins, thrown)
        val (divide, divideFaultPc) = installDivide()
        val broken = kit.function("broken()") { append(0xFF) }
        kit.function {
            catching(
                body = { callTest("divide()") },
                handler = {
                    callTest("saveOrigin()")
                    // 投げ直す前に別の例外を起こして捕捉する（finally の中の try に当たる）
                    catching(
                        body = { callTest("broken()") },
                        handler = {
                            callTest("saveOrigin()")
                            append(I.DROP_O)
                            callTest("rethrow(^mcvm.lang.Exception)")
                        },
                    )
                },
            )
        }

        val e = kit.runFailing()
        assertEquals(
            listOf<Pair<McvmFunction?, Int>>(divide to divideFaultPc, broken to 0),
            origins,
            "別の例外で VM の発生位置は変わる",
        )
        assertOrigin(divide, divideFaultPc, e)
        kit.assertBuiltin(e, BuiltinExceptionKind.ARITHMETIC)
        assertSame(thrown.single(), e.exception)
        assertClean()
    }

    @Test
    fun `class initializer run by the reading call can overwrite the origin`() {
        val origins = ArrayList<Pair<McvmFunction?, Int>>()
        val reader = vm.createClass("lang.Reader")
        installSaveOrigin(origins, owner = reader)
        val broken = kit.function("broken()") { append(0xFF) }
        reader.createNativeClassInitializer().setProcess {
            assertFailsWith<McvmRuntimeException> { vm.invokeStatic("test.Test", "broken()") }
        }
        val (divide, divideFaultPc) = installDivide()
        kit.function {
            catching(
                body = { callTest("divide()") },
                handler = {
                    op(I.FUN, addClassPool("^lang.Reader"), addSignaturePool("saveOrigin()"))
                    append(I.DROP_O)
                },
            )
        }
        kit.run()
        kit.run()
        assertEquals(
            listOf<Pair<McvmFunction?, Int>>(broken to 0, divide to divideFaultPc),
            origins,
            "初期化が済んだ後の呼び出しでは、捕捉した例外の発生位置を読み取れる",
        )
        assertClean()
    }
}

/** 命令 [op] とオペランド（可変長インデックス）を書き込む。 */
private fun FrameImage.op(op: Int, vararg indices: Int) {
    append(op)
    indices.forEach(::appendIndex)
}

/** テスト用クラス `test.Test` の関数 [signature] を `fun` で呼ぶ命令を書き込む。 */
private fun FrameImage.callTest(signature: String) = op(I.FUN, addClassPool("^test.Test"), addSignaturePool(signature))

/** 例外テーブルの範囲内で `test.Test` の [signature] を呼び、ハンドラーでは受け取った例外オブジェクトを残して戻る。 */
private fun FrameImage.catchCall(signature: String) {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    op(I.TRY, addExceptionHandler(start, end, handler))
    placeAnchor(start)
    callTest(signature)
    placeAnchor(end)
    append(I.RET)
    placeAnchor(handler)
    append(I.RET)
}

/** [body] を例外テーブルの範囲内に書き込んで戻り、例外を捕捉したら [handler] を実行して戻るコードを書き込む。 */
private fun FrameImage.catching(body: FrameImage.() -> Unit, handler: FrameImage.() -> Unit) {
    val start = createAnchor()
    val end = createAnchor()
    val target = createAnchor()
    op(I.TRY, addExceptionHandler(start, end, target))
    placeAnchor(start)
    body()
    placeAnchor(end)
    append(I.RET)
    placeAnchor(target)
    handler()
    append(I.RET)
}
