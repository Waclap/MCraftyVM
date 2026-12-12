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
import net.waclap.mcvm.memory.McvmMemory
import net.waclap.mcvm.memory.McvmMemoryException
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.MemoryFault
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.invoke
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * VM の外への例外の伝達・後始末・再実行（要件 17.1–17.5）と、ネイティブ関数の中からの入れ子の呼び出し（要件 18.6）の統合検証。
 */
class RuntimeExceptionTest {
    private val kit = BytecodeTestKit()
    private val vm = kit.vm
    private val thrownClass = vm.createClass("test.Thrown")

    // ---- VM の外への例外のプロパティ（要件 17.1, 17.2） ----

    @Test
    fun `uncaught builtin exception carries the object, class name, message and the first origin`() {
        var faultPc = -1
        val inner = kit.function("inner()") {
            append(I.PUSH_1, 1, I.PUSH_1, 0)
            faultPc = codeSize
            append(I.IDIV)
            append(I.RET)
        }
        kit.function {
            append(I.PUSH_1, 4, I.DROP_I)
            callTest("inner()")
            append(I.RET)
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.ARITHMETIC)
        assertSame(inner, e.originFunction, "伝播した呼び出し元ではなく最初に発生した関数")
        assertEquals(faultPc, e.originPc)
        val message = assertNotNull(e.message)
        assertTrue("test.Test.inner() pc=$faultPc" in message, message)
    }

    @Test
    fun `uncaught object of a builtin descendant carries its message field`() {
        val myError = vm.createClass("test.MyError", vm.builtins.base)
        kit.function("(T)", owner = myError) { append(I.OSET_T); appendIndex(0); append(I.RET) } // フィールド 0 にメッセージ
        var throwPc = -1
        val fn = kit.function {
            append(I.STRING); appendIndex(addStringPool("custom message"))
            append(I.INIT); appendIndex(addClassPool("^test.MyError")); appendIndex(addSignaturePool("(T)"))
            throwPc = codeSize
            append(I.THROW)
        }
        val e = kit.runFailing()
        assertEquals("test.MyError", e.exceptionClassName)
        assertEquals("custom message", e.exceptionMessage)
        assertSame(fn, e.originFunction)
        assertEquals(throwPc, e.originPc)
        assertEquals("test.MyError: custom message (at test.Test.test() pc=$throwPc)", e.message)
    }

    @Test
    fun `uncaught object of a non builtin class has no message`() {
        kit.function("test(^test.Thrown)") { append(I.THROW) }
        kit.confirm()
        val payload = thrownClass.newInstance()
        val e = kit.runFailing("test(^test.Thrown)") { obj(payload) }
        assertSame(payload, e.exception)
        assertEquals("test.Thrown", e.exceptionClassName)
        assertNull(e.exceptionMessage)
    }

    // ---- 後始末（要件 17.3） ----

    @Test
    fun `uncaught exception destroys every frame and restores all eight stacks to the base minus the arguments`() {
        kit.function("deep()") {
            pushOneOfEach()
            append(0xFF) // 未定義 opcode
        }
        kit.function(ALL_ARGS) {
            pushOneOfEach()
            callTest("deep()")
            append(I.RET)
        }
        kit.confirm()
        val sentinel = thrownClass.newInstance()
        pushSentinels(sentinel)
        pushOneOfEach(sentinel) // 引数
        kit.runFailing(ALL_ARGS) {}
        assertEquals(0, vm.frameDepth)
        assertFalse(vm.isExecuting)
        kit.assertDepths(1, 1, 1, 1, 1, 1, 1, 1)
        assertSentinels(sentinel)
    }

    @Test
    fun `a stack already below the base stays where it is`() {
        kit.function("test(I)") {
            append(I.DROP_I, I.DROP_I) // 引数と、その下の呼び出し元の値まで取り出す
            append(0xFF)
        }
        kit.confirm()
        vm.pushInt(1)
        vm.pushInt(2)
        vm.pushInt(3) // 引数
        kit.runFailing("test(I)") {}
        assertEquals(listOf(1), kit.popInts(), "基準位置（2）より低い 1 のまま")
        kit.assertDepths()
    }

    @Test
    fun `fewer arguments than the signature are cleaned up to the bottom and still reported as a runtime exception`() {
        kit.function("test(I;I;T;^test.Thrown)") { append(0xFF) } // 未定義 opcode
        kit.confirm()
        // 引数の数がシグネチャより少ない（基準位置が負になる）入口でも、後始末はスタックの底で止まる（要件 17.1, 17.3）
        for (call in listOf<(Mcvm) -> Unit>(
            { it.invokeStatic("test.Test", "test(I;I;T;^test.Thrown)") },
            { kit.testClass("test(I;I;T;^test.Thrown)") },
        )) {
            vm.pushInt(1) // Int は 1 個だけ、String・Object は積まない
            val e = assertFailsWith<McvmRuntimeException> { call(vm) }
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE)
            kit.assertDepths()
            assertEquals(0, vm.frameDepth)
            assertFalse(vm.isExecuting)
        }
        // 後始末の後も実行できる（要件 17.5）
        vm.pushInt(1)
        vm.pushInt(2)
        vm.pushString("a")
        vm.pushObject(null)
        kit.runFailing("test(I;I;T;^test.Thrown)") {}
        kit.assertDepths()
    }

    // ---- 再実行（要件 17.5） ----

    @Test
    fun `vm runs normally again after an uncaught exception left from nested frames and try records`() {
        kit.function("fail()") {
            emptyEntries(1)
            tryOp(I.TRY, 0)
            append(I.PUSH_1, 1, I.PUSH_1, 0, I.IDIV)
        }
        kit.function("add(I;I)I") { append(I.IADD, I.RET) }
        kit.function {
            emptyEntries(1)
            tryOp(I.TRY, 0)
            append(I.PUSH_1, 9)
            callTest("fail()")
            append(I.RET)
        }
        kit.confirm()
        repeat(3) {
            kit.runFailing()
            kit.assertDepths()
            assertEquals(0, vm.frameDepth)
            assertEquals(0, vm.markCount())
            assertFalse(vm.isExecuting)
            kit.run("add(I;I)I") { int(2, 3) }
            assertEquals(listOf(5), kit.popInts())
            assertEquals(2, vm.instructionCount, "再実行は新しい最も外側の呼び出しとして数え直す")
        }
    }

    // ---- ネイティブ関数からの入れ子の呼び出し（要件 18.6） ----

    /**
     * 入れ子の呼び出しの入口。どれも [prepare] で引数（とレシーバー）を積んでから呼び、Int の戻り値をスタックに残す。
     */
    private class Entry(val name: String, val prepare: (Mcvm) -> Unit = {}, val call: (Mcvm) -> Unit)

    /** `inner(I)I`（静的）と `minner(I)I`（メソッド）を呼ぶ 8 種の入口。引数は呼び出し側が積んだ 5 で、戻り値は 6。 */
    private fun entries(inner: McvmFunction): List<Entry> {
        var receiver: McvmObject? = null
        val withReceiver: (Mcvm) -> Unit = { m ->
            val obj = kit.testClass.newInstance()
            receiver = obj
            m.pushObject(obj)
        }
        return listOf(
            Entry("invokeStatic(className, signature)") { it.invokeStatic("test.Test", "inner(I)I") },
            Entry("invokeStatic(signature)") { it.invokeStatic("inner(I)I") },
            Entry("invokeStatic(clazz, signature)") { it.invokeStatic(kit.testClass, it.signature("inner(I)I")) },
            Entry("invokeMethod", withReceiver) { it.invokeMethod("minner(I)I") },
            Entry("McvmModel.invoke") { it.invoke(inner) },
            Entry("McvmClass.invoke") { kit.testClass("inner(I)I") },
            Entry("McvmObject.invoke", withReceiver) { assertNotNull(receiver)("minner(I)I") },
            Entry("Mcvm.run") { it.pushInt(it.run("reenter")) },
        )
    }

    @Test
    fun `nested calls from a native function through every entry keep the outer state intact`() {
        val inner = kit.function("inner(I)I", varSize = 1) {
            append(I.STORE); appendIndex(0) // 外側と同じ番号の変数を書き換える
            emptyEntries(1)
            tryOp(I.TRY, 0) // 外側と同じ項目番号の記録を作ったまま ret する
            append(I.PUSH_1, 0, I.SETF)
            append(I.LOAD); appendIndex(0)
            append(I.PUSH_1, 1, I.IADD)
            append(I.RET)
        }
        kit.function("minner(I)I", varSize = 1) {
            append(I.STORE); appendIndex(0)
            append(I.DROP_O) // レシーバー
            append(I.LOAD); appendIndex(0)
            append(I.PUSH_1, 1, I.IADD)
            append(I.RET)
        }
        vm.commandExecutor = McvmCommandExecutor {
            vm.invokeStatic("test.Test", "inner(I)I") // 引数はネイティブ関数が積んだもの
            vm.popInt()
        }
        var current: Entry? = null
        val observed = ArrayList<String>()
        kit.native("reenter()I") { m ->
            val entry = assertNotNull(current)
            val before = snapshotOf()
            entry.prepare(vm)
            m.pushInt(5)
            entry.call(vm)
            val result = m.popInt()
            assertEquals(before, snapshotOf(), "${entry.name}: 入れ子の呼び出しの前後で外側の状態が同じ")
            observed += entry.name
            m.pushInt(result)
        }
        kit.function("outer()I", varSize = 1) {
            append(I.PUSH_1, 11); append(I.STORE); appendIndex(0)
            append(I.PUSH_1, 7) // 呼び出しの下に残す値
            val e = newEntry()
            tryOp(I.TRY, e.index)
            placeAnchor(e.start)
            callTest("reenter()I")
            placeAnchor(e.end)
            tryOp(I.TRYEND, e.index)
            append(I.LOAD); appendIndex(0)
            append(I.IADD, I.IADD) // 7 + 6 + 11
            append(I.RET)
            placeAnchor(e.handler)
            append(I.PUSH_1, 99, I.RET)
        }
        kit.confirm()
        val list = entries(inner)
        for (entry in list) {
            current = entry
            kit.run("outer()I")
            assertEquals(listOf(24), kit.popInts(), entry.name)
            kit.assertDepths()
            assertEquals(0, vm.frameDepth, entry.name)
            assertEquals(0, vm.markCount(), entry.name)
            assertFalse(vm.isExecuting, entry.name)
        }
        assertEquals(list.map { it.name }, observed)
    }

    @Test
    fun `instructions of a nested call are added to the outer count`() {
        kit.function("inner(I)I") { append(I.PUSH_1, 1, I.IADD, I.RET) }
        var reenter = false
        kit.native("maybe()") {
            if (reenter) {
                vm.pushInt(5)
                vm.invokeStatic("test.Test", "inner(I)I")
                vm.popInt()
            }
        }
        kit.function { callTest("maybe()"); append(I.RET) }
        kit.confirm()
        kit.run("inner(I)I") { int(1) }
        kit.popInts()
        val innerCount = vm.instructionCount
        kit.run()
        val outerCount = vm.instructionCount
        reenter = true
        kit.run()
        assertEquals(outerCount + innerCount, vm.instructionCount)
    }

    // ---- 入れ子の呼び出しから出た例外の捕捉（要件 17.4） ----

    /** 入れ子の呼び出しを失敗させ、その例外をネイティブ関数の外へ出す方法。[seen] に入れ子の例外オブジェクトを残す。 */
    private class Bridge(val name: String, val run: (Mcvm, MutableList<McvmObject?>) -> Unit)

    private val bridges = listOf(
        Bridge("throw from bytecode") { m, seen ->
            val payload = thrownClass.newInstance()
            seen += payload
            m.pushObject(payload)
            m.invokeStatic("test.Test", "throwIt(^test.Thrown)")
        },
        Bridge("builtin rethrown by the native") { m, seen ->
            try {
                m.invokeStatic("test.Test", "divide()")
            } catch (e: McvmRuntimeException) {
                seen += e.exception
                throw e
            }
        },
        Bridge("through the command executor") { m, seen ->
            try {
                m.run("fail")
            } catch (e: McvmRuntimeException) {
                seen += e.exception
                throw e
            }
        },
        Bridge("method not found before activation") { m, seen ->
            try {
                m.invokeStatic("test.Test", "missing()")
            } catch (e: McvmRuntimeException) {
                seen += e.exception
                throw e
            }
        },
    )

    /** 入れ子の呼び出しの失敗先 `throwIt` / `divide` とコマンド実行器を用意する。 */
    private fun installFailingCallees() {
        kit.function("throwIt(^test.Thrown)") { append(I.THROW) }
        kit.function("divide()") { append(I.PUSH_1, 1, I.PUSH_1, 0, I.IDIV, I.RET) }
        vm.commandExecutor = McvmCommandExecutor {
            vm.pushObject(thrownClass.newInstance())
            vm.invokeStatic("test.Test", "throwIt(^test.Thrown)")
            0
        }
    }

    @Test
    fun `exception left a native from a nested call is caught by the outer frame as the original object`() {
        installFailingCallees()
        var current: Bridge? = null
        val seen = ArrayList<McvmObject?>()
        kit.native("bridge()") { m -> assertNotNull(current).run(m as Mcvm, seen) }
        kit.function {
            append(I.PUSH_1, 3) // try より前の値
            val wrong = newEntry() // 項目 0: 呼び出し命令を含まない範囲
            val right = newEntry() // 項目 1: 呼び出し命令だけの範囲
            tryOp(I.TRY, wrong.index)
            tryOp(I.TRY, right.index)
            placeAnchor(wrong.start)
            append(I.PUSH_1, 1, I.DROP_I)
            placeAnchor(wrong.end)
            append(I.PUSH_1, 9) // try の後に積んだ値（捕捉で取り除かれる）
            placeAnchor(right.start)
            callTest("bridge()")
            placeAnchor(right.end)
            append(I.PUSH_1, 0, I.RET)
            placeAnchor(right.handler)
            append(I.PUSH_1, 1, I.RET)
            placeAnchor(wrong.handler)
            append(I.PUSH_1, 2, I.RET)
        }
        kit.confirm()
        for (bridge in bridges) {
            current = bridge
            seen.clear()
            kit.run()
            assertEquals(listOf(3, 1), kit.popInts(), "${bridge.name}: 呼び出し命令の位置で項目 1 が捕捉する")
            val caught = kit.popObjects()
            assertEquals(1, caught.size, bridge.name)
            assertEquals(1, seen.size, bridge.name)
            assertNotNull(seen[0], bridge.name)
            assertSame(seen[0], caught[0], "${bridge.name}: 元の例外オブジェクトのまま")
            kit.assertDepths()
            assertEquals(0, vm.frameDepth)
            assertEquals(0, vm.markCount())
        }
    }

    @Test
    fun `exception left a native and not caught outside reports the original object and its first origin`() {
        var faultPc = -1
        val divide = kit.function("divide()") {
            append(I.PUSH_1, 1, I.PUSH_1, 0)
            faultPc = codeSize
            append(I.IDIV, I.RET)
        }
        val seen = ArrayList<McvmObject?>()
        kit.native("bridge()") { m ->
            m.pushInt(42) // 入れ子の呼び出しの前に積んだ値
            try {
                (m as Mcvm).invokeStatic("test.Test", "divide()")
            } catch (e: McvmRuntimeException) {
                seen += e.exception
                throw e
            }
        }
        kit.function {
            append(I.PUSH_1, 8)
            callTest("bridge()")
            append(I.RET)
        }
        kit.confirm()
        vm.pushInt(100)
        val e = kit.runFailing()
        assertSame(seen.single(), e.exception)
        kit.assertBuiltin(e, BuiltinExceptionKind.ARITHMETIC)
        assertSame(divide, e.originFunction)
        assertEquals(faultPc, e.originPc)
        assertEquals(listOf(100), kit.popInts())
        kit.assertDepths()
        assertEquals(0, vm.frameDepth)
    }

    @Test
    fun `a nested entry failing before activation leaves the outer state unchanged`() {
        val before = ArrayList<List<Int>>()
        val after = ArrayList<List<Int>>()
        kit.native("probe()") { m ->
            val mcvm = m as Mcvm
            val failures = listOf<() -> Unit>(
                { mcvm.invokeStatic("test.Test", "missing()") },
                { mcvm.invokeStatic("test.Missing", "test()") },
                { mcvm.invokeStatic("bad(") },
                { mcvm.invokeStatic("ambiguous()") },
                { mcvm.invokeMethod("test()") }, // レシーバーが null
            )
            for (failure in failures) {
                before += snapshotOf()
                assertFailsWith<McvmRuntimeException> { failure() }
                after += snapshotOf()
            }
        }
        kit.function("ambiguous()", owner = vm.createClass("test.Other")) { append(I.RET) }
        kit.function("ambiguous()") { append(I.RET) }
        kit.function {
            emptyEntries(1)
            tryOp(I.TRY, 0)
            append(I.PUSH_1, 3, I.NULL_O)
            callTest("probe()")
            append(I.DROP_O, I.RET)
        }
        kit.run()
        assertEquals(5, before.size)
        assertEquals(before, after)
        assertEquals(listOf(3), kit.popInts())
        kit.assertDepths()
    }

    @Test
    fun `a nested failure before activation that leaves the native is reported at the native call instruction`() {
        kit.native("bridge()") { m -> (m as Mcvm).invokeStatic("test.Test", "missing()") }
        var callPc = -1
        val outer = kit.function {
            append(I.PUSH_1, 1, I.DROP_I)
            callPc = codeSize
            callTest("bridge()")
            append(I.RET)
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.METHOD_NOT_FOUND, "missing()")
        assertSame(outer, e.originFunction, "発生位置の分からない入れ子の失敗はネイティブ関数の呼び出し命令で発生したものとする")
        assertEquals(callPc, e.originPc)
        kit.assertDepths()
    }

    @Test
    fun `a nested failure without an exception object becomes a native error at the call instruction`() {
        kit.native("bridge()") { m -> (m as Mcvm).invokeStatic("bad(") }
        var callPc = -1
        val outer = kit.function {
            callPc = codeSize
            callTest("bridge()")
            append(I.RET)
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.NATIVE_ERROR, "invalid signature")
        assertSame(outer, e.originFunction)
        assertEquals(callPc, e.originPc)
    }

    @Test
    fun `a rethrown nested failure keeps its own origin even after a later nested failure`() {
        var firstPc = -1
        val first = kit.function("first()") {
            append(I.PUSH_1, 1, I.PUSH_1, 0)
            firstPc = codeSize
            append(I.IDIV, I.RET)
        }
        kit.function("second()") { append(0xFF) }
        kit.native("bridge()") { m ->
            val mcvm = m as Mcvm
            val saved = assertFailsWith<McvmRuntimeException> { mcvm.invokeStatic("test.Test", "first()") }
            assertFailsWith<McvmRuntimeException> { mcvm.invokeStatic("test.Test", "second()") }
            throw saved
        }
        kit.function {
            callTest("bridge()")
            append(I.RET)
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.ARITHMETIC)
        assertSame(first, e.originFunction, "再送出した例外オブジェクトの最初の発生位置")
        assertEquals(firstPc, e.originPc)
    }

    // ---- 送出した VM と、別の VM の例外の区別（要件 17.2, 17.4, 17.7） ----

    /** 別の VM（B）。`divide()` は 0 除算の組み込み例外で終わる。 */
    private val other = BytecodeTestKit()

    private fun confirmOtherDivide() {
        other.function("divide()") { append(I.PUSH_1, 1, I.PUSH_1, 0, I.IDIV, I.RET) }
        other.confirm()
    }

    @Test
    fun `every runtime exception the vm creates carries the vm that raised it`() {
        kit.function("divide()") { append(I.PUSH_1, 1, I.PUSH_1, 0, I.IDIV, I.RET) }
        kit.function("ambiguous()", owner = vm.createClass("test.Other")) { append(I.RET) }
        kit.function("ambiguous()") { append(I.RET) }
        kit.confirm()
        val failures = listOf<Pair<String, () -> Unit>>(
            "未捕捉の例外" to { vm.invokeStatic("test.Test", "divide()") },
            "未発見" to { vm.invokeStatic("test.Test", "missing()") },
            "不正なシグネチャ" to { vm.invokeStatic("bad(") },
            "曖昧な入口" to { vm.invokeStatic("ambiguous()") },
            "実行器なしの run" to { vm.run("say x") },
        )
        for ((name, failure) in failures) {
            val e = assertFailsWith<McvmRuntimeException>(name) { failure() }
            assertSame(vm, e.vm, name)
        }
    }

    @Test
    fun `an exception of another vm left a native is caught as a native error of this vm, not as the other object`() {
        confirmOtherDivide()
        val seen = ArrayList<McvmObject?>()
        kit.native("bridge()") {
            try {
                other.vm.invokeStatic("test.Test", "divide()")
            } catch (e: McvmRuntimeException) {
                assertSame(other.vm, e.vm)
                seen += e.exception
                throw e
            }
        }
        kit.function {
            val entry = newEntry()
            tryOp(I.TRY, entry.index)
            placeAnchor(entry.start)
            callTest("bridge()")
            placeAnchor(entry.end)
            append(I.RET)
            placeAnchor(entry.handler)
            append(I.RET)
        }
        kit.run()
        val caught = assertNotNull(kit.popObjects().single())
        assertNotSame(assertNotNull(seen.single()), caught, "別の VM の例外オブジェクトを持ち込まない")
        assertSame(vm.builtins[BuiltinExceptionKind.NATIVE_ERROR], caught.mcvmClass)
        val message = assertNotNull(vm.builtins.messageOf(caught))
        assertTrue("division by zero" in message, message)
        kit.assertDepths()
        assertEquals(0, vm.frameDepth)
    }

    @Test
    fun `an uncaught exception of another vm is reported by this vm at the native call instruction`() {
        confirmOtherDivide()
        kit.native("bridge()") { other.vm.invokeStatic("test.Test", "divide()") }
        var callPc = -1
        val outer = kit.function {
            append(I.PUSH_1, 1, I.DROP_I)
            callPc = codeSize
            callTest("bridge()")
            append(I.RET)
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.NATIVE_ERROR, "division by zero")
        assertSame(vm, e.vm)
        assertSame(outer, e.originFunction, "別の VM の発生位置ではなく、この VM の呼び出し命令")
        assertEquals(callPc, e.originPc)
    }

    @Test
    fun `an exception of another vm left the command executor becomes a command failure of this vm`() {
        confirmOtherDivide()
        vm.commandExecutor = McvmCommandExecutor {
            other.vm.invokeStatic("test.Test", "divide()")
            0
        }
        kit.function {
            append(I.RUND)
            appendIndex(addStringPool("say x"))
            append(I.RET)
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "say x", "division by zero")
        assertSame(vm, e.vm)
        assertNotSame(other.vm, e.vm)

        // Kotlin の run でも同じ
        val fromKotlin = assertFailsWith<McvmRuntimeException> { vm.run("say y") }
        kit.assertBuiltin(fromKotlin, BuiltinExceptionKind.COMMAND, "say y", "division by zero")
        assertSame(vm, fromKotlin.vm)
    }

    // ---- 補助 ----

    /** 8 種のスタックの要素数・フレームの深さ・記録数・活性化中か。 */
    private fun snapshotOf(): List<Int> =
        vm.depths() + vm.frameDepth + vm.markCount() + (if (vm.isExecuting) 1 else 0)

    /** 8 種のスタックに番兵の値を 1 つずつ積む。 */
    private fun pushSentinels(sentinel: McvmObject) {
        vm.pushInt(-7)
        vm.pushLong(-7L)
        vm.pushString("sentinel")
        vm.pushObject(sentinel)
        vm.pushIntArray(SENTINEL_INTS)
        vm.pushLongArray(SENTINEL_LONGS)
        vm.pushStringArray(SENTINEL_STRINGS)
        vm.pushObjectArray(arrayOf(sentinel))
    }

    /** 番兵の値が残っていることを確認して取り出す。 */
    private fun assertSentinels(sentinel: McvmObject) {
        assertEquals(-7, vm.popInt())
        assertEquals(-7L, vm.popLong())
        assertEquals("sentinel", vm.popString())
        assertSame(sentinel, vm.popObject())
        assertSame(SENTINEL_INTS, vm.popIntArray())
        assertSame(SENTINEL_LONGS, vm.popLongArray())
        assertSame(SENTINEL_STRINGS, vm.popStringArray())
        assertSame(sentinel, vm.popObjectArray()?.single())
    }

    /** [ALL_ARGS] の引数を Kotlin から積む。 */
    private fun pushOneOfEach(obj: McvmObject) {
        vm.pushInt(1)
        vm.pushLong(1L)
        vm.pushString("a")
        vm.pushObject(obj)
        vm.pushIntArray(IntArray(1))
        vm.pushLongArray(LongArray(1))
        vm.pushStringArray(arrayOf("a"))
        vm.pushObjectArray(arrayOf(obj))
    }

    companion object {
        /** 8 種の型を 1 つずつ受け取るシグネチャ。 */
        private const val ALL_ARGS = "all(I;L;T;^test.Thrown;[I;[L;[T;[^test.Thrown)"
        private val SENTINEL_INTS = IntArray(2)
        private val SENTINEL_LONGS = LongArray(2)
        private val SENTINEL_STRINGS = arrayOf<String?>("s")
    }
}

/** 8 種のスタックに値を 1 つずつ積む命令を書き込む（Int・Long・String・Object・各配列は大きさ 1 の配列）。 */
private fun FrameImage.pushOneOfEach() {
    append(I.PUSH_1, 1)
    append(I.LONG); appendIndex(addLongPool(1L))
    append(I.STRING); appendIndex(addStringPool("x"))
    append(I.NULL_O)
    append(I.PUSH_1, 1, I.ANEW_I)
    append(I.PUSH_1, 1, I.ANEW_L)
    append(I.PUSH_1, 1, I.ANEW_T)
    append(I.PUSH_1, 1, I.ANEW_O)
}

/** 例外テーブルに、範囲が空でハンドラーも同じ位置の項目を [count] 個足す（記録の作成だけに使う）。 */
private fun FrameImage.emptyEntries(count: Int) = repeat(count) {
    val anchor = createAnchor()
    placeAnchor(anchor)
    addExceptionHandler(anchor, anchor, anchor)
}

/** `try` / `tryend`（[op]）と項目番号 [entry] を書き込む。 */
private fun FrameImage.tryOp(op: Int, entry: Int) {
    append(op)
    appendIndex(entry)
}

/** テスト用クラス `test.Test` の関数 [signature] を `fun` で呼ぶ命令を書き込む。 */
private fun FrameImage.callTest(signature: String) {
    append(I.FUN)
    appendIndex(addClassPool("^test.Test"))
    appendIndex(addSignaturePool(signature))
}

/** 例外テーブルの 1 項目の始点・終点・ハンドラーのアンカー番号と項目番号。 */
private class CatchRange(val start: Int, val end: Int, val handler: Int, val index: Int)

/** 未配置のアンカー 3 つで例外テーブルの項目を 1 つ足す（位置は後で `placeAnchor` で置く）。 */
private fun FrameImage.newEntry(): CatchRange {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    return CatchRange(start, end, handler, addExceptionHandler(start, end, handler))
}

/**
 * VM 全体の現在の記録数。記録を 1 つ作ってその番号（= 作る前の記録数）を読み、すぐに解放する（状態は変わらない）。
 * 上限に達していて作れなければ上限の値を返す。
 */
private fun McvmMemory.markCount(): Int {
    val mark = try {
        markStacks()
    } catch (e: McvmMemoryException) {
        if (e.fault == MemoryFault.STACK_MARK_OVERFLOW) return config.maxStackMarks
        throw e
    }
    releaseStacks(mark)
    return mark.id
}
