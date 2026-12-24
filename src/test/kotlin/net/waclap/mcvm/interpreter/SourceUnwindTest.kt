// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.invoke
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 例外の捕捉と Kotlin の入口での source スタックの巻き戻しのテスト
 * （vm-source-instructions 要件 4.3, 4.4, 5.1–5.6, 6.6）。`try` が確保しないこと（5.7）は `InterpreterAllocationTest` で確かめる。
 *
 * source スタックは [FakeVmSourceStack]。最初に [SERVER] が 1 つ積まれているため、入口の深さは 1 になる。
 */
class SourceUnwindTest {

    private val kit = BytecodeTestKit()
    private val vm get() = kit.vm
    private val sources = newSources(SERVER)

    /** [PROBE] を呼んだ時点の、現在の source と深さ（呼ばれた順）。 */
    private val snapshots = ArrayList<Pair<String?, Int>>()

    init {
        kit.setUp()
    }

    // --- try と捕捉（要件 5.1–5.3, 5.5） ---

    @Test
    fun `a handler outside the iteration sees the depth recorded by try`() {
        kit.function {
            catching {
                op(I.SRC_WITHD, addStringPool("as @a"))
                op(I.SRC_NEXT, endAnchor())
                call(PUSH)
                op(I.SRC_WITHD, addStringPool("at @s"))
                probe()
                fail()
            }
            probe()
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf<Pair<String?, Int>>("plain" to 4, SERVER to 1), snapshots)
        kit.assertDepths()
    }

    @Test
    fun `a try inside the body keeps the iteration and its position`() {
        kit.function {
            forEachSource("as @a") {
                catching {
                    call(PUSH)
                    op(I.SRC_WITHD, addStringPool("at @s"))
                    fail()
                }
                probe()
            }
            probe()
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf<Pair<String?, Int>>("alice" to 2, "bob" to 2, SERVER to 1), snapshots)
    }

    @Test
    fun `each nested try restores its own depth`() {
        kit.function {
            val inner = sourceTry() // 例外テーブルは登録順に調べるので、内側を先に登録する
            catching {
                op(I.SRC_WITHD, addStringPool("as @a"))
                catching(inner) {
                    op(I.SRC_WITHD, addStringPool("at @s"))
                    fail()
                }
                probe()
                fail()
            }
            probe()
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(2, 1), snapshots.map { it.second })
    }

    @Test
    fun `a try executed again records the depth again`() {
        kit.function {
            val start = createAnchor()
            val end = createAnchor()
            val handler = createAnchor()
            val entry = addExceptionHandler(start, end, handler)
            op(I.TRY, entry)
            call(PUSH)
            op(I.TRY, entry)
            call(PUSH)
            placeAnchor(start)
            fail()
            placeAnchor(end)
            placeAnchor(handler)
            append(I.DROP_O)
            probe()
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(2), snapshots.map { it.second })
    }

    @Test
    fun `an exception propagated from a callee rewinds to the depth of the caller's try`() {
        kit.function("inner()") {
            // 呼び出し先の try は対象の範囲外なので捕捉しない
            catching { fail() }
            op(I.SRC_WITHD, addStringPool("at @s"))
            call(PUSH)
            fail()
        }
        kit.function("outer()") {
            op(I.SRC_WITHD, addStringPool("at @s"))
            call("inner()")
            append(I.RET)
        }
        kit.function {
            forEachSource("as @a") {
                catching { call("outer()") }
                probe()
            }
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf<Pair<String?, Int>>("alice" to 2, "bob" to 2), snapshots)
        assertEquals(1, sources.depth)
    }

    @Test
    fun `elements already removed at the catch are not restored`() {
        kit.function {
            op(I.SRC_WITHD, addStringPool("as @a"))
            op(I.SRC_WITHD, addStringPool("at @s"))
            catching {
                append(I.SRC_POP, I.SRC_POP)
                fail()
            }
            probe()
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf<Pair<String?, Int>>(SERVER to 1), snapshots)
    }

    @Test
    fun `the sources are rewound even when there is no room for the exception`() {
        val kit = BytecodeTestKit(Mcvm.create(objectStackSize = 1)).setUp()
        kit.function("inner()") {
            append(I.NULL_O)
            catching {
                op(I.SRC_WITHD, addStringPool("as @a"))
                append(0xFF)
            }
            append(I.RET)
        }
        kit.function {
            catching { call("inner()") }
            probe()
            append(I.RET)
        }
        // 内側の例外は Object スタックが一杯で捕捉できず、外側はその前の位置に戻るので捕捉できる
        kit.run()
        assertEquals(listOf<Pair<String?, Int>>(SERVER to 1), snapshots)
        // 内側の try（積む空きが無い）と外側の try の 2 回
        assertEquals(2, sources.calls.count { it == "rewind(1)" })
    }

    // --- Kotlin の入口（要件 4.3, 4.4, 5.4） ---

    @Test
    fun `an uncaught exception removes everything above the entry depth`() {
        kit.function {
            op(I.SRC_WITHD, addStringPool("as @a"))
            call(PUSH)
            op(I.SRC_WITHD, addStringPool("at @s"))
            fail()
        }
        kit.runFailing()
        assertEquals(1, sources.depth)
        assertEquals(SERVER, sources.currentSource)
    }

    @Test
    fun `the instruction limit and errors remove everything above the entry depth`() {
        val limited = BytecodeTestKit(Mcvm.create(maxInstruction = 100)).setUp()
        limited.function {
            op(I.SRC_WITHD, addStringPool("as @a"))
            call(PUSH)
            val loop = endAnchor()
            op(I.JMP, loop)
        }
        assertFailsWith<McvmInstructionLimitException> { limited.run() }
        assertEquals(1, sources.depth)

        val error = AssertionError("fatal")
        kit.native("error()") { throw error }
        kit.function {
            op(I.SRC_WITHD, addStringPool("as @a"))
            call(PUSH)
            call("error()")
        }
        assertSame(error, assertFailsWith<AssertionError> { kit.run() })
        assertEquals(1, sources.depth)
    }

    @Test
    fun `a native entry function is rewound too`() {
        kit.native("failing()") {
            sources.push("plain")
            throw IllegalStateException("native")
        }
        kit.runFailing("failing()")
        assertEquals(1, sources.depth)
        kit.run(PUSH)
        assertEquals(2, sources.depth, "正常に終われば pushSource の要素は残る")
    }

    @Test
    fun `a normal end removes only the remaining iterations`() {
        kit.function {
            op(I.SRC_WITHD, addStringPool("as @a"))
            call(PUSH)
            op(I.SRC_WITHD, addStringPool("at @s"))
            append(I.RET)
        }
        kit.run()
        assertEquals(2, sources.depth)
        assertEquals("plain", sources.currentSource)
    }

    @Test
    fun `ret to a vm function keeps the iterations`() {
        kit.function("open()") {
            op(I.SRC_WITHD, addStringPool("as @a"))
            append(I.RET)
        }
        kit.function {
            val end = createAnchor()
            call("open()")
            op(I.SRC_NEXT, end)
            probe()
            placeAnchor(end)
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf<Pair<String?, Int>>("alice" to 2), snapshots)
        assertEquals(1, sources.depth)
    }

    // --- 入れ子の呼び出し（要件 5.4, 6.6） ---

    @Test
    fun `no kotlin entry lets a nested call change the outer iteration`() {
        for (instruction in listOf(I.SRC_NEXT, I.SRC_POP)) {
            val name = McvmInstructionSet.nameOf(instruction)
            val entries = entries("steal()", "stealMethod()")
            for ((entry, call) in entries) {
                snapshots.clear()
                val kit = BytecodeTestKit().setUp()
                fun FrameImage.steal() {
                    if (instruction == I.SRC_NEXT) op(instruction, endAnchor()) else append(instruction)
                    append(I.RET)
                }
                kit.function("steal()") { steal() }
                kit.function("stealMethod()") { append(I.DROP_O); steal() }
                kit.native("nested()") {
                    val e = assertFailsWith<McvmRuntimeException>("$name by $entry") { kit.call() }
                    kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, name)
                }
                kit.function {
                    forEachSource("as @a") {
                        call("nested()")
                        probe()
                    }
                    append(I.RET)
                }
                kit.run()
                assertEquals(listOf<Pair<String?, Int>>("alice" to 2, "bob" to 2), snapshots, "$name by $entry")
                assertEquals(1, sources.depth)
            }
        }
    }

    @Test
    fun `every kotlin entry cleans up its own elements`() {
        for ((entry, call) in entries("leave()", "leaveMethod()")) {
            val kit = BytecodeTestKit().setUp()
            kit.function("leave()") {
                op(I.SRC_WITHD, addStringPool("at @s"))
                append(I.RET)
            }
            kit.function("leaveMethod()") {
                append(I.DROP_O)
                op(I.SRC_WITHD, addStringPool("at @s"))
                append(I.RET)
            }
            kit.confirm()
            kit.call()
            assertEquals(1, sources.depth, entry)
        }
    }

    @Test
    fun `a nested call iterates on its own and returns to the outer iteration`() {
        kit.function("inner(I)") {
            forEachSource("at @s") {
                probe()
                val end = createAnchor()
                append(I.SETF)
                op(I.JEL, end)
                fail()
                placeAnchor(end)
            }
            op(I.SRC_WITHD, addStringPool("at @s")) // 残したまま戻る
            append(I.RET)
        }
        kit.native("nested()") {
            vm.pushInt(0)
            vm.invokeStatic("test.Test", "inner(I)")
            vm.pushInt(1)
            assertFailsWith<McvmRuntimeException> { vm.invokeStatic("test.Test", "inner(I)") }
        }
        kit.function {
            forEachSource("as @a") {
                call("nested()")
                probe()
            }
            append(I.RET)
        }
        kit.run()
        val inner = "here" to 3
        assertEquals(listOf<Pair<String?, Int>>(inner, inner, "alice" to 2, inner, inner, "bob" to 2), snapshots)
        assertEquals(1, sources.depth)
    }

    @Test
    fun `a nested failure rewinds to its own entry before the outer try sees it`() {
        kit.function("inner()") {
            op(I.SRC_WITHD, addStringPool("at @s"))
            fail()
        }
        kit.native("nested()") {
            try {
                vm.invokeStatic("inner()")
            } finally {
                snapshots += sources.currentSource to sources.depth
            }
        }
        kit.function {
            catching {
                op(I.SRC_WITHD, addStringPool("as @a"))
                call(PUSH)
                call("nested()")
            }
            probe()
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf<Pair<String?, Int>>("plain" to 3, SERVER to 1), snapshots)
    }

    @Test
    fun `a class initializer is an entry of its own`() {
        val stealing = vm.createClass("test.Stealing")
        stealing.createClassInitializer().apply { append(I.SRC_POP, I.RET) }
        kit.native("f()", owner = stealing) {}
        val leaving = vm.createClass("test.Leaving")
        leaving.createClassInitializer().apply {
            op(I.SRC_WITHD, addStringPool("at @s"))
            append(I.RET)
        }
        kit.native("f()", owner = leaving) {}
        kit.function {
            forEachSource("at @s") {
                catching { op(I.FUN, addClassPool("^test.Stealing"), addSignaturePool("f()")) }
                probe()
                op(I.FUN, addClassPool("^test.Leaving"), addSignaturePool("f()"))
                probe()
            }
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf<Pair<String?, Int>>("here" to 2, "here" to 2), snapshots)
    }

    // --- 例外の内容（要件 5.6） ---

    @Test
    fun `rewinding keeps the exception object and its origin`() {
        val thrower = kit.function("thrower(^test.Test)") {
            op(I.SRC_WITHD, addStringPool("as @a"))
            append(I.THROW)
        }
        kit.function("rethrown(^test.Test)^test.Test") {
            catching(keepException = true) { call("thrower(^test.Test)") }
            append(I.RET)
        }
        kit.confirm()
        val thrown = kit.testClass.newInstance()
        val e = kit.runFailing("thrower(^test.Test)") { obj(thrown) }
        assertSame<McvmObject?>(thrown, e.exception)
        assertSame(thrower, e.originFunction)
        assertEquals(2, e.originPc)

        kit.run("rethrown(^test.Test)^test.Test") { obj(thrown) }
        // 引数の位置（呼び出し先が取り出し済み）の上に、例外オブジェクトが積まれる
        assertSame<McvmObject?>(thrown, kit.popObjects().last())
        assertSame(thrower, vm.originFunction)
        assertEquals(2, vm.originPc)
        assertEquals(1, sources.depth)
    }

    // --- 実行中の実行器の置き換え ---

    @Test
    fun `a source stack replaced during a call is rewound only to its depth at the replacement`() {
        val other = newSources("a", "b")
        kit.native("replace()") { vm.install(other) }
        kit.function("test(I)") {
            op(I.SRC_WITHD, addStringPool("as @a"))
            catching {
                call("replace()")
                op(I.SRC_WITHD, addStringPool("at @s"))
                fail()
            }
            call("record()")
            forEachSource("as @a") {} // 置き換えた後の source スタックでも反復できる
            op(I.SRC_WITHD, addStringPool("at @s"))
            val end = createAnchor()
            append(I.SETF)
            op(I.JEL, end)
            fail()
            placeAnchor(end)
            append(I.RET)
        }
        val depths = ArrayList<Int>()
        kit.native("record()") { depths += other.depth }
        for (failing in listOf(0, 1)) {
            vm.install(sources)
            if (failing == 0) kit.run("test(I)") { int(0) } else kit.runFailing("test(I)") { int(1) }
            assertEquals(1, sources.depth, "置き換える前の source スタックは入口の深さへ戻る")
            assertEquals(2, other.depth, "置き換えた後の source スタックは設置したときの深さへ戻る")
            assertEquals("b", other.currentSource)
        }
        assertEquals(listOf(2, 2), depths)
    }

    @Test
    fun `an executor replaced in a nested call does not break the outer call`() {
        val other = newSources("a", "b", "c")
        kit.function("inner()") {
            call("replace()")
            op(I.SRC_WITHD, addStringPool("at @s"))
            append(I.RET)
        }
        kit.native("replace()") { vm.install(other) }
        kit.native("nested()") { vm.invokeStatic("inner()") }
        kit.function {
            op(I.SRC_WITHD, addStringPool("as @a"))
            call("nested()")
            catching { append(I.SRC_POP) } // 前の source スタックの深さと比べない
            op(I.SRC_WITHD, addStringPool("at @s"))
            append(I.SRC_POP, I.RET)
        }
        kit.run()
        assertEquals(1, sources.depth)
        assertEquals(3, other.depth)
    }

    @Test
    fun `an executor removed during a call still cleans up the previous source stack`() {
        kit.native("remove()") { vm.commandExecutor = null }
        kit.function {
            catching {
                op(I.SRC_WITHD, addStringPool("as @a"))
                call("remove()")
                fail()
            }
            append(I.RET)
        }
        kit.run()
        assertEquals(1, sources.depth)
    }

    @Test
    fun `a source stack installed for the first time during a call is cleaned up`() {
        val late = newSources()
        vm.commandExecutor = null
        kit.native("install()") {
            vm.install(late)
            late.push(SERVER)
        }
        kit.function("test(I)") {
            call("install()")
            op(I.SRC_WITHD, addStringPool("as @a"))
            append(I.SETF)
            val end = createAnchor()
            op(I.JEL, end)
            fail()
            placeAnchor(end)
            append(I.RET)
        }
        kit.runFailing("test(I)") { int(1) }
        assertEquals(0, late.depth)
        vm.commandExecutor = null
        kit.run("test(I)") { int(0) }
        assertEquals(1, late.depth, "正常に終われば pushSource の要素は残る")
    }

    // --- 補助 ---

    /** [plain] を順に積んだ source スタック。 */
    private fun newSources(vararg plain: String) = FakeVmSourceStack().apply {
        plain.forEach(::push)
        expansions["as @a"] = listOf("alice", "bob")
        expansions["at @s"] = listOf("here")
    }

    private fun Mcvm.install(stack: FakeVmSourceStack) =
        installCommandExecutor(RecordingCommandExecutor(), { _, _ -> 0 }, stack)

    /** [sources] を設置し、[PROBE] と [PUSH] を登録する。 */
    private fun BytecodeTestKit.setUp(): BytecodeTestKit = apply {
        vm.install(sources)
        native(PROBE) { snapshots += sources.currentSource to sources.depth }
        native(PUSH) { sources.push("plain") }
    }

    /** Kotlin から VM の関数を呼び出すすべての方法。静的な入口は [static] を、レシーバーを取る入口は [method] を呼ぶ。 */
    private fun entries(static: String, method: String): List<Pair<String, BytecodeTestKit.() -> Unit>> = listOf(
        "invokeStatic(class name)" to { vm.invokeStatic("test.Test", static) },
        "invokeStatic(signature)" to { vm.invokeStatic(static) },
        "invokeStatic(class)" to { vm.invokeStatic(testClass, vm.signature(static)) },
        "invokeMethod(text)" to { vm.pushObject(testClass.newInstance()); vm.invokeMethod(method) },
        "invokeMethod(signature)" to { vm.pushObject(testClass.newInstance()); vm.invokeMethod(vm.signature(method)) },
        "McvmClass.invoke" to { testClass(static) },
        "McvmModel.invoke" to { testClass.findDeclared(vm.signature(static))?.let(vm::invoke) },
        "McvmObject.invoke" to { testClass.newInstance().let { vm.pushObject(it); it(method) } },
    )

    private companion object {
        /** 起点の source。 */
        const val SERVER = "server"

        /** 現在の source と深さを記録するネイティブ関数。 */
        const val PROBE = "probe()"

        /** `pushSource` に相当するネイティブ関数。 */
        const val PUSH = "push()"
    }

    private fun FrameImage.probe() = call(PROBE)
}

/** 命令 [op] とオペランド（可変長インデックス）を書き込む。 */
private fun FrameImage.op(op: Int, vararg indices: Int) {
    append(op)
    indices.forEach(::appendIndex)
}

/** テスト用のクラスの [signature] を呼ぶ命令を書き込む。 */
private fun FrameImage.call(signature: String) = op(I.FUN, addClassPool("^test.Test"), addSignaturePool(signature))

/** 組み込み例外（null 参照）を送出する命令を書き込む。 */
private fun FrameImage.fail() = append(I.NULL_O, I.THROW)

/** 現在の位置に置いたアンカーの番号。 */
private fun FrameImage.endAnchor(): Int = createAnchor().also(::placeAnchor)

/** 固定の修飾 [modifiers] で展開した source ごとに [body] をくり返す命令を書き込む。 */
private fun FrameImage.forEachSource(modifiers: String, body: FrameImage.() -> Unit) {
    val loop = createAnchor()
    val end = createAnchor()
    op(I.SRC_WITHD, addStringPool(modifiers))
    placeAnchor(loop)
    op(I.SRC_NEXT, end)
    body()
    op(I.JMP, loop)
    placeAnchor(end)
}

/** 例外テーブルの 1 項目（[index]）と、その範囲とハンドラーのアンカー。 */
private class SourceTry(val index: Int, val start: Int, val end: Int, val handler: Int)

/** 例外テーブルに項目を 1 つ登録する。アンカーは [catching] が置く。 */
private fun FrameImage.sourceTry(): SourceTry {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    return SourceTry(addExceptionHandler(start, end, handler), start, end, handler)
}

/** [body] を [entry] の `try` で囲み、起きた例外を捕捉して続ける命令を書き込む。[keepException] でなければ例外オブジェクトを捨てる。 */
private fun FrameImage.catching(
    entry: SourceTry = sourceTry(),
    keepException: Boolean = false,
    body: FrameImage.() -> Unit,
) {
    op(I.TRY, entry.index)
    placeAnchor(entry.start)
    body()
    placeAnchor(entry.end)
    placeAnchor(entry.handler)
    if (!keepException) append(I.DROP_O)
}
