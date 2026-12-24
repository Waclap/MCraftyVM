// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.testmod

import net.minecraft.commands.CommandSource
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.arguments.EntityAnchorArgument
import net.minecraft.commands.arguments.coordinates.BlockPosArgument
import net.minecraft.network.chat.Component
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Marker
import net.minecraft.world.level.gamerules.GameRules
import net.minecraft.world.phys.Vec3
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
 * （vm-native-throw）、修飾の展開と `execute` の一致の確認 `src` / `srcfail`（vm-source-instructions）。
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
        "src" to ::sourceExpansion,
        "srcfail" to ::sourceFailures,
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
     *
     * 本文が [CAPTURE_MARKER] なら、`src` / `srcfail` の記録中であれば `say` を実行した [source] を記録し、放送は止める。
     */
    fun allowCommandMessage(text: String, source: CommandSourceStack): Boolean {
        if (text == CAPTURE_MARKER) {
            capturedSources?.add(source)
            return false
        }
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

    // ---- src / srcfail: 修飾の展開（vm-source-instructions） ----

    /** source の記録のきっかけとなる `say` の本文。[allowCommandMessage] が `say` の source を記録し、放送を止める。 */
    const val CAPTURE_MARKER: String = "mcvm-testmod:capture"

    /** 記録中の source の一覧（[captureSources] の実行中だけ設定する）。 */
    private var capturedSources: MutableList<CommandSourceStack>? = null

    /**
     * `src`: 修飾ごとに、`src_with` / `src_withd` の反復の本体で実行したコマンドの source の内容と順序が、
     * Minecraft 自身の `execute <修飾> run ...` と一致することを確認する（vm-source-instructions の要件 1.3, 1.4, 8.6）。
     *
     * 比べ方: `execute <修飾> run say <CAPTURE_MARKER>` を Minecraft のコマンドの実行（`performPrefixedCommand`）に
     * そのまま渡し、VM では反復の本体で同じ `say` を `rund` で実行する。`say` の放送の直前のイベント（[allowCommandMessage]）は
     * `say` を実行した source そのものを受け取るので、コマンドを登録せずに、実行者・位置・向き・ディメンション・
     * 基準点（anchored）・順序を両者で同じ方法で記録できる。放送は止めるため、チャットには出ない。
     *
     * 手動の手順（`src` と `srcfail` に共通の準備）:
     * 1. `./gradlew runTestmodClient` で起動する（IntelliJ IDEA では実行構成 `Testmod Client`）。
     * 2. シングルプレイで、チートを許可したワールドを作って入る（`say` と `execute` の権限が要る）。
     *    オーバーワールドの地上に立つ。スーパーフラットが分かりやすい。
     * 3. チャット（`/` を付けない）で `!mcvm src` を実行する。
     * 4. 修飾ごとに `src: OK [修飾] 3 件 [a, b, c]` の形の行が出る。角かっこの中は、実行された順の実行者
     *    （`a` / `b` / `c` / `vehicle` / `passenger` は確認用の防具立て。それ以外はエンティティの名前）である。
     *    `NG` の行は赤字になり、`execute` / `src_with` / `src_withd` のそれぞれの値が続く。
     * 5. 最後の行が `src: まとめ: すべて OK（n / n）` なら合格。`NG` が 1 つでもあれば、その行を控えて原因を調べる。
     *
     * 確認用のエンティティは、プレイヤーの近くに見えない防具立てとして作り、終わりに（失敗しても）削除する。
     * それ以外のワールドの内容は変えない。
     */
    private fun sourceExpansion(source: CommandSourceStack) {
        if (!source.canCapture("src")) return
        val vm = scenarioVm {
            SOURCE_CASES.forEachIndexed { index, case ->
                for (form in SOURCE_FORMS) {
                    function(form.signature(index)) {
                        expand(form, case.modifiers)
                        forEachSource { rund(CAPTURE_COMMAND) }
                        append(I.RET)
                    }
                }
            }
        }
        val passed = withSourceTestEntities(source) {
            SOURCE_CASES.mapIndexed { index, case -> source.compareWithExecute("src", vm, index, case) }
        }
        source.summarize("src", passed)
    }

    /**
     * `srcfail`: 展開の失敗が、`src_with` / `src_withd` のどちらでもコマンド失敗としてバイトコードの例外テーブルで捕捉でき、
     * 決められたメッセージを持ち、チャットに自動では表示されないことを確認する
     * （vm-source-instructions の要件 1.4, 2.1〜2.5, 2.10, 8.6）。
     *
     * 手動の手順（準備は [sourceExpansion] の 1. と 2. と同じ）:
     * 1. チャットで `!mcvm srcfail` を実行する。
     * 2. すべての行が `srcfail: ` で始まり、失敗の確認は、命令ごとに
     *    `srcfail: OK [修飾] src_with 捕捉: mcvm.lang.CommandException: <メッセージ>` の形で出る（`NG` は赤字）。
     *    `execute` と件数を比べる行は、`srcfail: OK [修飾] …件` の形になる。メッセージは次のとおりになる。
     *    - 構文の誤り・`positioned 1 2`・権限不足: Minecraft のエラー文（ゲームの言語設定に従う）。
     *    - 空: `empty source modifiers`、途中で終わる: `incomplete source modifiers`、
     *      `run`: `source modifiers must not contain 'run'`、`store` / `if function`: `unsupported source modifier`。
     *    - 1 つの source だけの失敗: ワールドの範囲外の位置であることを示す Minecraft のエラー文（`execute` は失敗した分を飛ばして 1 件）。
     *    - 件数の上限: `too many command sources (limit: 3)`（対象 3 件に対し、上限 3 で失敗し、上限 4 では成功する）。
     *    - 対象なし: 失敗ではなく、`0 件 []` になる。
     * 3. `srcfail: ` で始まらない行（Minecraft の赤字のエラーなど）が 1 つも出ないことを確認する（2.10）。
     *    シナリオも、文脈へ送られたメッセージを記録して調べ、あれば `NG` とその内容を表示する。
     * 4. 最後の行が `srcfail: まとめ: すべて OK（n / n）` なら合格。
     * 5. `/gamerule minecraft:max_command_forks` の値が、実行の前と同じであることを確認する
     *    （上限の確認の間だけ変え、失敗しても元に戻す）。
     */
    private fun sourceFailures(source: CommandSourceStack) {
        if (!source.canCapture("srcfail")) return
        val passed = withSourceTestEntities(source) {
            checkRejectedModifiers(source) + checkPartialFailure(source) + checkForkLimit(source) + checkNoTargets(source)
        }
        source.summarize("srcfail", passed)
    }

    /** 修飾 1 つ分の確認。[count] は期待する件数（地形によって変わるものは null）、[summons] はマーカーを作る修飾かどうか。 */
    private class SourceCase(val modifiers: String, val count: Int?, val summons: Boolean = false)

    /** 展開の命令の形。[prefix] は、その形の関数の名前に使う。 */
    private enum class SourceForm(val instruction: String, val prefix: String) {
        DYNAMIC("src_with", "with"),
        FIXED("src_withd", "withd");

        fun signature(index: Int): String = "$prefix$index()"
    }

    private val SOURCE_FORMS: List<SourceForm> = SourceForm.entries

    /** 比べる source の内容。 */
    private data class SourceView(
        val entity: String,
        val position: Vec3,
        val yRot: Float,
        val xRot: Float,
        val dimension: String,
        val anchor: EntityAnchorArgument.Anchor,
    ) {
        override fun toString(): String = "$entity 位置 $position 向き ($yRot, $xRot) $dimension $anchor"
    }

    /** 1 回の実行で記録した source の一覧と、VM の外へ出た例外の説明（無ければ null）。 */
    private data class Captured(val views: List<SourceView>, val error: String?) {
        override fun toString(): String = "${views.size} 件 $views" + if (error == null) "" else "、例外 $error"
    }

    private const val CAPTURE_COMMAND: String = "say $CAPTURE_MARKER"

    /** 確認用のエンティティすべてに付けるタグ。個別の名前は [SOURCE_LABEL] を接頭辞とするタグで表す。 */
    private const val SOURCE_TAG: String = "mcvm_src"
    private const val SOURCE_LABEL: String = "mcvm_src_is_"

    /** 確認用のエンティティの 3 体（a / b / c）と、そのうちの a、乗り物、乗っている側、ワールドの上端より上の組。 */
    private const val TARGETS: String = "@e[tag=mcvm_src_target]"
    private const val NEAREST: String = "@e[tag=mcvm_src_target,sort=nearest]"
    private const val TARGET_A: String = "@e[tag=mcvm_src_is_a,limit=1]"
    private const val VEHICLE: String = "@e[tag=mcvm_src_is_vehicle]"
    private const val PASSENGER: String = "@e[tag=mcvm_src_is_passenger]"
    private const val PAIR: String = "@e[tag=mcvm_src_pair]"
    private const val NO_TARGETS: String = "@e[tag=mcvm_none]"
    private const val TARGET_COUNT: Int = 3

    /** `src` で `execute` と比べる修飾。 */
    private val SOURCE_CASES: List<SourceCase> = listOf(
        SourceCase("as @s", 1),
        SourceCase("as $TARGETS", 3),
        SourceCase("as $NEAREST", 3),
        SourceCase("as @e[tag=mcvm_src_target,sort=furthest]", 3),
        SourceCase("as @e[tag=mcvm_src_target,sort=nearest,limit=2]", 2),
        SourceCase("at $NEAREST", 3),
        SourceCase("as $NEAREST at @s", 3),
        SourceCase("as $NEAREST at @s positioned ^ ^ ^1", 3),
        SourceCase("as $NEAREST at @s as $NEAREST", 9),
        SourceCase("positioned 0.5 100 0.5", 1),
        SourceCase("positioned ~1 ~2 ~-3", 1),
        SourceCase("positioned ^1 ^ ^2", 1),
        SourceCase("positioned as $NEAREST", 3),
        SourceCase("positioned over motion_blocking", 1),
        SourceCase("rotated 45 30", 1),
        SourceCase("rotated ~10 ~-5", 1),
        SourceCase("rotated as $NEAREST", 3),
        SourceCase("facing ~5 ~1 ~", 1),
        SourceCase("facing entity $TARGET_A feet", 1),
        SourceCase("facing entity $TARGET_A eyes", 1),
        SourceCase("anchored eyes", 1),
        SourceCase("anchored eyes facing entity $TARGET_A eyes positioned ^ ^ ^1", 1),
        SourceCase("align xyz", 1),
        SourceCase("align xz", 1),
        SourceCase("in minecraft:the_nether", 1),
        SourceCase("in minecraft:the_nether positioned as $NEAREST", 3),
        SourceCase("as $PASSENGER on vehicle", 1),
        SourceCase("as $VEHICLE on passengers at @s", 1),
        SourceCase("as $TARGETS on vehicle", 0),
        SourceCase("if entity $TARGET_A", 1),
        SourceCase("unless entity $TARGET_A", 0),
        SourceCase("as $NEAREST if entity @s[tag=mcvm_src_is_b] at @s", 1),
        SourceCase("if block ~ ~-1 ~ minecraft:air", null),
        SourceCase("unless block ~ ~-1 ~ minecraft:air", null),
        SourceCase("summon minecraft:marker", 1, summons = true),
        SourceCase("as $NO_TARGETS", 0),
        SourceCase("as $NO_TARGETS at @s", 0),
    )

    /** `srcfail` で拒否される修飾と、原因の文言（null なら Minecraft のエラー文）。 */
    private val REJECTED_MODIFIERS: List<Pair<String, String?>> = listOf(
        "nope" to null,
        "as @a nope" to null,
        "positioned 1 2" to null,
        "" to "empty source modifiers",
        "   " to "empty source modifiers",
        "as @a at" to "incomplete source modifiers",
        "as @a at " to "incomplete source modifiers",
        "run $CAPTURE_COMMAND" to "source modifiers must not contain 'run'",
        "as @a run $CAPTURE_COMMAND" to "source modifiers must not contain 'run'",
        "store result score @s mcvm_none" to "unsupported source modifier",
        "if function mcvm_testmod:return_five" to "unsupported source modifier",
        "unless function mcvm_testmod:return_five" to "unsupported source modifier",
    )

    /** 構文の誤り・空・途中で終わる・`run`・対象外と、権限不足（要件 2.1〜2.3）。 */
    private fun checkRejectedModifiers(source: CommandSourceStack): List<Boolean> {
        val rejected = REJECTED_MODIFIERS.map { (modifiers, cause) ->
            val expected = if (cause == null) source.executeError(modifiers) else "$cause: $modifiers"
            source.checkFailure("[$modifiers]", modifiers, expected)
        }
        val lowered = source.withPermission(LevelBasedPermissionSet.ALL)
        return rejected + source.checkFailure("[as @s]（権限を下げた文脈）", "as @s", lowered.executeError("as @s"), lowered)
    }

    /** 2 件に分かれた後の 1 件だけが失敗する修飾。`execute` は失敗した分を飛ばし、VM は全体を失敗にする（要件 2.4）。 */
    private fun checkPartialFailure(source: CommandSourceStack): List<Boolean> {
        val modifiers = "at $PAIR unless block ~ ~ ~ minecraft:bedrock"
        val byExecute = captureSources { source.execute(modifiers) }.size
        source.judge("srcfail", byExecute == 1, "[$modifiers] execute は失敗した分を飛ばす", "$byExecute 件（期待値 1 件）")
        val expected = BlockPosArgument.ERROR_OUT_OF_WORLD.create().message
        return listOf(byExecute == 1, source.checkFailure("[$modifiers]（1 件だけ失敗）", modifiers, expected))
    }

    /**
     * 件数の上限（要件 2.5）。対象と同じ数の上限では失敗し、1 つ大きい上限では `execute` と同じ結果になる。
     * ゲームルールは、失敗しても元の値に戻す。
     */
    private fun checkForkLimit(source: CommandSourceStack): List<Boolean> {
        val rules = source.level.gameRules
        val original = rules.get(GameRules.MAX_COMMAND_FORKS)
        val modifiers = "as $TARGETS"
        try {
            rules.set(GameRules.MAX_COMMAND_FORKS, TARGET_COUNT, source.server)
            val byExecute = captureSources { source.execute(modifiers) }.size
            val stopped = source.judge(
                "srcfail",
                byExecute == 0,
                "[$modifiers]（上限 $TARGET_COUNT）execute も実行しない",
                "$byExecute 件（期待値 0 件）",
            )
            val failed = source.checkFailure(
                "[$modifiers]（上限 $TARGET_COUNT）",
                modifiers,
                "too many command sources (limit: $TARGET_COUNT)",
            )
            rules.set(GameRules.MAX_COMMAND_FORKS, TARGET_COUNT + 1, source.server)
            val allowed = source.checkSuccess("（上限 ${TARGET_COUNT + 1}）", SourceCase(modifiers, TARGET_COUNT))
            return listOf(stopped, failed, allowed)
        } finally {
            rules.set(GameRules.MAX_COMMAND_FORKS, original, source.server)
        }
    }

    /** 対象なしは失敗ではない（要件 1.4）。 */
    private fun checkNoTargets(source: CommandSourceStack): List<Boolean> =
        listOf(source.checkSuccess("（対象なしは失敗ではない）", SourceCase("as $NO_TARGETS at @s", 0)))

    /**
     * [modifiers] の展開が、2 つの形のどちらでも [expected] を含むコマンド失敗として捕捉され、文脈へ何も表示されず、
     * 反復の本体も `run` の後のコマンドも実行されないことを確認して、形ごとに 1 行で表示する。
     *
     * @param expected メッセージに含まれるはずの文字列。null なら、比べる相手の `execute` が失敗しなかったので NG とする。
     * @param context 展開の起点にする文脈。
     */
    private fun CommandSourceStack.checkFailure(
        label: String,
        modifiers: String,
        expected: String?,
        context: CommandSourceStack = this,
    ): Boolean {
        val vm = scenarioVm {
            for (form in SOURCE_FORMS) {
                function(form.signature(0)) {
                    catchingAll {
                        expand(form, modifiers)
                        forEachSource { rund(CAPTURE_COMMAND) }
                    }
                }
            }
        }
        val commandException = vm.builtins[BuiltinExceptionKind.COMMAND].name
        return SOURCE_FORMS.map { form ->
            val shown = mutableListOf<String>()
            var caught = ""
            val executed = captureSources {
                caught = vm.withSource(context.recordingMessages(shown)) {
                    call(form.signature(0))
                    takeCaughtException()
                }
            }
            val passed = expected != null && caught.startsWith("$commandException: ") && expected in caught &&
                shown.isEmpty() && executed.isEmpty()
            val detail = if (passed) "" else
                " / 期待値 $commandException: …${expected ?: "（execute が失敗しなかった）"}…" +
                    "、自動で表示されたメッセージ $shown（期待値 []）、実行されたコマンド ${executed.size} 件（期待値 0 件）"
            judge("srcfail", passed, "$label ${form.instruction}", "捕捉: $caught$detail")
        }.all { it }
    }

    /** `srcfail` の中で、成功するはずの [case] を `execute` と比べる。文脈へ何かが表示されたときも NG とする。 */
    private fun CommandSourceStack.checkSuccess(note: String, case: SourceCase): Boolean {
        val vm = scenarioVm {
            for (form in SOURCE_FORMS) {
                function(form.signature(0)) {
                    expand(form, case.modifiers)
                    forEachSource { rund(CAPTURE_COMMAND) }
                    append(I.RET)
                }
            }
        }
        val shown = mutableListOf<String>()
        val matched = compareWithExecute("srcfail", vm, 0, case, note, recordingMessages(shown))
        if (shown.isEmpty()) return matched
        return judge("srcfail", false, "[${case.modifiers}]$note", "自動で表示されたメッセージ $shown（期待値 []）")
    }

    /**
     * [case] の修飾を、Minecraft の `execute` と、[vm] の [index] 番の関数の 2 つの形で実行し、記録した source を比べて
     * 1 行で表示する。
     */
    private fun CommandSourceStack.compareWithExecute(
        scenario: String,
        vm: Mcvm,
        index: Int,
        case: SourceCase,
        note: String = "",
        context: CommandSourceStack = this,
    ): Boolean {
        fun captured(run: () -> Unit): Captured {
            var error: String? = null
            val sources = captureSources {
                discardingNewMarkers(case.summons) {
                    try {
                        run()
                    } catch (e: McvmRuntimeException) {
                        error = e.message
                    }
                }
            }
            return Captured(sources.map { it.view(case.summons) }, error)
        }

        val byExecute = captured { context.execute(case.modifiers) }
        val byVm = SOURCE_FORMS.associate { form ->
            form.instruction to captured { vm.withSource(context) { call(form.signature(index)) } }
        }
        val passed = byVm.values.all { it == byExecute } && (case.count == null || byExecute.views.size == case.count)
        val detail = if (passed) {
            "${byExecute.views.size} 件 ${byExecute.views.map { it.entity }}"
        } else {
            "期待する件数 ${case.count ?: "（不定）"} / execute: $byExecute / " +
                byVm.entries.joinToString(" / ") { (form, result) -> "$form: $result" }
        }
        return judge(scenario, passed, "[${case.modifiers}]$note", detail)
    }

    /** [block] の実行中に `say <CAPTURE_MARKER>` を実行した source を、実行された順に返す。 */
    private fun captureSources(block: () -> Unit): List<CommandSourceStack> {
        val sources = mutableListOf<CommandSourceStack>()
        capturedSources = sources
        try {
            block()
        } finally {
            capturedSources = null
        }
        return sources
    }

    /** Minecraft 自身の `execute` で、[modifiers] を付けて記録用の `say` を実行する。VM は使わない。 */
    private fun CommandSourceStack.execute(modifiers: String) =
        server.commands.performPrefixedCommand(this, "execute $modifiers run $CAPTURE_COMMAND")

    /** Minecraft 自身が `execute <modifiers>` で表示するエラー文（1 行目）。失敗しなければ null。 */
    private fun CommandSourceStack.executeError(modifiers: String): String? {
        val shown = mutableListOf<String>()
        server.commands.performPrefixedCommand(recordingMessages(shown, forward = false), "execute $modifiers")
        return shown.firstOrNull()
    }

    /** この文脈へ表示されるメッセージを [shown] に記録する文脈。[forward] なら、元の文脈にもそのまま表示する。 */
    private fun CommandSourceStack.recordingMessages(
        shown: MutableList<String>,
        forward: Boolean = true,
    ): CommandSourceStack {
        val original = this
        return withSource(object : CommandSource {
            override fun sendSystemMessage(message: Component) {
                shown += message.string
                if (forward) original.sendSystemMessage(message)
            }

            override fun acceptsSuccess(): Boolean = true
            override fun acceptsFailure(): Boolean = true
            override fun shouldInformAdmins(): Boolean = false
        })
    }

    /** source の比べる内容。[summoned] なら、作るたびに別のエンティティになるため、種類だけを比べる。 */
    private fun CommandSourceStack.view(summoned: Boolean): SourceView {
        val executor = entity
        val name = when {
            executor == null -> "（エンティティなし）"
            summoned -> executor.type.toString()
            else -> executor.label
        }
        return SourceView(name, position, rotation.y, rotation.x, level.dimension().identifier().toString(), anchor)
    }

    /** 確認用のエンティティなら個別の名前、それ以外なら名前と UUID。 */
    private val Entity.label: String
        get() = entityTags().firstOrNull { it.startsWith(SOURCE_LABEL) }?.removePrefix(SOURCE_LABEL)
            ?: "${name.string}(${stringUUID.take(8)})"

    /** [enabled] なら、[block] の実行中に増えたマーカーを、失敗しても削除する（修飾 `summon` の後片付け）。 */
    private fun CommandSourceStack.discardingNewMarkers(enabled: Boolean, block: () -> Unit) {
        if (!enabled) return block()
        fun markers(): Set<Entity> = level.allEntities.filterTo(mutableSetOf()) { it is Marker }
        val before = markers()
        try {
            block()
        } finally {
            (markers() - before).forEach { it.discard() }
        }
    }

    /**
     * 確認用の防具立てを [source] の近くに作って [block] を実行し、失敗しても削除する。前回の残りがあれば先に削除する。
     *
     * 近い順（a, b, c）と作る順（c, a, b）を変え、向きも 1 体ごとに変える。`pair` の片方はワールドの上端より上に置く。
     */
    private fun <R> withSourceTestEntities(source: CommandSourceStack, block: () -> R): R {
        val quiet = source.withSuppressedOutput()
        fun command(text: String) = source.server.commands.performPrefixedCommand(quiet, text)
        fun nbt(name: String, tag: String, extra: String = ""): String =
            "{Tags:[\"$SOURCE_TAG\",\"$tag\",\"$SOURCE_LABEL$name\"],NoGravity:1b,Invisible:1b$extra}"

        val removeAll = "kill @e[tag=$SOURCE_TAG]"
        command(removeAll)
        try {
            command("summon armor_stand ~3 ~ ~ ${nbt("c", "mcvm_src_target", ",Rotation:[120f,-20f]")}")
            command("summon armor_stand ~1 ~ ~ ${nbt("a", "mcvm_src_target", ",Rotation:[30f,10f]")}")
            command("summon armor_stand ~ ~ ~2 ${nbt("b", "mcvm_src_target", ",Rotation:[-75f,40f]")}")
            val rider = "{id:\"minecraft:armor_stand\",${nbt("passenger", "mcvm_src_ride").drop(1)}"
            command("summon armor_stand ~-2 ~ ~ ${nbt("vehicle", "mcvm_src_ride", ",Passengers:[$rider]")}")
            command("summon armor_stand ~ ~ ~ ${nbt("low", "mcvm_src_pair")}")
            command("summon armor_stand ~ ${source.level.maxY + 10} ~ ${nbt("high", "mcvm_src_pair")}")
            return block()
        } finally {
            command(removeAll)
        }
    }

    /** 記録用の `say` を実行できるか。できなければ（権限不足など）、その旨を表示する。 */
    private fun CommandSourceStack.canCapture(scenario: String): Boolean {
        val captured = captureSources { server.commands.performPrefixedCommand(withSuppressedOutput(), CAPTURE_COMMAND) }
        if (captured.size == 1) return true
        fail("$scenario: say を実行できない。チートを許可したワールドか、OP の権限で実行すること")
        return false
    }

    /** 確認 1 つの結果を「[scenario]: OK / NG [subject] [detail]」で表示し（NG は赤字）、[passed] を返す。 */
    private fun CommandSourceStack.judge(scenario: String, passed: Boolean, subject: String, detail: String): Boolean {
        if (passed) info("$scenario: OK $subject $detail") else fail("$scenario: NG $subject $detail")
        return passed
    }

    private fun CommandSourceStack.summarize(scenario: String, results: List<Boolean>) {
        val count = "${results.count { it }} / ${results.size}"
        if (results.all { it }) {
            info("$scenario: まとめ: すべて OK（$count）。ほかに $scenario: で始まらない行が出ていないことも確認")
        } else {
            fail("$scenario: まとめ: NG あり（OK $count）。上の NG の行を確認")
        }
    }

    /** [form] の命令で [modifiers] を展開する命令を書き込む。 */
    private fun FrameImage.expand(form: SourceForm, modifiers: String) = when (form) {
        SourceForm.DYNAMIC -> {
            text(modifiers)
            append(I.SRC_WITH)
        }
        SourceForm.FIXED -> {
            append(I.SRC_WITHD)
            appendIndex(addStringPool(modifiers))
        }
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
        capturedSources = null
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

/** 一番上の反復要素の source を順に切り替えながら [body] をくり返す命令を書き込む。終わると次の命令へ続く。 */
private fun FrameImage.forEachSource(body: FrameImage.() -> Unit) {
    val loop = createAnchor()
    val end = createAnchor()
    placeAnchor(loop)
    append(I.SRC_NEXT)
    appendIndex(end)
    body()
    append(I.JMP)
    appendIndex(loop)
    placeAnchor(end)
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
