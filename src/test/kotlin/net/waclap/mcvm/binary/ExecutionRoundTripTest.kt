// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.BuiltinExceptionKind
import net.waclap.mcvm.interpreter.CommandFailureKind
import net.waclap.mcvm.interpreter.FakeVmSourceStack
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmCommandException
import net.waclap.mcvm.interpreter.McvmCommandExecutor
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.ClassInitState
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmInstance
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.NativeProcess
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 実行結果の往復のテスト（要件 1.2, 7.4, 7.5, 9.10）。
 *
 * vm-interpreter の [Mcvm] に関数を登録して確定し、テストで作成したクラスだけを明示して書き出す。
 * 新しい [Mcvm] に同じネイティブ処理を結び付けて読み込み・確定し、同じ引数で呼んだときの型別スタックの値と
 * 実行時例外の有無（例外クラス名）が書き出し元と一致することを確かめる。
 * source を切り替える命令（vm-source-instructions 要件 6.10）は、コマンドを実行した source の並びも比べる。
 * 失敗を保護するコマンド命令は、成功・保護した失敗・保護しない失敗のそれぞれで、実行したコマンドの並びも比べる。
 *
 * このファイルだけが `net.waclap.mcvm.interpreter` に依存する（テスト時のみの依存）。
 */
class ExecutionRoundTripTest {
    /** 書き出し元と読み込み先の、どちらも確定済みでまだ何も実行していない VM の組。 */
    private class RoundTrip(binder: NativeBinder = BINDER, build: (Mcvm) -> List<McvmClass> = ::buildClasses) {
        val source: Mcvm = Mcvm.create()
        val created: List<McvmClass> = build(source)
        val bytes: ByteArray
        val loaded: Mcvm = Mcvm.create()
        val loadedClasses: List<McvmClass>

        init {
            source.confirm()
            // 組み込み例外クラスを含めないよう、書き出すクラスは常に明示する
            bytes = McvmBinaryWriter.write(source, created)
            loadedClasses = McvmBinaryReader.read(loaded, bytes, binder)
            loaded.confirm()
        }

        /** 両 VM で同じ呼び出しを行い、結果の組を返す。 */
        fun both(className: String, signature: String, args: Mcvm.() -> Unit = {}): Pair<Outcome, Outcome> =
            source.outcome(className, signature, args) to loaded.outcome(className, signature, args)
    }

    /**
     * 1 回の呼び出しの結果。
     *
     * @property stacks 呼び出し後に 8 種の型別スタックに残った値（[StackType] の宣言順、各スタックは底から順）。
     *   配列は内容の一覧、オブジェクトはクラス名で表す。
     * @property failure 捕捉されずに VM の外へ出た例外のクラス名。正常に戻ったなら null。
     */
    private data class Outcome(val stacks: List<List<Any?>>, val failure: String?)

    // ---- 関数の実行結果 ----

    @Test
    fun `loaded classes are exactly the classes created by the test`() {
        val trip = RoundTrip()

        assertEquals(CLASS_NAMES, trip.created.map { it.name })
        assertEquals(CLASS_NAMES, trip.loadedClasses.map { it.name })
        assertTrue(trip.loaded.isConfirmed)
    }

    @Test
    fun `every function leaves the same stack values in both VMs`() {
        val trip = RoundTrip()
        val cases = listOf(
            Case(MAIN, "sumSquares(I)I", { pushInt(4) }, expect(ints = listOf(30))),
            Case(MAIN, "sumSquares(I)I", { pushInt(0) }, expect(ints = listOf(0))),
            Case(MAIN, "max(I;I)I", { pushInt(3); pushInt(9) }, expect(ints = listOf(9))),
            Case(MAIN, "max(I;I)I", { pushInt(12); pushInt(-5) }, expect(ints = listOf(12))),
            Case(MAIN, "scale(L;I)L", { pushLong(5_000_000_000L); pushInt(3) }, expect(longs = listOf(15_000_000_000L))),
            Case(MAIN, "greet(T)T", { pushString("世界") }, expect(strings = listOf("Hello, 世界"))),
            Case(MAIN, "calls(I)I", { pushInt(3) }, expect(ints = listOf(24))),
            Case(MAIN, "virtual(I)I;^$SHAPE", { pushInt(0) }, expect(ints = listOf(1), objects = listOf(SHAPE))),
            Case(MAIN, "virtual(I)I;^$SHAPE", { pushInt(1) }, expect(ints = listOf(4), objects = listOf(SQUARE))),
            Case(MAIN, "safeDiv(I;I)I", { pushInt(7); pushInt(2) }, expect(ints = listOf(3))),
            Case(MAIN, "safeDiv(I;I)I", { pushInt(7); pushInt(0) }, expect(ints = listOf(-1))),
            Case(MAIN, "check(I)I", { pushInt(5) }, expect(ints = listOf(5))),
            Case(MAIN, "useNative(I)I", { pushInt(20) }, expect(ints = listOf(41))),
        )

        for (case in cases) {
            val (fromSource, fromLoaded) = trip.both(case.className, case.signature, case.args)
            assertEquals(case.expected, fromSource, "source: ${case.signature}")
            assertEquals(fromSource, fromLoaded, "loaded: ${case.signature}")
        }
    }

    @Test
    fun `an uncaught exception occurs in both VMs with the same class and leaves the stacks clean`() {
        val trip = RoundTrip()

        val (fromSource, fromLoaded) = trip.both(MAIN, "check(I)I") { pushInt(1); pushInt(-1) }

        // 引数より下に積んでいた値だけが残る
        assertEquals(expect(ints = listOf(1), failure = OOPS), fromSource)
        assertEquals(fromSource, fromLoaded)
    }

    @Test
    fun `a builtin exception thrown outside a try occurs in both VMs`() {
        val trip = RoundTrip()

        val (fromSource, fromLoaded) = trip.both(MAIN, "divide(I;I)I") { pushInt(1); pushInt(0) }

        assertEquals(expect(failure = BuiltinExceptionKind.ARITHMETIC.className), fromSource)
        assertEquals(fromSource, fromLoaded)
    }

    // ---- クラス初期化子 ----

    @Test
    fun `the first call reading members set by a normal initializer returns the same values`() {
        val trip = RoundTrip()
        assertEquals(0, trip.loaded.clazz(NORMAL_INIT).getInt(0)) // 初回の呼び出しまでは初期化子が走らない

        val (fromSource, fromLoaded) = trip.both(NORMAL_INIT, "read()I;T")

        assertEquals(expect(ints = listOf(42), strings = listOf("ready")), fromSource)
        assertEquals(fromSource, fromLoaded)
        assertSame(ClassInitState.INITIALIZED, trip.loaded.clazz(NORMAL_INIT).initState)
    }

    @Test
    fun `the first call reading members set by a native initializer returns the same values`() {
        val trip = RoundTrip()
        assertEquals(0L, trip.loaded.clazz(NATIVE_INIT).getLong(0)) // 初回の呼び出しまでは初期化子が走らない

        val (fromSource, fromLoaded) = trip.both(NATIVE_INIT, "read()L;T")

        assertEquals(expect(longs = listOf(7L), strings = listOf("native")), fromSource)
        assertEquals(fromSource, fromLoaded)
        assertSame(ClassInitState.INITIALIZED, trip.loaded.clazz(NATIVE_INIT).initState)
    }

    @Test
    fun `a class whose initializer throws fails in both VMs on the first and later calls`() {
        val trip = RoundTrip()

        val (firstSource, firstLoaded) = trip.both(BAD_INIT, "value()I")
        val (secondSource, secondLoaded) = trip.both(BAD_INIT, "value()I")

        val expected = expect(failure = BuiltinExceptionKind.CLASS_INIT.className)
        assertEquals(expected, firstSource)
        assertEquals(firstSource, firstLoaded)
        assertEquals(expected, secondSource)
        assertEquals(secondSource, secondLoaded)
    }

    // ---- source を切り替える命令（vm-source-instructions 要件 6.10） ----

    @Test
    fun `functions with source instructions behave the same in both VMs`() {
        val trip = RoundTrip(build = ::buildSourceClasses)
        val fromSource = SourceObserver(trip.source)
        val fromLoaded = SourceObserver(trip.loaded)
        val inner = listOf("at-1:inner", "at-2:inner")
        val cases = listOf(
            // bob で break するので carol には進まない。at-2 の失敗は内側の try が捕捉し、反復は続く
            SourceCase(
                "each(T)I", "as @a", expect(ints = listOf(210)),
                listOf("alice:outer") + inner + "alice:stop" + "bob:outer" + inner + "bob:stop" + "server:after",
            ),
            // 最後まで反復して終わる
            SourceCase(
                "each(T)I", "as @s", expect(ints = listOf(105)),
                listOf("carol:outer") + inner + "carol:stop" + "server:after",
            ),
            // 対象なし
            SourceCase("each(T)I", "as @none", expect(ints = listOf(0)), listOf("server:after")),
            // 反復の本体の失敗を外側の try が捕捉し、起点の source へ巻き戻す
            SourceCase("each(T)I", "as @e", expect(ints = listOf(-1)), listOf("zombie:outer", "server:handler")),
            // 展開の失敗
            SourceCase("each(T)I", "bad", expect(ints = listOf(-1)), listOf("server:handler")),
            // 捕捉されない失敗
            SourceCase(
                "uncaught(T)", "as @e", expect(failure = BuiltinExceptionKind.COMMAND.className), listOf("zombie:outer"),
            ),
        )

        for (case in cases) {
            val label = "${case.signature} ${case.modifiers}"
            val expected = fromSource.observe(case)
            assertEquals(case.expected, expected.outcome, "source: $label")
            assertEquals(case.commands, expected.commands, "source: $label")
            assertEquals(listOf("server"), expected.remaining, "source: $label")
            assertEquals(expected, fromLoaded.observe(case), "loaded: $label")
        }
    }

    // ---- 失敗を保護するコマンド命令 ----

    @Test
    fun `functions with safe command instructions behave the same in both VMs`() {
        val trip = RoundTrip(build = ::buildSafeClasses)
        val dynamic = listOf("seval" to false, "srun" to false)
        val single = dynamic + listOf("srund" to true, "sevald" to true)
        val all = single + listOf("all-1" to true, "all-2" to true, "all-3" to true)
        val commandFailure = expect(failure = BuiltinExceptionKind.COMMAND.className)
        val cases = listOf(
            SafeCase("success", expect(ints = listOf(11, 22)), all),
            // 保護した失敗では、結果を積む命令だけが 0 を積み、残りの命令とコマンドを続ける
            SafeCase("every command fails", expect(ints = listOf(0, 0)), all, failing = all.map { it.first }.toSet()),
            SafeCase("srunall continues", expect(ints = listOf(11, 22)), all, failing = setOf("all-2")),
            // 保護しない失敗は例外になり、残りを実行しない
            SafeCase("srunall stops", commandFailure, all.dropLast(1), rejected = setOf("all-2")),
            SafeCase("srun is rejected", commandFailure, dynamic, rejected = setOf("srun")),
        )

        for (case in cases) {
            val (fromSource, sourceCommands) = trip.source.observeSafe(case)
            val (fromLoaded, loadedCommands) = trip.loaded.observeSafe(case)
            assertEquals(case.expected, fromSource, "source: ${case.label}")
            assertEquals(case.commands, sourceCommands, "source: ${case.label}")
            assertEquals(fromSource, fromLoaded, "loaded: ${case.label}")
            assertEquals(sourceCommands, loadedCommands, "loaded: ${case.label}")
            assertEquals(trip.source.instructionCount, trip.loaded.instructionCount, "instructions: ${case.label}")
        }
    }

    // ---- 明示しない書き出しの扱い ----

    @Test
    fun `writing the default class list includes builtins and cannot be read into a new Mcvm`() {
        val source = Mcvm.create()
        buildClasses(source)
        source.confirm()
        val bytes = McvmBinaryWriter.write(source)
        val target = Mcvm.create()
        val before = target.classes.map { it.name }

        val e = assertFailsWith<McvmBinaryFormatException> { McvmBinaryReader.read(target, bytes, BINDER) }

        assertSame(BinaryFormatError.DUPLICATE_CLASS, e.error)
        assertEquals(before, target.classes.map { it.name })
    }

    // ---- 補助 ----

    /** 1 つの呼び出しの確認内容。 */
    private class Case(
        val className: String,
        val signature: String,
        val args: Mcvm.() -> Unit,
        val expected: Outcome,
    )

    /** source を切り替える関数の 1 回の呼び出しの確認内容。[commands] は `"source:コマンド"` の実行順。 */
    private class SourceCase(
        val signature: String,
        val modifiers: String,
        val expected: Outcome,
        val commands: List<String>,
    )

    /**
     * 失敗を保護するコマンド命令の関数の 1 回の呼び出しの確認内容。
     *
     * @property commands 実行するコマンドと、固定の文字列かどうかの組（実行順）。
     * @property failing 実行の失敗（保護する）にするコマンド。
     * @property rejected 実行前の拒否（保護しない）にするコマンド。
     */
    private class SafeCase(
        val label: String,
        val expected: Outcome,
        val commands: List<Pair<String, Boolean>>,
        val failing: Set<String> = emptySet(),
        val rejected: Set<String> = emptySet(),
    )

    /**
     * source を切り替える関数の 1 回の呼び出しで観測した内容。
     *
     * @property commands 実行したコマンドと、そのときの source。
     * @property operations source スタックへの操作（固定の修飾文字列かどうかと、巻き戻しの深さを含む）。
     * @property remaining 呼び出し後に source スタックに残った要素の source（上から順）。
     * @property instructions 実行した命令数。
     */
    private data class SourceObservation(
        val outcome: Outcome,
        val commands: List<String>,
        val operations: List<String>,
        val remaining: List<String?>,
        val instructions: Long,
    )

    /** [vm] に文字列を source とする実行器を設置し、呼び出しごとの動作を観測する。 */
    private class SourceObserver(private val vm: Mcvm) {
        /** 起点の `server` だけを積んだ source スタックで [case] を実行する。 */
        fun observe(case: SourceCase): SourceObservation {
            val sources = FakeVmSourceStack().apply {
                push("server")
                expansions += EXPANSIONS
            }
            val commands = ArrayList<String>()
            val executor = McvmCommandExecutor { command ->
                val call = "${sources.currentSource}:$command"
                commands += call
                if (call in FAILING_CALLS) throw McvmCommandException("failed: $call")
                COMMAND_RESULTS[call] ?: 0
            }
            vm.installCommandExecutor(executor, { command, _ -> executor.execute(command) }, sources)
            val outcome = vm.outcome(SOURCES, case.signature) { pushString(case.modifiers) }
            val instructions = vm.instructionCount.toLong()
            val operations = sources.calls.toList()
            val remaining = List(sources.depth) { sources.currentSource.also { sources.rewind(sources.depth - 1) } }
            return SourceObservation(outcome, commands, operations, remaining, instructions)
        }
    }

    private companion object {
        const val MAIN = "rt.Main"
        const val SHAPE = "rt.Shape"
        const val SQUARE = "rt.Square"
        const val OOPS = "rt.Oops"
        const val NORMAL_INIT = "rt.NormalInit"
        const val NATIVE_INIT = "rt.NativeInit"
        const val BAD_INIT = "rt.BadInit"
        const val SOURCES = "rt.Sources"
        const val SAFE = "rt.Safe"

        /** 修飾文字列ごとの展開の結果。`bad` は登録しない（展開に失敗する）。 */
        val EXPANSIONS = mapOf(
            "as @a" to listOf("alice", "bob", "carol"),
            "as @s" to listOf("carol"),
            "as @none" to emptyList(),
            "as @e" to listOf("zombie", "alice"),
            "at @s" to listOf("at-1", "at-2"),
        )

        /** 失敗させるコマンド（`"source:コマンド"`）。 */
        val FAILING_CALLS = setOf("at-2:inner", "zombie:outer")

        /** 0 以外を返すコマンドの結果。 */
        val COMMAND_RESULTS = mapOf("at-1:inner" to 5, "bob:stop" to 1)

        /** 失敗を保護するコマンド命令のうち、結果を積む命令のコマンドの結果。 */
        val SAFE_RESULTS = mapOf("seval" to 11, "sevald" to 22)

        /** テストで作成するクラスの名前（作成順）。 */
        val CLASS_NAMES = listOf(MAIN, SHAPE, SQUARE, OOPS, NORMAL_INIT, NATIVE_INIT, BAD_INIT)

        /** `rt.Main.twice(I)I` の処理。両 VM で同じインスタンスを使う。 */
        val TWICE = NativeProcess { vm -> vm.pushInt(vm.popInt() * 2) }

        /** `rt.NativeInit` のネイティブの初期化子の処理。両 VM で同じインスタンスを使う。 */
        val NATIVE_INITIALIZER = NativeProcess { vm ->
            val cls = vm.clazz(NATIVE_INIT)
            cls[0] = 7L
            cls[1] = "native"
        }

        /** 読み込み先に、書き出し元と同じ処理を結び付ける対応付け。 */
        val BINDER: NativeBinder = NativeBinder.fromMap(
            mapOf(
                (MAIN to "twice(I)I") to TWICE,
                (NATIVE_INIT to NativeBinder.CLASS_INITIALIZER) to NATIVE_INITIALIZER,
            ),
        )

        /** 期待する [Outcome] を作る。指定しないスタックは空。 */
        fun expect(
            ints: List<Int> = emptyList(),
            longs: List<Long> = emptyList(),
            strings: List<String?> = emptyList(),
            objects: List<String?> = emptyList(),
            failure: String? = null,
        ): Outcome = Outcome(
            listOf(ints, longs, strings, objects, emptyList(), emptyList(), emptyList(), emptyList()),
            failure,
        )

        fun McvmModel.clazz(name: String): McvmClass = checkNotNull(findClass(name)) { "class $name is not registered" }

        /** [args] を積んで [className] の [signature] を呼び、スタックに残った値をすべて取り出して結果にする。 */
        fun Mcvm.outcome(className: String, signature: String, args: Mcvm.() -> Unit): Outcome {
            args()
            val failure = try {
                invokeStatic(className, signature)
                null
            } catch (e: McvmRuntimeException) {
                e.exceptionClassName ?: "<no exception object: ${e.message}>"
            }
            return Outcome(StackType.entries.map { drain(it) }, failure)
        }

        /** [case] のとおりに失敗する実行器を設定して `rt.Safe` の関数を呼び、結果と、実行したコマンドの並びを返す。 */
        fun Mcvm.observeSafe(case: SafeCase): Pair<Outcome, List<Pair<String, Boolean>>> {
            val commands = ArrayList<Pair<String, Boolean>>()
            installCommandExecutor({ error("the route must be used") }, { command, fixed ->
                commands += command to fixed
                when (command) {
                    in case.failing -> {
                        pushInt(99) // 保護したときに取り除かれる値
                        throw McvmCommandException("failed: $command")
                    }
                    in case.rejected ->
                        throw McvmCommandException.lightweight("rejected: $command", kind = CommandFailureKind.REJECTED)
                    else -> SAFE_RESULTS[command] ?: 0
                }
            })
            val outcome = outcome(SAFE, "safe(T;T)I;I") { pushString("srun"); pushString("seval") }
            return outcome to commands
        }

        /** [type] のスタックの値をすべて取り出し、底から順の比較できる値の一覧にする。 */
        fun Mcvm.drain(type: StackType): List<Any?> = List(stackDepth(type)) {
            when (type) {
                StackType.INT -> popInt()
                StackType.LONG -> popLong()
                StackType.STRING -> popString()
                StackType.OBJECT -> popObject().describe()
                StackType.INT_ARRAY -> popIntArray()?.toList()
                StackType.LONG_ARRAY -> popLongArray()?.toList()
                StackType.STRING_ARRAY -> popStringArray()?.toList()
                StackType.OBJECT_ARRAY -> popObjectArray()?.map { it.describe() }
            }
        }.asReversed()

        /** オブジェクトを比較できる値（クラス名）にする。 */
        fun McvmObject?.describe(): String? = when (this) {
            null -> null
            is McvmInstance -> mcvmClass.name
            else -> javaClass.name
        }

        /** 命令 [op] とオペランド（可変長インデックス）を書き込む。 */
        fun FrameImage.op(op: Int, vararg indices: Int) {
            append(op)
            indices.forEach(::appendIndex)
        }

        /** `push_4` で Int [value] を積む命令を書き込む。 */
        fun FrameImage.constInt(value: Int) {
            append(I.PUSH_4)
            appendConst4(value)
        }

        /** 文字列プールに [value] を足し、`string` で積む命令を書き込む。 */
        fun FrameImage.constText(value: String) = op(I.STRING, addStringPool(value))

        /** [className] の静的関数 [signature] を `fun` で呼ぶ命令を書き込む。 */
        fun FrameImage.call(className: String, signature: String) =
            op(I.FUN, addClassPool("^$className"), addSignaturePool(signature))

        /** [className] のインスタンスを引数なしのコンストラクターで作って積む命令を書き込む。 */
        fun FrameImage.create(className: String) =
            op(I.INIT, addClassPool("^$className"), addSignaturePool("()"))

        /** Int スタックの上 2 つを比べ、[cond] が成り立てば [target] へ分岐する命令を書き込む。 */
        fun FrameImage.jumpIf(cond: Int, target: Int) {
            append(I.ICMP, cond, I.SETF)
            op(I.JIF, target)
        }

        /** 固定コマンドの命令 [op]（`rund` / `evald`）を書き込む。 */
        fun FrameImage.command(op: Int, command: String) = op(op, addStringPool(command))

        /**
         * source を切り替える 4 命令と、反復の内側・外側の `try` を含むクラスを [vm] に登録する。
         *
         * `each(T)I` は次の処理と同じ（引数は外側の動的な修飾文字列）。
         * ```
         * try {
         *     with (引数) { outer; with ("at @s") { try { n += inner } catch { n += 100 } }; if (stop == 1) break }
         *     after; return n
         * } catch { handler; return -1 }
         * ```
         */
        fun buildSourceClasses(vm: Mcvm): List<McvmClass> {
            val sources = vm.createClass(SOURCES)
            sources.createNormalFun("each(T)I", varSize = 2, stringHolderSize = 1).apply {
                val outerStart = createAnchor()
                val outerEnd = createAnchor()
                val outerHandler = createAnchor()
                val innerStart = createAnchor()
                val innerEnd = createAnchor()
                val innerHandler = createAnchor()
                // 例外テーブルは登録順に探すので、内側を先に登録する
                val innerTry = addExceptionHandler(innerStart, innerEnd, innerHandler)
                val outerTry = addExceptionHandler(outerStart, outerEnd, outerHandler)
                val outerLoop = createAnchor()
                val innerLoop = createAnchor()
                val innerDone = createAnchor()
                val breakOuter = createAnchor()
                val outerDone = createAnchor()

                op(I.POP_T, 0); op(I.STORE, 1)
                constInt(0); op(I.STORE, 0)
                op(I.TRY, outerTry)
                placeAnchor(outerStart)
                op(I.PUSH_T, 1)
                append(I.SRC_WITH)
                placeAnchor(outerLoop)
                op(I.SRC_NEXT, outerDone)
                command(I.RUND, "outer")
                command(I.SRC_WITHD, "at @s")
                placeAnchor(innerLoop)
                op(I.SRC_NEXT, innerDone)
                op(I.TRY, innerTry)
                placeAnchor(innerStart)
                command(I.EVALD, "inner")
                op(I.LOAD, 0); append(I.IADD); op(I.STORE, 0)
                op(I.TRYEND, innerTry)
                placeAnchor(innerEnd)
                op(I.JMP, innerLoop)
                placeAnchor(innerHandler)
                append(I.DROP_O)
                op(I.LOAD, 0); constInt(100); append(I.IADD); op(I.STORE, 0)
                op(I.JMP, innerLoop)
                placeAnchor(innerDone)
                command(I.EVALD, "stop"); constInt(1); jumpIf(I.FE, breakOuter)
                op(I.JMP, outerLoop)
                placeAnchor(breakOuter)
                append(I.SRC_POP)
                placeAnchor(outerDone)
                command(I.RUND, "after")
                op(I.TRYEND, outerTry)
                placeAnchor(outerEnd)
                op(I.LOAD, 0)
                append(I.RET)
                placeAnchor(outerHandler)
                append(I.DROP_O)
                command(I.RUND, "handler")
                constInt(-1)
                append(I.RET)
            }
            // 反復の本体の失敗を捕捉しない
            sources.createNormalFun("uncaught(T)").apply {
                val loop = createAnchor()
                val end = createAnchor()
                append(I.SRC_WITH)
                placeAnchor(loop)
                op(I.SRC_NEXT, end)
                command(I.RUND, "outer")
                op(I.JMP, loop)
                placeAnchor(end)
                append(I.RET)
            }
            return listOf(sources)
        }

        /**
         * 失敗を保護する 5 命令を含むクラスを [vm] に登録する。
         *
         * `safe(T;T)I;I` は、引数を `seval`・`srun` の順に取り出して実行し、続けて固定のコマンドを実行する。
         * 戻り値は `seval` と `sevald` の結果。
         */
        fun buildSafeClasses(vm: Mcvm): List<McvmClass> {
            val safe = vm.createClass(SAFE)
            safe.createNormalFun("safe(T;T)I;I").apply {
                addCommandArray("unused")
                append(I.SEVAL, I.SRUN)
                command(I.SRUND, "srund")
                command(I.SEVALD, "sevald")
                op(I.SRUNALL, addCommandArray("all-1", "all-2", "all-3"))
                append(I.RET)
            }
            return listOf(safe)
        }

        /**
         * 算術・分岐・ループ・関数呼び出し・仮想呼び出し・例外の送出と捕捉・ネイティブ呼び出し・クラス初期化子を含む
         * クラス群を [vm] に登録し、作成したクラスを作成順に返す。
         */
        fun buildClasses(vm: Mcvm): List<McvmClass> {
            val main = vm.createClass(MAIN)
            val shape = vm.createClass(SHAPE)
            val square = vm.createClass(SQUARE, parent = shape)
            val oops = vm.createClass(OOPS)
            val normalInit = vm.createClass(NORMAL_INIT, memberSize = 2)
            val nativeInit = vm.createClass(NATIVE_INIT, memberSize = 2)
            val badInit = vm.createClass(BAD_INIT)

            // 仮想呼び出しの対象と例外クラス（コンストラクターはレシーバーを取り除くだけ）
            for (cls in listOf(shape, square, oops)) cls.createNormalFun("()").apply { append(I.DROP_O, I.RET) }
            shape.createNormalFun("area()I").apply { append(I.DROP_O); constInt(1); append(I.RET) }
            square.createNormalFun("area()I").apply { append(I.DROP_O); constInt(4); append(I.RET) }

            // ループと算術: 1² + 2² + … + n²
            main.createNormalFun("sumSquares(I)I", varSize = 3).apply {
                val loop = createAnchor()
                val end = createAnchor()
                op(I.STORE, 0)
                constInt(0); op(I.STORE, 1)
                constInt(1); op(I.STORE, 2)
                placeAnchor(loop)
                op(I.LOAD, 2); op(I.LOAD, 0); jumpIf(I.FG, end)
                op(I.LOAD, 1); op(I.LOAD, 2); op(I.LOAD, 2); append(I.IMUL, I.IADD); op(I.STORE, 1)
                op(I.LOAD, 2); constInt(1); append(I.IADD); op(I.STORE, 2)
                op(I.JMP, loop)
                placeAnchor(end)
                op(I.LOAD, 1)
                append(I.RET)
            }
            // 分岐
            main.createNormalFun("max(I;I)I", varSize = 2).apply {
                val second = createAnchor()
                op(I.STORE, 1); op(I.STORE, 0)
                op(I.LOAD, 0); op(I.LOAD, 1); jumpIf(I.FL, second)
                op(I.LOAD, 0)
                append(I.RET)
                placeAnchor(second)
                op(I.LOAD, 1)
                append(I.RET)
            }
            // Long の算術
            main.createNormalFun("scale(L;I)L").apply { append(I.I2L, I.LMUL, I.RET) }
            // 文字列の連結（ホルダー経由）
            main.createNormalFun("greet(T)T", varSize = 1, stringHolderSize = 1).apply {
                op(I.POP_T, 0); op(I.STORE, 0)
                constText("Hello, ")
                op(I.PUSH_T, 0)
                append(I.TADD, I.RET)
            }
            // 関数呼び出し: sumSquares(n) + max(n, 10)
            main.createNormalFun("calls(I)I", varSize = 1).apply {
                op(I.STORE, 0)
                op(I.LOAD, 0); call(MAIN, "sumSquares(I)I")
                op(I.LOAD, 0); constInt(10); call(MAIN, "max(I;I)I")
                append(I.IADD, I.RET)
            }
            // 仮想呼び出し: n == 0 なら Shape、それ以外は Square を作って area() を呼ぶ
            main.createNormalFun("virtual(I)I;^$SHAPE", varSize = 1).apply {
                val base = createAnchor()
                val invoke = createAnchor()
                op(I.STORE, 0)
                op(I.LOAD, 0); constInt(0); jumpIf(I.FE, base)
                create(SQUARE)
                op(I.JMP, invoke)
                placeAnchor(base)
                create(SHAPE)
                placeAnchor(invoke)
                append(I.DUP_O)
                op(I.METHOD, addSignaturePool("area()I"))
                append(I.RET)
            }
            // 例外の捕捉: a / b の算術例外を捕まえて -1 を返し、それ以外は投げ直す
            main.createNormalFun("safeDiv(I;I)I", varSize = 2).apply {
                val start = createAnchor()
                val end = createAnchor()
                val handler = createAnchor()
                val rethrow = createAnchor()
                val entry = addExceptionHandler(start, end, handler)
                op(I.STORE, 1); op(I.STORE, 0)
                op(I.TRY, entry)
                placeAnchor(start)
                op(I.LOAD, 0); op(I.LOAD, 1); append(I.IDIV)
                op(I.TRYEND, entry)
                placeAnchor(end)
                append(I.RET)
                placeAnchor(handler)
                append(I.DUP_O)
                op(I.ISINST, addClassPool("^" + BuiltinExceptionKind.ARITHMETIC.className))
                append(I.SETF)
                op(I.JEL, rethrow)
                append(I.DROP_O)
                constInt(-1)
                append(I.RET)
                placeAnchor(rethrow)
                append(I.THROW)
            }
            // 捕捉しない組み込み例外
            main.createNormalFun("divide(I;I)I").apply { append(I.IDIV, I.RET) }
            // 例外の送出: n < 0 なら rt.Oops を投げる
            main.createNormalFun("check(I)I", varSize = 1).apply {
                val fail = createAnchor()
                op(I.STORE, 0)
                op(I.LOAD, 0); constInt(0); jumpIf(I.FL, fail)
                op(I.LOAD, 0)
                append(I.RET)
                placeAnchor(fail)
                create(OOPS)
                append(I.THROW)
            }
            // ネイティブ呼び出し: twice(n) + 1
            main.createNativeFun("twice(I)I").setProcess(TWICE)
            main.createNormalFun("useNative(I)I").apply {
                call(MAIN, "twice(I)I")
                constInt(1)
                append(I.IADD, I.RET)
            }

            // 通常の初期化子がメンバーを設定するクラス
            normalInit.createClassInitializer().apply {
                constInt(42); op(I.MSET_I, addClassPool("^$NORMAL_INIT"), 0)
                constText("ready"); op(I.MSET_T, addClassPool("^$NORMAL_INIT"), 1)
                append(I.RET)
            }
            normalInit.createNormalFun("read()I;T").apply {
                op(I.MGET_I, addClassPool("^$NORMAL_INIT"), 0)
                op(I.MGET_T, addClassPool("^$NORMAL_INIT"), 1)
                append(I.RET)
            }
            // ネイティブの初期化子がメンバーを設定するクラス
            nativeInit.createNativeClassInitializer().setProcess(NATIVE_INITIALIZER)
            nativeInit.createNormalFun("read()L;T").apply {
                op(I.MGET_L, addClassPool("^$NATIVE_INIT"), 0)
                op(I.MGET_T, addClassPool("^$NATIVE_INIT"), 1)
                append(I.RET)
            }
            // 初期化子が例外を投げるクラス
            badInit.createClassInitializer().apply {
                constInt(1); constInt(0)
                append(I.IDIV, I.DROP_I, I.RET)
            }
            badInit.createNormalFun("value()I").apply { constInt(1); append(I.RET) }

            return listOf(main, shape, square, oops, normalInit, nativeInit, badInit)
        }
    }
}
