// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.testmod

import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.network.chat.Component
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.waclap.mcvm.interpreter.BuiltinExceptionKind
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmInstructionLimitException
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.interpreter.McvmTickClock
import net.waclap.mcvm.interpreter.throwException
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.minecraft.McvmSourceStack
import net.waclap.mcvm.minecraft.popSource
import net.waclap.mcvm.minecraft.pushSource
import net.waclap.mcvm.minecraft.sourceDepth
import net.waclap.mcvm.minecraft.withSource
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.getInt
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.model.set
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * ゲーム内手動確認のシナリオ M1〜M11, M14（要件 7.3）と、固定コマンドの解析結果の保持の確認 `cache`
 * （vm-command-parse-cache の要件 7.4）、ネイティブ関数からの例外の送出の確認 `throw` / `throwcmd` / `throwcontext`
 * （vm-native-throw）。
 *
 * シナリオごとに VM を作り、vm-class-model のビルダー API でバイトコードを登録して `vm.confirm()` で確定してから、
 * 本体の公開 API（`pushSource` / `popSource` / `withSource` / `sourceDepth` / `vm.run` / `invokeStatic`）だけで実行して、
 * 結果を [CommandSourceStack] に表示する。表示は「シナリオ名: 期待値 … / 実際の値 …」の形にする。
 * VM の外へ出た例外（[McvmRuntimeException]）のメッセージは赤字（`sendFailure`）で表示する。
 * サーバースレッドから呼ぶこと。
 */
object ManualScenarios {
    /** シナリオ名と、その文脈で実行する処理（design の手動確認表の順）。 */
    private val scenarios: Map<String, (CommandSourceStack) -> Unit> = linkedMapOf(
        "eval" to ::eval,
        "run" to ::runCommands,
        "function" to ::functionResult,
        "fork" to ::fork,
        "syntax" to ::syntax,
        "error" to ::runtimeError,
        "nosource" to ::nosource,
        "nested" to ::nested,
        "context" to ::context,
        "limit" to ::limit,
        "tick" to ::tick,
        "recursion" to ::recursion,
        "cache" to ::cache,
        "throw" to ::throwForms,
        "throwcmd" to ::throwCommand,
        "throwcontext" to ::throwContext,
    )

    /** 登録されているシナリオ名（登録順）。 */
    val names: Set<String>
        get() = scenarios.keys

    /**
     * [name] のシナリオを [source] の文脈で実行する。
     *
     * 未知の名前なら、登録されているシナリオ名を失敗メッセージで表示する。
     * シナリオ中の例外は失敗メッセージとして表示し、サーバーへは伝えない。
     */
    fun run(name: String, source: CommandSourceStack) {
        val scenario = scenarios[name]
        if (scenario == null) {
            source.fail("unknown scenario: $name (known: ${names.joinToString(", ")})")
            return
        }
        guarded(name, source) { scenario(source) }
    }

    // ---- M1: eval / evald ----

    /** M1: `evald "execute if entity @a"` と、String スタック経由の `eval` の結果がどちらも 1（要件 2.1, 2.2, 2.9, 5.1）。 */
    private fun eval(source: CommandSourceStack) = evalScenario("eval", source)

    private fun evalScenario(label: String, source: CommandSourceStack) {
        val vm = scenarioVm {
            function("evals()") {
                evald(IF_PLAYER)
                text(IF_PLAYER)
                append(I.EVAL)
                append(I.RET)
            }
        }
        val (evaldResult, evalResult) = vm.withSource(source) {
            call("evals()")
            val second = popInt()
            popInt() to second
        }
        source.report(label, expected = "evald 1, eval 1", actual = "evald $evaldResult, eval $evalResult")
    }

    // ---- M2: run / rund / runall / vm.run ----

    /** M2: `run` / `rund` / `runall` と `vm.run("/say e")` がこの順に実行される（要件 2.6, 2.8, 2.9）。 */
    private fun runCommands(source: CommandSourceStack) {
        val vm = scenarioVm {
            function("runs(T)") {
                append(I.RUN)
                rund("say b")
                runall("say c", "say d")
                append(I.RET)
            }
        }
        val result = vm.withSource(source) {
            pushString("say a")
            call("runs(T)")
            this.run("/say e")
        }
        source.report(
            "run",
            expected = "チャットに a, b, c, d, e がこの順に表示（/ 付きの e も実行）",
            actual = "実行完了（vm.run(\"/say e\") の結果 $result）。チャット欄の順序を確認",
        )
    }

    // ---- M3: function の戻り値 ----

    /** M3: `eval "function mcvm_testmod:return_five"` の結果が 5（要件 2.5）。 */
    private fun functionResult(source: CommandSourceStack) = functionScenario("function", source)

    private fun functionScenario(label: String, source: CommandSourceStack) {
        val vm = scenarioVm {
            function("returnFive()") {
                text("function mcvm_testmod:return_five")
                append(I.EVAL)
                append(I.RET)
            }
        }
        val result = vm.withSource(source) {
            call("returnFive()")
            popInt()
        }
        source.report(label, expected = "5", actual = "$result")
    }

    // ---- M4: フォークの合計 ----

    /** M4: タグ付きの防具立て 3 体に対する `execute as ... if entity @s` の結果が 3。後片付けで削除する（要件 2.3）。 */
    private fun fork(source: CommandSourceStack) {
        val vm = scenarioVm {
            function("fork()") {
                evald("execute as @e[tag=$FORK_TAG] if entity @s")
                append(I.RET)
            }
        }
        val result = vm.withSource(source) {
            try {
                repeat(FORK_COUNT) { this.run("summon armor_stand ~ ~ ~ {Tags:[\"$FORK_TAG\"],NoGravity:1b,Invisible:1b}") }
                call("fork()")
                popInt()
            } finally {
                try {
                    this.run("kill @e[tag=$FORK_TAG]")
                } catch (e: McvmRuntimeException) {
                    source.fail("fork: 後片付けに失敗: ${e.message}")
                }
            }
        }
        source.report("fork", expected = "$FORK_COUNT", actual = "$result")
    }

    // ---- M5: 解析失敗 ----

    /**
     * M5: `eval "notacommand"` を例外テーブルで捕捉する版と捕捉しない版（要件 3.1, 3.6, 5.2）。
     *
     * 捕捉版はコマンド失敗の組み込み例外のメッセージ（Minecraft の不明コマンドの文言）を表示し、
     * 非捕捉版は VM の外へ出た [McvmRuntimeException] のメッセージを赤字で表示する。
     */
    private fun syntax(source: CommandSourceStack) {
        val vm = scenarioVm {
            function("caught()") {
                catchingAll {
                    text("notacommand")
                    append(I.EVAL)
                }
            }
            function("uncaught()") {
                text("notacommand")
                append(I.EVAL)
                append(I.RET)
            }
        }
        vm.withSource(source) {
            call("caught()")
            source.report("syntax(捕捉)", expected = "Minecraft の不明コマンドの文言を含むメッセージ", actual = takeCaught())
            source.reportFailure("syntax(非捕捉)", expected = "McvmRuntimeException のメッセージを赤字で表示") {
                call("uncaught()")
            }
        }
    }

    // ---- M6: 実行時エラー ----

    /** M6: `eval "kill @e[tag=mcvm_none]"` がエンティティが見つからない旨のメッセージを含む失敗になる（要件 2.8, 3.2）。 */
    private fun runtimeError(source: CommandSourceStack) {
        val vm = scenarioVm {
            function("killNone()") {
                text("kill @e[tag=$NONE_TAG]")
                append(I.EVAL)
                append(I.RET)
            }
        }
        vm.withSource(source) {
            source.reportFailure(
                "error",
                expected = "エンティティが見つからない旨を含む失敗（Minecraft の赤字表示もある）",
            ) { call("killNone()") }
        }
    }

    // ---- M7: 実行器・文脈が無い ----

    /** M7: 実行器が無い VM の `vm.run` は `no command executor`、push・pop 後は `no command source: say x`（要件 3.3）。 */
    private fun nosource(source: CommandSourceStack) {
        val vm = Mcvm.create()
        vm.confirm()
        source.reportFailure("nosource(実行器なし)", expected = "no command executor") { vm.run("say x") }
        vm.pushSource(source)
        vm.popSource()
        source.reportFailure("nosource(push・pop 後)", expected = "no command source: say x") { vm.run("say x") }
    }

    // ---- M8: ネイティブ関数内の入れ子の文脈 ----

    /**
     * M8: ネイティブ関数内でサーバーの文脈を積んで `vm.run("say inner")` し、取り除いた後に外側（プレイヤー）の文脈で
     * `say outer` が続く。終了時の `sourceDepth` は 0（要件 1.3, 5.4）。
     */
    private fun nested(source: CommandSourceStack) {
        var innerDepth = -1
        val vm = scenarioVm { vm ->
            native("inner()") {
                vm.pushSource(source.server.createCommandSourceStack())
                try {
                    innerDepth = vm.sourceDepth
                    vm.run("say inner")
                } finally {
                    vm.popSource()
                }
            }
            function("nested()") {
                call("inner()")
                rund("say outer")
                append(I.RET)
            }
        }
        vm.withSource(source) { call("nested()") }
        source.report(
            "nested",
            expected = "[Server] inner の後にプレイヤー名で outer、内側の sourceDepth 2、終了時 sourceDepth 0",
            actual = "内側の sourceDepth $innerDepth、終了時 sourceDepth ${vm.sourceDepth}（チャット欄の順序と名前を確認）",
        )
    }

    // ---- M9: 別のコマンドの実行中の呼び出し ----

    /** M9: M1 と M3 を Minecraft の実行文脈（`Commands.executeCommandInContext`）の中で実行し、結果が同じになる（要件 2.7）。 */
    private fun context(source: CommandSourceStack) {
        Commands.executeCommandInContext(source) { _ ->
            evalScenario("context/eval", source)
            functionScenario("context/function", source)
        }
        source.info("context: 上の 2 行が実行文脈の中で表示された（後回しにされていない）。eval・function と同じ結果か確認")
    }

    // ---- M10: 命令数上限 ----

    /**
     * M10: 上限 [LIMIT_INSTRUCTIONS] の VM で、無限ループが打ち切られてもサーバーが継続し（要件 5.5）、
     * 次の tick に上限の 6 割を使う呼び出しを 2 回行うと 2 回目が打ち切られ（4.2）、さらに次の tick の 1 回は成功する（4.3）。
     */
    private fun limit(source: CommandSourceStack) {
        val vm = scenarioVm(maxInstruction = LIMIT_INSTRUCTIONS) {
            function("loop()") { jumpToSelf() }
            function("work()") {
                // push_1 + ineg × (WORK - 3) + drop_i + ret = WORK 命令
                append(I.PUSH_1, 0)
                repeat(WORK_INSTRUCTIONS - 3) { append(I.INEG) }
                append(I.DROP_I, I.RET)
            }
        }
        val clock = vm.withSource(source) {
            source.reportFailure(
                "limit(無限ループ, tick ${currentTick()})",
                expected = "McvmInstructionLimitException で打ち切り（サーバーは継続）",
            ) { call("loop()") }
            tickClock ?: throw IllegalStateException("no tick clock after pushSource")
        }
        runInLaterTick("limit", source, clock) {
            vm.withSource(source) {
                val tick = currentTick()
                val first = attempt { call("work()") }
                val second = attempt { call("work()") }
                source.report(
                    "limit(同じ tick に 2 回, tick $tick)",
                    expected = "1 回目は成功、2 回目は打ち切り",
                    actual = "1 回目 $first、2 回目 $second",
                )
            }
            runInLaterTick("limit", source, clock) {
                vm.withSource(source) {
                    val tick = currentTick()
                    source.report("limit(次の tick, tick $tick)", expected = "成功", actual = attempt { call("work()") })
                }
            }
        }
    }

    /** 命令数上限の確認用の呼び出しを行い、結果を「成功（命令数 n）」か打ち切り・失敗の説明で返す。 */
    private fun Mcvm.attempt(block: Mcvm.() -> Unit): String = try {
        block()
        "成功（命令数 $instructionCount）"
    } catch (e: McvmInstructionLimitException) {
        "打ち切り（${e.message}）"
    } catch (e: McvmRuntimeException) {
        "失敗（${e.message}）"
    }

    private fun Mcvm.currentTick(): String = tickClock?.currentTick()?.toString() ?: "(no tick clock)"

    // ---- M11: tick 番号 ----

    /** 前回の `tick` シナリオで表示した tick 番号（クライアントの JVM が続く間、ワールドを開き直しても保持する）。 */
    private var previousTick: Long? = null

    /**
     * M11: 文脈を積んだ VM に設定される tick 取得手段から、現在の tick 番号を表示する（要件 4.1）。
     *
     * ワールドを閉じて開き直した後にもう一度実行すると、前回の値と比べて大きくなっていることを表示する（4.4）。
     */
    private fun tick(source: CommandSourceStack) {
        val vm = Mcvm.create()
        val tick = vm.withSource(source) { tickClock?.currentTick() }
        source.info("tick: current tick = ${tick ?: "(no tick clock)"}")
        val previous = previousTick
        if (tick == null) return
        if (previous == null) {
            source.report("tick", expected = "（初回のため前回値なし）", actual = "$tick")
        } else {
            val comparison = if (tick > previous) "前回より大きい" else "前回より大きくない"
            source.report("tick", expected = "前回（$previous）より大きい", actual = "$tick（$comparison）")
        }
        previousTick = tick
    }

    // ---- M14: 入れ子の上限 ----

    /** 再帰用の入口のきっかけとなる `say` の本文。[allowCommandMessage] がこの本文の放送を止め、[recursionEntry] を呼ぶ。 */
    const val RECURSION_MARKER: String = "mcvm-testmod:recurse"

    /** 実行中の M14 の再帰用の入口（M14 の実行中だけ設定する）。 */
    private var recursionEntry: (() -> Unit)? = null

    /**
     * M14: ネイティブ関数から `vm.run("say <RECURSION_MARKER>")` を実行し、その `say` の放送を testmod 内の再帰用の入口
     * （[allowCommandMessage]）が受けて同じ VM を再び呼ぶ、という再帰を続ける（要件 5.5）。
     *
     * 入れ子の上限（[McvmSourceStack.MAX_COMMAND_NESTING]）で `command nesting too deep` のコマンド失敗になり、
     * 例外テーブルで捕捉する版は正常終了し、捕捉しない版は [McvmRuntimeException] のメッセージを赤字で表示する。
     * どちらも `StackOverflowError` は起きず、終了時の `sourceDepth` は 0。
     */
    private fun recursion(source: CommandSourceStack) {
        var reentries = 0
        val vm = scenarioVm { vm ->
            native("reenter()") { vm.run("say $RECURSION_MARKER") }
            function("step()") {
                call("reenter()")
                append(I.RET)
            }
            function("caught()") { catchingAll { call("step()") } }
            function("uncaught()") {
                call("step()")
                append(I.RET)
            }
        }
        val nesting = McvmSourceStack.MAX_COMMAND_NESTING
        recursionEntry = {
            reentries++
            vm.call("step()")
        }
        try {
            vm.withSource(source) { call("caught()") }
            source.report(
                "recursion(捕捉)",
                expected = "'command nesting too deep ($nesting)' を含むメッセージで正常終了、再入 $nesting 回、終了時 sourceDepth 0",
                actual = "${vm.takeCaught()}、再入 $reentries 回、終了時 sourceDepth ${vm.sourceDepth}",
            )
            reentries = 0
            vm.withSource(source) {
                source.reportFailure(
                    "recursion(非捕捉)",
                    expected = "'command nesting too deep ($nesting)' を含む McvmRuntimeException を赤字で表示",
                ) { call("uncaught()") }
            }
            source.report(
                "recursion(非捕捉)",
                expected = "再入 $nesting 回、終了時 sourceDepth 0",
                actual = "再入 $reentries 回、終了時 sourceDepth ${vm.sourceDepth}",
            )
        } finally {
            recursionEntry = null
        }
    }

    /**
     * testmod 内の再帰用の入口（M14）。`say` などのコマンドによるメッセージの放送の直前に呼ばれ、放送してよければ true を返す。
     *
     * 本文が [RECURSION_MARKER] なら、M14 の実行中であれば同じ VM を再び呼び出し、放送は止める（チャット欄に出さない）。
     * コマンドを登録せずに、VM → コマンド → VM の同期的な再入を作るための入口。
     */
    fun allowCommandMessage(text: String): Boolean {
        if (text != RECURSION_MARKER) return true
        recursionEntry?.invoke()
        return false
    }

    // ---- cache: 固定コマンドの解析結果の保持（vm-command-parse-cache） ----

    /**
     * 固定コマンドの解析結果の保持を確認する（vm-command-parse-cache の要件 1.4, 3.1, 3.3, 7.4）。
     *
     * - 結果の一致（1.4）: 同じ固定コマンド [IF_PLAYER] を `evald` で [CACHE_REPEAT] 回実行した結果が、
     *   毎回解析する `vm.run` の結果とすべて同じになる。
     * - 権限レベルの区別（3.1, 3.3）: `evald "time query gametime"`（ゲームマスターの権限が必要）を、
     *   まずプレイヤーの文脈のまま実行し、次に同じ関数を権限を下げた文脈
     *   （`source.withPermission(LevelBasedPermissionSet.ALL)`）で実行すると、先に成功した解析結果が流用されず
     *   権限不足（または不明なコマンド）の失敗になる。
     *
     * 手動の手順（5.1, 5.2, 5.3）:
     * 1. `!mcvm cache` を実行し、上の各行の期待値と実際の値が合うことを確認する。
     * 2. `/reload` を実行してから、もう一度 `!mcvm cache` を実行し、同じ結果になることを確認する（5.1）。
     * 3. ワールドを抜けて、別のワールド（または同じワールド）に入り、もう一度 `!mcvm cache` を実行して成功することを確認する（5.2）。
     * 4. 必要なら、ワールドを抜けた後にヒープダンプ（VisualVM や `jcmd <pid> GC.heap_dump <file>`）を取り、
     *    今のサーバー以外の古い `MinecraftServer` のインスタンスが残っていないことを確認する（5.2, 5.3）。
     */
    private fun cache(source: CommandSourceStack) {
        val vm = scenarioVm {
            function("repeated()") {
                repeat(CACHE_REPEAT) { evald(IF_PLAYER) }
                append(I.RET)
            }
            function("restricted()") {
                catchingAll { evald(GAME_MASTER_COMMAND) }
            }
        }
        val (cached, parsedEachTime) = vm.withSource(source) {
            call("repeated()")
            val results = List(CACHE_REPEAT) { popInt() }.asReversed()
            results to this.run(IF_PLAYER)
        }
        source.report(
            "cache(結果の一致)",
            expected = "すべて同じ値（例: 1）",
            actual = "evald $cached、vm.run $parsedEachTime",
        )

        val asIs = vm.withSource(source) {
            call("restricted()")
            takeCaught()
        }
        source.report(
            "cache(権限: そのまま)",
            expected = "成功（OP の場合。OP でなければ権限不足の失敗）",
            actual = asIs,
        )
        val lowered = vm.withSource(source.withPermission(LevelBasedPermissionSet.ALL)) {
            call("restricted()")
            takeCaught()
        }
        source.report(
            "cache(権限: 下げた文脈)",
            expected = "権限不足または不明なコマンドの失敗（先に成功した解析結果が流用されないこと）",
            actual = lowered,
        )
    }

    // ---- throw / throwcmd / throwcontext: ネイティブ関数からの例外の送出（vm-native-throw） ----

    /**
     * `throw`: ネイティブ関数から 3 つの形で例外を送出し、呼び出し元のバイトコードの例外テーブルで捕捉する
     * （vm-native-throw の要件 1.1, 2.1, 3.1, 4.2, 4.3, 5.1, 5.4, 6.3）。
     *
     * 手動の手順: `!mcvm throw` を実行し、次の各行の期待値と実際の値が合うことを確認する。
     * - 捕捉(種類) / 捕捉(クラス) / 捕捉(オブジェクト): 捕捉した例外のクラス名とメッセージ（オブジェクトの形は追加のフィールドも）。
     * - 非捕捉: 赤字で McvmRuntimeException のメッセージが表示され、発生位置が `testmod.Scenario.uncaughtKind()` の
     *   呼び出し命令（`pc=0`）になる。
     * - 拒否: 基底の子孫でないクラスを指定すると、ネイティブ関数の失敗（`mcvm.lang.NativeException`）として捕捉され、
     *   メッセージに拒否の内容が含まれる。
     * - 実行中でない: ネイティブ関数の外から呼ぶと、発生位置が不明な McvmRuntimeException が直接出る（赤字）。
     * サーバーが落ちず、チャット欄に例外のスタックトレースが出ないことも確認する。
     */
    private fun throwForms(source: CommandSourceStack) = throwScenario("throw", source)

    private fun throwScenario(label: String, source: CommandSourceStack) {
        val vm = throwVm()
        vm.withSource(source) {
            for (form in THROW_FORMS) {
                call("caught$form()")
                source.report("$label(捕捉, $form)", expected = expectedCaught.getValue(form), actual = takeCaughtException())
            }
            source.reportFailure(
                "$label(非捕捉)",
                expected = "${builtins[BuiltinExceptionKind.ARITHMETIC].name}: division by zero " +
                    "(at $SCENARIO_CLASS.uncaughtKind() pc=0) を赤字で表示",
            ) { call("uncaughtKind()") }
            call("caughtRejected()")
            source.report(
                "$label(拒否)",
                expected = "${builtins[BuiltinExceptionKind.NATIVE_ERROR].name}: 'throwException requires a descendant of' を含む",
                actual = takeCaughtException(),
            )
        }
        source.reportFailure("$label(実行中でない)", expected = "発生位置なしの McvmRuntimeException を赤字で表示") {
            vm.throwException(BuiltinExceptionKind.ARITHMETIC, "outside execution")
        }
    }

    /**
     * `throwcmd`: ネイティブ関数の中でサーバーの文脈を積んで失敗するコマンドを `vm.run` で実行し、その
     * [McvmRuntimeException] を catch して独自の例外に差し替えて送出する（vm-native-throw の要件 3.1, 5.2, 5.3）。
     *
     * 手動の手順: `!mcvm throwcmd` を実行し、捕捉した例外が独自のクラスで、メッセージに元のコマンドの失敗
     * （エンティティが見つからない旨）が含まれることを確認する。送出の時点で内側の `sourceDepth` が 2、
     * `finally` で文脈が外れた後の呼び出し元の `sourceDepth` が 1、終了時が 0 であることも確認する。
     */
    private fun throwCommand(source: CommandSourceStack) {
        var innerDepth = -1
        val vm = throwVm { vm, error ->
            native("wrapCommand()") {
                vm.pushSource(source.server.createCommandSourceStack())
                try {
                    innerDepth = vm.sourceDepth
                    vm.run("kill @e[tag=$NONE_TAG]")
                } catch (e: McvmInstructionLimitException) {
                    throw e
                } catch (e: McvmRuntimeException) {
                    vm.throwException(error, "command wrapped: ${e.exceptionMessage}")
                } finally {
                    vm.popSource()
                }
            }
            function("caughtWrap()") {
                catchingAll {
                    call("wrapCommand()")
                }
            }
        }
        val (caught, afterDepth) = vm.withSource(source) {
            call("caughtWrap()")
            takeCaughtException() to sourceDepth
        }
        source.report(
            "throwcmd(差し替え)",
            expected = "$SCENARIO_ERROR: command wrapped: （エンティティが見つからない旨）",
            actual = caught,
        )
        source.report(
            "throwcmd(文脈)",
            expected = "送出時の sourceDepth 2、捕捉後 1、終了時 0",
            actual = "送出時の sourceDepth $innerDepth、捕捉後 $afterDepth、終了時 ${vm.sourceDepth}",
        )
    }

    /**
     * `throwcontext`: `throw` を Minecraft の実行文脈（`Commands.executeCommandInContext`）の中で実行し、結果が同じになる
     * （vm-native-throw の要件 4.3, 4.7）。
     *
     * 手動の手順: `!mcvm throwcontext` を実行し、`throwcontext(...)` の各行が `throw` の各行と同じ結果になることを確認する。
     */
    private fun throwContext(source: CommandSourceStack) {
        Commands.executeCommandInContext(source) { _ -> throwScenario("throwcontext", source) }
        source.info("throwcontext: 上の行が実行文脈の中で表示された。throw と同じ結果か確認")
    }

    /** `throw` 系のシナリオで、捕捉(形) の行の期待値。 */
    private val expectedCaught: Map<String, String> = mapOf(
        "Kind" to "mcvm.lang.ArithmeticException: division by zero",
        "Class" to "$SCENARIO_ERROR: parse failed",
        "Object" to "$SCENARIO_ERROR: prebuilt object（フィールド 1 = 42）",
    )

    /**
     * `throw` 系のシナリオの VM を作る。[SCENARIO_ERROR]（基底の子、`(T)` のコンストラクターとフィールド 1 を持つ）と、
     * 基底の子孫でない [SCENARIO_NOT_ERROR] を登録し、3 つの形で送出するネイティブ関数と、それを捕捉する関数を登録する。
     * [extra] で、シナリオ固有の関数を追加できる。
     */
    private fun throwVm(extra: McvmClass.(Mcvm, McvmClass) -> Unit = { _, _ -> }): Mcvm = scenarioVm { vm ->
        val error = vm.createClass(SCENARIO_ERROR, parent = vm.builtins.base, fieldSize = 1)
        error.createNativeFun("(T)").setProcess { m ->
            val message = m.popString()
            m.popObject()?.set(0, message)
        }
        val notError = vm.createClass(SCENARIO_NOT_ERROR)
        native("throwKind()") { vm.throwException(BuiltinExceptionKind.ARITHMETIC, "division by zero") }
        native("throwClass()") { vm.throwException(error, "parse failed") }
        native("throwObject()") {
            val prebuilt = error.newInstance()
            prebuilt[0] = "prebuilt object"
            prebuilt[1] = 42
            vm.throwException(prebuilt)
        }
        native("throwRejected()") { vm.throwException(notError, "never thrown") }
        for (form in THROW_FORMS + "Rejected") {
            function("caught$form()") { catchingAll { call("throw$form()") } }
        }
        function("uncaughtKind()") {
            call("throwKind()")
            append(I.RET)
        }
        extra(vm, error)
    }

    /**
     * [catchingAll] で捕捉された例外を Object スタックから取り出し、「クラス名: メッセージ」で返す。
     * [SCENARIO_ERROR] のオブジェクトで、フィールド 1 が設定されていれば、それも添える。
     */
    private fun Mcvm.takeCaughtException(): String {
        if (stackDepth(StackType.OBJECT) == 0) return takeCaught()
        val caught = popObject() ?: return "捕捉した例外が null"
        val className = caught.mcvmClass.name
        val text = "$className: ${builtins.messageOf(caught) ?: "（メッセージなし）"}"
        if (className != SCENARIO_ERROR) return text
        val code = caught.getInt(1)
        return if (code == 0) text else "$text（フィールド 1 = $code）"
    }

    // ---- 次の tick 以降の実行（M10） ----

    /** 予約した tick と異なる tick で実行する処理。 */
    private class LaterTickTask(val clock: McvmTickClock, val scheduledTick: Long, val action: () -> Unit)

    private val laterTickTasks = ArrayList<LaterTickTask>()

    /** [clock] の tick が今と変わった後のサーバー tick の終わりに [action] を実行する。例外は [name] の失敗として表示する。 */
    private fun runInLaterTick(name: String, source: CommandSourceStack, clock: McvmTickClock, action: () -> Unit) {
        laterTickTasks += LaterTickTask(clock, clock.currentTick()) { guarded(name, source, action) }
    }

    /** サーバー tick の終わりに呼ぶ。予約した tick から変わった処理を実行する。 */
    fun onEndServerTick() {
        if (laterTickTasks.isEmpty()) return
        val due = laterTickTasks.filter { it.clock.currentTick() != it.scheduledTick }
        laterTickTasks -= due.toSet()
        due.forEach { it.action() }
    }

    /** サーバーの停止時に呼ぶ。未実行の予約と再帰用の入口を捨てる。 */
    fun onServerStopped() {
        laterTickTasks.clear()
        recursionEntry = null
    }

    // ---- VM の組み立てと表示 ----

    /** シナリオの関数を登録するクラスの名前。 */
    private const val SCENARIO_CLASS: String = "testmod.Scenario"

    private const val IF_PLAYER: String = "execute if entity @a"
    private const val FORK_TAG: String = "mcvm_t"
    private const val FORK_COUNT: Int = 3
    private const val NONE_TAG: String = "mcvm_none"
    private const val LIMIT_INSTRUCTIONS: Int = 100
    private const val WORK_INSTRUCTIONS: Int = LIMIT_INSTRUCTIONS * 6 / 10
    private const val CACHE_REPEAT: Int = 3
    private const val GAME_MASTER_COMMAND: String = "time query gametime"

    /** `throw` 系のシナリオの独自の例外クラス（基底の子）と、基底の子孫でないクラスの名前。 */
    private const val SCENARIO_ERROR: String = "testmod.ScenarioError"
    private const val SCENARIO_NOT_ERROR: String = "testmod.NotAnError"

    /** `throw` 系のシナリオで、捕捉を確かめる送出の形（`throw<形>()` / `caught<形>()` の名前の一部）。 */
    private val THROW_FORMS: List<String> = listOf("Kind", "Class", "Object")

    /** VM を作り、[SCENARIO_CLASS] に [define] で関数を登録して確定する。 */
    private fun scenarioVm(maxInstruction: Int = 65_536, define: McvmClass.(Mcvm) -> Unit): Mcvm {
        val vm = Mcvm.create(maxInstruction = maxInstruction)
        vm.createClass(SCENARIO_CLASS).define(vm)
        vm.confirm()
        return vm
    }

    /** 通常関数 [signature] を登録し、[build] でコードを組み立てる。 */
    private fun McvmClass.function(signature: String, build: FrameImage.() -> Unit) {
        createNormalFun(signature).build()
    }

    /** ネイティブ関数 [signature] を登録し、処理を [process] にする。 */
    private fun McvmClass.native(signature: String, process: () -> Unit) {
        createNativeFun(signature).setProcess { process() }
    }

    /** [SCENARIO_CLASS] の静的関数 [signature] を呼ぶ。 */
    private fun Mcvm.call(signature: String) = invokeStatic(SCENARIO_CLASS, signature)

    /**
     * [catchingAll] で捕捉された例外のメッセージを Object スタックから取り出して返す。
     * 例外が無ければ、正常に終わった旨と Int スタックに残った結果を返す。
     */
    private fun Mcvm.takeCaught(): String {
        if (stackDepth(StackType.OBJECT) == 0) {
            val results = List(stackDepth(StackType.INT)) { popInt() }.asReversed()
            return "例外なしで終了（結果 $results）"
        }
        val caught = popObject() ?: return "捕捉した例外が null"
        return builtins.messageOf(caught) ?: "（メッセージなし）"
    }

    /** [block] を実行し、例外は [name] の失敗として表示する（サーバーへは伝えない）。 */
    private fun guarded(name: String, source: CommandSourceStack, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            source.fail("$name: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** 「[name]: 期待値 [expected] / 実際の値 [actual]」を表示する。 */
    private fun CommandSourceStack.report(name: String, expected: String, actual: String) =
        info("$name: 期待値 $expected / 実際の値 $actual")

    /**
     * VM の外へ出る例外を期待する [block] を実行する。例外のメッセージを赤字で表示してから、結果の行を表示する。
     * 例外が出なければ、その旨を結果の行に表示する。
     */
    private fun CommandSourceStack.reportFailure(name: String, expected: String, block: () -> Unit) {
        val actual = try {
            block()
            "例外なしで終了"
        } catch (e: McvmRuntimeException) {
            fail(e.message ?: e.javaClass.name)
            "${e.javaClass.simpleName}: ${e.message}"
        }
        report(name, expected, actual)
    }

    private fun CommandSourceStack.info(text: String) = sendSystemMessage(Component.literal(text))

    private fun CommandSourceStack.fail(text: String) = sendFailure(Component.literal(text))
}

// ---- バイトコードの組み立て ----

/** 文字列プールの [value] を String スタックに積む命令を書き込む。 */
private fun FrameImage.text(value: String) {
    append(I.STRING)
    appendIndex(addStringPool(value))
}

/** 文字列プールのコマンド [command] を `evald` で実行する命令を書き込む（結果を Int スタックに積む）。 */
private fun FrameImage.evald(command: String) {
    append(I.EVALD)
    appendIndex(addStringPool(command))
}

/** 文字列プールのコマンド [command] を `rund` で実行する命令を書き込む（結果は積まない）。 */
private fun FrameImage.rund(command: String) {
    append(I.RUND)
    appendIndex(addStringPool(command))
}

/** コマンド配列 [commands] を `runall` で実行する命令を書き込む。 */
private fun FrameImage.runall(vararg commands: String) {
    append(I.RUNALL)
    appendIndex(addCommandArray(*commands))
}

/** 同じクラス（`testmod.Scenario`）の関数 [signature] を `fun` で呼ぶ命令を書き込む。 */
private fun FrameImage.call(signature: String) {
    append(I.FUN)
    appendIndex(addClassPool("^testmod.Scenario"))
    appendIndex(addSignaturePool(signature))
}

/** 自分自身へ分岐する `jmp` を書き込む（無限ループ）。 */
private fun FrameImage.jumpToSelf() {
    val loop = createAnchor()
    placeAnchor(loop)
    append(I.JMP)
    appendIndex(loop)
}

/**
 * [body] をすべての例外を捕捉する try で囲み、正常時もハンドラーも `ret` で戻る関数本体を書き込む。
 * 捕捉した例外オブジェクトは Object スタックに残る。
 */
private fun FrameImage.catchingAll(body: FrameImage.() -> Unit) {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    val entry = addExceptionHandler(start, end, handler)
    append(I.TRY)
    appendIndex(entry)
    placeAnchor(start)
    body()
    placeAnchor(end)
    append(I.RET)
    placeAnchor(handler)
    append(I.RET)
}
