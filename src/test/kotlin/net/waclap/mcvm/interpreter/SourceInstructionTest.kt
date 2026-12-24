// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * source の反復の命令 `src_with` / `src_withd` / `src_next` / `src_pop` のテスト
 * （vm-source-instructions 要件 1.1, 1.2, 1.6, 2.6–2.8, 3.1, 3.2, 3.4, 3.8, 3.9, 4.1, 4.2, 6.8）。
 *
 * 反復要素の状態は [FakeVmSourceStack] が持つ。実行中の状態は、バイトコードから呼ぶネイティブ関数 [PROBE] で記録する。
 */
class SourceInstructionTest {

    private val kit = BytecodeTestKit()
    private val vm get() = kit.vm
    private val sources = FakeVmSourceStack().apply {
        push(SERVER)
        expansions["as @a"] = listOf("alice", "bob")
        expansions["at @s"] = listOf("here")
        expansions["none"] = emptyList()
    }

    /** 経路で実行されたコマンドと、そのときの source。 */
    private val commands = ArrayList<Pair<String, String?>>()

    /** [PROBE] を呼んだ時点の状態。 */
    private data class Snapshot(val source: String?, val sourceDepth: Int, val frameDepth: Int, val stacks: List<Int>)

    private val snapshots = ArrayList<Snapshot>()

    init {
        vm.installCommandExecutor(
            RecordingCommandExecutor(),
            { command, _ -> commands += command to sources.currentSource; 0 },
            sources,
        )
        kit.native(PROBE) {
            snapshots += Snapshot(sources.currentSource, sources.depth, vm.frameDepth, kit.depths())
        }
    }

    /** 4 命令が source スタックに対して行った操作（実行順）。 */
    private val operations: List<String>
        get() = sources.calls.filter { it.startsWith("expand") || it == "advance" || it == "popIteration" }

    // --- 展開（要件 1.1, 1.2, 1.6） ---

    @Test
    fun `src_with expands the popped string as a dynamic one`() {
        kit.function("test(T)") {
            append(I.SRC_WITH)
            probe()
            append(I.SRC_POP, I.RET)
        }
        kit.run("test(T)") { string("below", "as @a") }
        assertEquals(listOf("expand(as @a, fixed=false)", "popIteration"), operations)
        assertEquals(listOf(SERVER to 2), snapshots.map { it.source to it.sourceDepth })
        assertEquals(listOf<String?>("below"), kit.popStrings())
        kit.assertDepths()
    }

    @Test
    fun `src_withd expands the string pool entry as a fixed one`() {
        kit.function {
            addStringPool("at @s")
            op(I.SRC_WITHD, addStringPool("as @a"))
            append(I.SRC_POP, I.RET)
        }
        kit.run()
        assertEquals(listOf("expand(as @a, fixed=true)", "popIteration"), operations)
        kit.assertDepths()
    }

    @Test
    fun `an expansion counts as one instruction regardless of its size`() {
        sources.expansions["many"] = List(1_000) { "s$it" }
        kit.function("dynamic(T)") { append(I.SRC_WITH, I.SRC_POP, I.RET) }
        kit.function("fixed()") {
            op(I.SRC_WITHD, addStringPool("many"))
            append(I.SRC_POP, I.RET)
        }
        kit.run("dynamic(T)") { string("many") }
        assertEquals(3, vm.instructionCount)
        kit.run("fixed()")
        assertEquals(3, vm.instructionCount)
    }

    // --- 反復（要件 3.1, 3.2, 3.4） ---

    @Test
    fun `the loop body runs once per source and then continues at the anchor`() {
        kit.function {
            forEachSource("as @a") { op(I.RUND, addStringPool("say hi")) }
            op(I.RUND, addStringPool("say end"))
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf<Pair<String, String?>>("say hi" to "alice", "say hi" to "bob", "say end" to SERVER), commands)
        assertEquals(1, sources.depth)
        // src_withd + (src_next, rund, jmp) × 2 + src_next + rund + ret
        assertEquals(10, vm.instructionCount)
    }

    @Test
    fun `an empty expansion jumps to the anchor without running the body`() {
        kit.function {
            forEachSource("none") { op(I.RUND, addStringPool("say hi")) }
            append(I.RET)
        }
        kit.run()
        assertTrue(commands.isEmpty())
        assertEquals(1, sources.depth)
        assertEquals(3, vm.instructionCount) // src_withd, src_next, ret
    }

    @Test
    fun `src_next continues right after a multi byte operand`() {
        kit.function("test()I") {
            repeat(300) { placeAnchor(createAnchor()) }
            val end = createAnchor()
            op(I.SRC_WITHD, addStringPool("at @s"))
            op(I.SRC_NEXT, end)
            append(I.PUSH_1, 1)
            op(I.SRC_NEXT, end)
            append(I.PUSH_1, 2) // 到達しない
            placeAnchor(end)
            append(I.RET)
        }
        kit.run("test()I")
        assertEquals(listOf(1), kit.popInts())
    }

    @Test
    fun `nested iterations keep the outer position`() {
        kit.function {
            forEachSource("as @a") {
                forEachSource("at @s") { op(I.RUND, addStringPool("inner")) }
                op(I.RUND, addStringPool("outer"))
            }
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf<Pair<String, String?>>("inner" to "here", "outer" to "alice", "inner" to "here", "outer" to "bob"), commands)
        assertEquals(1, sources.depth)
    }

    @Test
    fun `src_next changes neither the typed stacks nor the variables holders and call depth`() {
        val signature = "test(I;L;T;^test.Test;[I;[L;[T;[^test.Test)"
        kit.function(signature, varSize = 2, longHolderSize = 1) {
            append(I.PUSH_1, 7); op(I.STORE, 0)
            op(I.LONG, addLongPool(99L)); op(I.POP_L, 0); op(I.STORE, 1)
            op(I.SRC_WITHD, addStringPool("as @a"))
            probe()
            val loop = createAnchor()
            val end = createAnchor()
            placeAnchor(loop)
            op(I.SRC_NEXT, end)
            probe()
            op(I.JMP, loop)
            placeAnchor(end)
            probe()
            op(I.LOAD, 0); op(I.PUSH_L, 1)
            append(I.RET)
        }
        kit.confirm()
        val obj = kit.testClass.newInstance()
        val ints = intArrayOf(1)
        val longs = longArrayOf(2L)
        val texts = arrayOf<String?>("x")
        val objects = arrayOf<McvmObject?>(obj)
        kit.run(signature) {
            int(5); long(6L); string("s"); obj(obj)
            intArray(ints); longArray(longs); stringArray(texts); objectArray(objects)
        }
        assertEquals(listOf(SERVER, "alice", "bob", SERVER), snapshots.map { it.source })
        assertEquals(1, snapshots.map { it.stacks }.distinct().size, "stacks: $snapshots")
        assertEquals(listOf(1), snapshots.map { it.frameDepth }.distinct())
        assertEquals(listOf(5, 7), kit.popInts())
        assertEquals(listOf(6L, 99L), kit.popLongs())
        assertEquals(listOf<String?>("s"), kit.popStrings())
        assertSame(obj, kit.popObjects().single())
        assertSame(ints, vm.popIntArray())
        assertSame(longs, vm.popLongArray())
        assertSame(texts, vm.popStringArray())
        assertSame(objects, vm.popObjectArray())
        kit.assertDepths()
    }

    // --- 中断（要件 4.1） ---

    @Test
    fun `src_pop removes the iteration with or without remaining sources`() {
        kit.function {
            val end = createAnchor()
            op(I.SRC_WITHD, addStringPool("as @a")) // 1 度も切り替えていない
            append(I.SRC_POP)
            probe()
            op(I.SRC_WITHD, addStringPool("as @a")) // 残りがある
            op(I.SRC_NEXT, end)
            append(I.SRC_POP)
            probe()
            op(I.SRC_WITHD, addStringPool("at @s")) // 残りが無い
            op(I.SRC_NEXT, end)
            append(I.SRC_POP)
            probe()
            placeAnchor(end)
            append(I.RET)
        }
        kit.run()
        assertEquals(List(3) { SERVER to 1 }, snapshots.map { it.source to it.sourceDepth })
    }

    @Test
    fun `src_pop removes only the innermost iteration`() {
        kit.function {
            forEachSource("as @a") {
                op(I.SRC_WITHD, addStringPool("at @s"))
                append(I.SRC_POP)
                probe()
            }
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf("alice" to 2, "bob" to 2), snapshots.map { it.source to it.sourceDepth })
    }

    // --- 不正な使い方（要件 2.7, 2.8, 3.8, 3.9, 4.2） ---

    @Test
    fun `a null modifier string is NULL_POINTER and expands nothing`() {
        val fn = kit.function("test(T)") { append(I.PUSH_1, 1, I.SRC_WITH, I.RET) }
        val e = kit.runFailing("test(T)") { string(null) }
        kit.assertBuiltin(e, BuiltinExceptionKind.NULL_POINTER)
        e.assertOrigin(fn, 2)
        assertTrue(operations.isEmpty())
        assertEquals(1, sources.depth)
        // 実行器の有無より先に null を調べる（run と同じ）
        vm.commandExecutor = null
        kit.assertBuiltin(kit.runFailing("test(T)") { string(null) }, BuiltinExceptionKind.NULL_POINTER)
    }

    @Test
    fun `an out of range string pool index is INVALID_CODE and expands nothing`() {
        val fn = kit.function {
            addStringPool("as @a")
            append(I.PUSH_1, 1)
            op(I.SRC_WITHD, 1)
            append(I.RET)
        }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "string pool", "1")
        e.assertOrigin(fn, 2)
        assertTrue(operations.isEmpty())
    }

    @Test
    fun `an out of range anchor is INVALID_CODE before the iteration changes`() {
        // 次の source がある場合（分岐しない）と、無い場合（分岐する）
        for (modifiers in listOf("as @a", "none")) {
            snapshots.clear()
            sources.calls.clear()
            val signature = "test_${modifiers.length}()"
            val kit = kitSharingSources()
            val fn = kit.function(signature) {
                op(I.SRC_WITHD, addStringPool(modifiers)) // 0..1
                catching(BuiltinExceptionKind.INVALID_CODE) { op(I.SRC_NEXT, 50) }
                append(I.SRC_POP) // 反復要素は残っている
                op(I.SRC_NEXT, 50) // 反復要素が無くても、先にアンカーを調べる
                append(I.RET)
            }
            val e = kit.runFailing(signature)
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "anchor table", "50")
            assertSame(fn, e.originFunction)
            assertEquals(I.SRC_NEXT, fn.code[e.originPc].toInt() and 0xFF)
            assertEquals(listOf("expand($modifiers, fixed=true)", "popIteration"), operations)
        }
    }

    @Test
    fun `src_next and src_pop without an iteration on top are INVALID_CODE and change nothing`() {
        for (op in listOf(I.SRC_NEXT, I.SRC_POP)) {
            val name = McvmInstructionSet.nameOf(op)
            // pushSource に相当する要素が一番上（下に反復要素は無い）、空のスタック
            for (depth in listOf(1, 0)) {
                sources.rewind(depth)
                sources.calls.clear()
                val kit = kitSharingSources()
                val fn = kit.misuse(op)
                val e = kit.runFailing()
                kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, name)
                e.assertOrigin(fn, 2)
                assertTrue(operations.isEmpty(), name)
                assertEquals(depth, sources.depth, name)
            }
            sources.push(SERVER)
        }
    }

    @Test
    fun `an element pushed on top of an iteration hides it from src_next and src_pop`() {
        for (op in listOf(I.SRC_NEXT, I.SRC_POP)) {
            sources.calls.clear()
            val kit = kitSharingSources()
            kit.native("push()") { sources.push("plain") }
            kit.function {
                op(I.SRC_WITHD, addStringPool("as @a"))
                op(I.FUN, addClassPool("^test.Test"), addSignaturePool("push()"))
                if (op == I.SRC_NEXT) op(op, endAnchor()) else append(op)
                append(I.RET)
            }
            kit.assertBuiltin(kit.runFailing(), BuiltinExceptionKind.INVALID_CODE, McvmInstructionSet.nameOf(op))
            assertEquals(listOf("expand(as @a, fixed=true)"), operations)
            sources.rewind(1)
        }
    }

    @Test
    fun `src_next and src_pop without a source stack are INVALID_CODE`() {
        for (op in listOf(I.SRC_NEXT, I.SRC_POP)) {
            for (executor in listOf(null, RecordingCommandExecutor())) {
                val kit = BytecodeTestKit()
                kit.vm.commandExecutor = executor
                val fn = kit.misuse(op)
                val e = kit.runFailing()
                kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, McvmInstructionSet.nameOf(op))
                e.assertOrigin(fn, 2)
            }
        }
    }

    // --- 実行器なし・未対応の実行器（要件 2.6, 6.8） ---

    @Test
    fun `without an executor the failure is the same as that of run`() {
        kit.function("run(T)") { append(I.RUN, I.RET) }
        kit.function("with(T)") { append(I.SRC_WITH, I.RET) }
        kit.function("withd()") { op(I.SRC_WITHD, addStringPool("as @a")); append(I.RET) }
        vm.commandExecutor = null
        val run = kit.runFailing("run(T)") { string("as @a") }
        kit.assertBuiltin(run, BuiltinExceptionKind.COMMAND, "no command executor")
        for (e in listOf(kit.runFailing("with(T)") { string("as @a") }, kit.runFailing("withd()"))) {
            assertEquals(run.exceptionClassName, e.exceptionClassName)
            assertEquals(run.exceptionMessage, e.exceptionMessage)
            assertEquals(0, e.originPc)
        }
    }

    @Test
    fun `an executor without a source stack fails with COMMAND saying it is unsupported`() {
        kit.function("with(T)") { append(I.SRC_WITH, I.RET) }
        kit.function("withd()") { op(I.SRC_WITHD, addStringPool("as @a")); append(I.RET) }
        val executor = RecordingCommandExecutor()
        val installations = listOf<() -> Unit>(
            { vm.commandExecutor = executor },
            { vm.installCommandExecutor(executor) { _, _ -> 0 } },
        )
        for (install in installations) {
            install()
            for (e in listOf(kit.runFailing("with(T)") { string("as @a") }, kit.runFailing("withd()"))) {
                kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "does not support", "as @a")
                assertEquals(0, e.originPc)
            }
        }
        assertTrue(executor.commands.isEmpty())
        assertTrue(operations.isEmpty())
    }

    // --- 展開の失敗の変換（run と同じ規則） ---

    @Test
    fun `an expansion failure becomes COMMAND at the instruction and pushes nothing`() {
        val fn = kit.function("test(T)") { append(I.PUSH_1, 1, I.SRC_WITH, I.RET) }
        sources.expandFailure = McvmCommandException("bad modifiers")
        val e = kit.runFailing("test(T)") { string("as @a") }
        kit.assertBuiltin(e, BuiltinExceptionKind.COMMAND, "as @a", "bad modifiers")
        e.assertOrigin(fn, 2)
        sources.expandFailure = IllegalArgumentException("broken")
        kit.assertBuiltin(
            kit.runFailing("test(T)") { string("as @a") },
            BuiltinExceptionKind.COMMAND, "IllegalArgumentException", "broken",
        )
        assertEquals(1, sources.depth)
    }

    @Test
    fun `an empty source stack is COMMAND`() {
        sources.rewind(0)
        kit.function { op(I.SRC_WITHD, addStringPool("as @a")); append(I.RET) }
        kit.assertBuiltin(kit.runFailing(), BuiltinExceptionKind.COMMAND, "no command source")
        assertEquals(0, sources.depth)
    }

    @Test
    fun `every failure can be caught by the exception table`() {
        kit.function {
            catching(BuiltinExceptionKind.COMMAND) { op(I.SRC_WITHD, addStringPool("unknown")) }
            catching(BuiltinExceptionKind.NULL_POINTER) { append(I.NULL_T, I.SRC_WITH) }
            catching(BuiltinExceptionKind.INVALID_CODE) { op(I.SRC_WITHD, 100) }
            catching(BuiltinExceptionKind.INVALID_CODE) { op(I.SRC_NEXT, 0) }
            catching(BuiltinExceptionKind.INVALID_CODE) { append(I.SRC_POP) }
            append(I.RET)
        }
        kit.run()
        assertEquals(1, sources.depth)
        kit.assertDepths()
    }

    @Test
    fun `exceptions of the same vm keep their object and those of another vm become COMMAND`() {
        kit.function { op(I.SRC_WITHD, addStringPool("as @a")); append(I.RET) }
        kit.confirm()
        val own = vm.builtins.create(BuiltinExceptionKind.CLASS_CAST, "own")
        sources.expandFailure = NativeThrow(vm, own)
        assertSame(own, kit.runFailing().exception)
        sources.expandFailure = McvmRuntimeException("nested", own, null, null, null, -1, vm = vm)
        assertSame(own, kit.runFailing().exception)

        val other = Mcvm.create()
        sources.expandFailure = McvmInstructionLimitException(5, other)
        kit.assertBuiltin(kit.runFailing(), BuiltinExceptionKind.COMMAND, "instruction limit exceeded")
    }

    @Test
    fun `errors and the instruction limit of the same vm pass through`() {
        kit.function { op(I.SRC_WITHD, addStringPool("as @a")); append(I.RET) }
        val error = AssertionError("fatal")
        sources.expandFailure = error
        assertSame(error, assertFailsWith<AssertionError> { kit.run() })
        val limit = McvmInstructionLimitException(5, vm)
        sources.expandFailure = limit
        assertSame(limit, assertFailsWith<McvmInstructionLimitException> { kit.run() })
    }

    // --- 補助 ---

    /** [sources] を設置した別の VM のキット（関数を登録し直すテスト用）。 */
    private fun kitSharingSources(): BytecodeTestKit = BytecodeTestKit().also {
        it.vm.installCommandExecutor(RecordingCommandExecutor(), { _, _ -> 0 }, sources)
    }

    /** `push_1` の後（位置 2）で [op] を実行する関数を登録する。 */
    private fun BytecodeTestKit.misuse(op: Int): FrameImage = function {
        append(I.PUSH_1, 1)
        if (op == I.SRC_NEXT) op(op, endAnchor()) else append(op)
        append(I.RET)
    }

    private fun McvmRuntimeException.assertOrigin(function: FrameImage, pc: Int) {
        assertSame(function, originFunction)
        assertEquals(pc, originPc)
    }

    private companion object {
        /** 起点の source。 */
        const val SERVER = "server"

        /** 実行中の状態を記録するネイティブ関数。 */
        const val PROBE = "probe()"
    }

    /** [PROBE] を呼ぶ命令を書き込む。 */
    private fun FrameImage.probe() = op(I.FUN, addClassPool("^test.Test"), addSignaturePool(PROBE))
}

/** 命令 [op] とオペランド（可変長インデックス）を書き込む。 */
private fun FrameImage.op(op: Int, vararg indices: Int) {
    append(op)
    indices.forEach(::appendIndex)
}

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

/** [body] が [kind] の組み込み例外で終わることを確かめる命令を書き込む。例外が起きないか、種類が違えば VM の外へ例外が出る。 */
private fun FrameImage.catching(kind: BuiltinExceptionKind, body: FrameImage.() -> Unit) {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    op(I.TRY, addExceptionHandler(start, end, handler))
    placeAnchor(start)
    body()
    placeAnchor(end)
    append(0xFF) // 例外が起きなければ未定義の命令で失敗させる
    placeAnchor(handler)
    op(I.CHECKCHILD, addClassPool("^" + kind.className))
}
