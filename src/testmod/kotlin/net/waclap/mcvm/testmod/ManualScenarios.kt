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
import net.waclap.mcvm.minecraft.currentSource
import net.waclap.mcvm.minecraft.popSource
import net.waclap.mcvm.minecraft.pushSource
import net.waclap.mcvm.minecraft.sourceDepth
import net.waclap.mcvm.minecraft.withSource
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.getInt
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.model.set
import java.lang.ref.WeakReference
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * ゲーム内手動確認のシナリオ M1〜M11, M14（要件 7.3）と、固定コマンドの解析結果の保持の確認 `cache`
 * （vm-command-parse-cache の要件 7.4）、ネイティブ関数からの例外の送出の確認 `throw` / `throwcmd` / `throwcontext`
 * （vm-native-throw）、修飾の展開と `execute` の一致の確認 `src` / `srcfail`、入れ子の反復と巻き戻しの確認 `srcunwind`、
 * 修飾の解析結果の再利用の確認 `srccache`（vm-source-instructions）、保護版のコマンド命令の確認 `safe`。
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
        "srcunwind" to ::sourceUnwind,
        "srccache" to ::sourceCache,
        "safe" to ::safe,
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
     * 本文が [CAPTURE_MARKER] なら、`src` で始まる名前のシナリオか `safe` の記録中であれば `say` を実行した [source] を記録し、放送は止める。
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

    // ---- src / srcfail / srcunwind / srccache: 修飾の展開と反復（vm-source-instructions） ----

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
     * 手動の手順（1. と 2. は `src` で始まる名前のシナリオに共通の準備）:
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

    /**
     * 修飾 1 つ分の確認。[count] は期待する件数（地形によって変わるものは null）、[summons] はマーカーを作る修飾かどうか、
     * [order] は期待する実行者の順（`execute` と比べるだけでよいものは null）。
     */
    private class SourceCase(
        val modifiers: String,
        val count: Int?,
        val summons: Boolean = false,
        val order: List<String>? = null,
    )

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
        val passed = byVm.values.all { it == byExecute } &&
            (case.count == null || byExecute.views.size == case.count) &&
            (case.order == null || byExecute.views.map { it.entity } == case.order)
        val detail = if (passed) {
            "${byExecute.views.size} 件 ${byExecute.views.map { it.entity }}"
        } else {
            "期待する件数 ${case.count ?: "（不定）"}${case.order?.let { "、期待する順 $it" } ?: ""} / execute: $byExecute / " +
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
        fun command(text: String) = source.quietly(text)
        fun nbt(name: String, tag: String, extra: String = ""): String = testEntityNbt(name, tag, extra)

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

    /** 確認用の防具立ての NBT。すべてに [SOURCE_TAG] を付けるため、[withSourceTestEntities] の終わりに削除される。 */
    private fun testEntityNbt(name: String, tag: String, extra: String = ""): String =
        "{Tags:[\"$SOURCE_TAG\",\"$tag\",\"$SOURCE_LABEL$name\"],NoGravity:1b,Invisible:1b$extra}"

    /** 結果を表示せずに、Minecraft のコマンド [text] を実行する（確認用のエンティティの準備と片付け）。 */
    private fun CommandSourceStack.quietly(text: String) =
        server.commands.performPrefixedCommand(withSuppressedOutput(), text)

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

    // ---- srcunwind: 入れ子の反復と巻き戻し ----

    /**
     * `srcunwind`: 入れ子の反復と `break` の source の順序、例外と打ち切りの後の source の深さと現在の source を確認する
     * （vm-source-instructions の要件 5.2, 5.4, 8.6）。
     *
     * 手動の手順（準備は [sourceExpansion] の 1. と 2. と同じ）:
     * 1. チャットで `!mcvm srcunwind` を実行する。
     * 2. すべての行が `srcunwind: OK` で始まることを確認する（`NG` は赤字で、期待値と実際の値が続く）。行は次の順に出る。
     *    - `[修飾] 入れ子 n 段`: 段ごとに `src_with` / `src_withd` を入れ子にした結果が、
     *      修飾を 1 つにつないだ `execute` と一致する。
     *    - `break`: 内側と外側の反復を、どちらも b の番で `src_pop` により抜ける。内側を抜けた後は外側の source、
     *      外側を抜けた後は元の source でコマンドが実行される。
     *    - `反復の中で捕捉`: 反復の本体の中の `try` で捕捉すると、外側の反復の位置と source が保たれ、次の反復へ進む。
     *    - `反復の外で捕捉`: 反復の外の `try` で捕捉すると、深さと source が、反復を始める前に戻る。
     *    - `捕捉しない例外` / `命令数の上限による打ち切り`: Kotlin へ例外が届いたとき、深さと source が呼び出しの前に戻る。
     *    例外の行では、外側の反復・内側の反復・ネイティブ関数が `pushSource` で積んだままの要素の 3 つが、
     *    元の source の上に積まれた状態（深さ 4）で例外を起こす。
     * 3. 最後の行が `srcunwind: まとめ: すべて OK（n / n）` で始まれば合格。まとめの行が出ずに
     *    `srcunwind: IllegalStateException: …` などの赤字で終わったときは、source が残っているので不合格とする。
     * 4. 確認用の防具立てが残っていないことを、`/execute if entity @e[tag=mcvm_src]` が失敗することで確認する。
     *
     * 打ち切りは、小さい上限を持つ専用の VM で起こすため、ほかの VM やゲームルールの上限は変えない。
     */
    private fun sourceUnwind(source: CommandSourceStack) {
        if (!source.canCapture("srcunwind")) return
        val passed = withSourceTestEntities(source) {
            checkNestedIterations(source) + checkBreak(source) + checkExceptions(source)
        }
        source.summarize("srcunwind", passed)
    }

    /** 3 体をそれぞれの位置で実行者にする修飾と、位置を変えずに近い順に実行者にする修飾。 */
    private const val EACH_TARGET: String = "as $NEAREST at @s"
    private const val EACH_NEAREST: String = "as $NEAREST"

    /** `srcunwind` で入れ子にする修飾（外側から順）と、最も内側の本体が実行される回数。 */
    private val NESTED_CASES: List<Pair<List<String>, Int>> = listOf(
        listOf(EACH_NEAREST, "at $NEAREST") to 9,
        listOf(EACH_TARGET, "positioned ^ ^ ^1 as $NEAREST") to 9,
        listOf(EACH_NEAREST, "at @s", EACH_NEAREST) to 9,
        listOf(EACH_TARGET, "as $NO_TARGETS") to 0,
    )

    /** 入れ子の反復の最も内側の source が、修飾を 1 つにつないだ `execute` と同じ内容と順序になる。 */
    private fun checkNestedIterations(source: CommandSourceStack): List<Boolean> {
        fun FrameImage.nest(form: SourceForm, levels: List<String>) {
            expand(form, levels.first())
            forEachSource {
                val inner = levels.drop(1)
                if (inner.isEmpty()) rund(CAPTURE_COMMAND) else nest(form, inner)
            }
        }

        val vm = scenarioVm {
            NESTED_CASES.forEachIndexed { index, (levels, _) ->
                for (form in SOURCE_FORMS) {
                    function(form.signature(index)) {
                        nest(form, levels)
                        append(I.RET)
                    }
                }
            }
        }
        return NESTED_CASES.mapIndexed { index, (levels, count) ->
            val case = SourceCase(levels.joinToString(" "), count)
            source.compareWithExecute("srcunwind", vm, index, case, " 入れ子 ${levels.size} 段")
        }
    }

    /** ある時点の source スタックの深さと、現在の source の内容（無ければ null）。 */
    private data class SourceState(val depth: Int, val current: SourceView?) {
        override fun toString(): String = "深さ $depth $current"
    }

    private fun Mcvm.sourceState(): SourceState = SourceState(sourceDepth, currentSource?.view(summoned = false))

    /** 呼び出しの前の深さ（[withSource] で積んだ 1 つ）。 */
    private const val BASE_DEPTH: Int = 1

    /** 外側と内側の反復要素と、[leakSource] の要素が積まれた深さ。 */
    private const val FAILING_DEPTH: Int = BASE_DEPTH + 3

    /** 打ち切りの確認用の VM の命令数の上限。打ち切りの前の命令をすべて実行できる大きさにする。 */
    private const val UNWIND_LIMIT: Int = 1_000

    /** 内側と外側の反復を、どちらも b の番で `src_pop` により抜ける。 */
    private fun checkBreak(source: CommandSourceStack): List<Boolean> {
        val outer = source.executedViews(EACH_TARGET)
        val inner = source.executedViews("$EACH_TARGET $EACH_NEAREST").chunked(TARGET_COUNT)
        val executed = outer.zip(inner).throughB { (each, _) -> each }.flatMap { (each, nested) ->
            listOf(each) + nested.throughB { it } + each
        }
        return SOURCE_FORMS.map { form ->
            source.checkUnwind("${form.instruction} break", emptyList(), executed) {
                expand(form, EACH_TARGET)
                forEachSource { outerEnd ->
                    rund(CAPTURE_COMMAND)
                    expand(form, EACH_NEAREST)
                    forEachSource { innerEnd ->
                        rund(CAPTURE_COMMAND)
                        breakAtB(innerEnd)
                    }
                    rund(CAPTURE_COMMAND)
                    breakAtB(outerEnd)
                }
            }
        }
    }

    /** 先頭から、[view] の実行者が b である要素まで（b を含む）。 */
    private fun <T> List<T>.throughB(view: (T) -> SourceView): List<T> =
        take(indexOfFirst { view(it).entity == BREAK_TARGET } + 1)

    /** 例外を、反復の中・外で捕捉したとき、捕捉しなかったときと、打ち切りのときの深さと現在の source。 */
    private fun checkExceptions(source: CommandSourceStack): List<Boolean> {
        val base = source.view(summoned = false)
        val outer = source.executedViews(EACH_TARGET)
        val failing = source.executedViews("$EACH_TARGET $EACH_NEAREST").chunked(TARGET_COUNT)
            .map { SourceState(FAILING_DEPTH, it.first().copy(position = Vec3.ZERO)) }

        /** 反復要素の上に source を積んだまま、[fail] で例外を起こす。 */
        fun FrameImage.failInside(form: SourceForm, fail: FrameImage.() -> Unit) {
            expand(form, EACH_NEAREST)
            forEachSource {
                call(LEAK_SOURCE)
                call(OBSERVE)
                fail()
            }
        }

        fun FrameImage.observeAndCapture() {
            call(OBSERVE)
            rund(CAPTURE_COMMAND)
        }

        return SOURCE_FORMS.flatMap { form ->
            val failures = listOf<Pair<String, FrameImage.() -> Unit>>(
                "コマンドの失敗" to { rund(UNKNOWN_COMMAND) },
                "展開の失敗" to { expand(form, UNKNOWN_COMMAND) },
            )
            val caught = failures.flatMap { (cause, fail) ->
                listOf(
                    source.checkUnwind(
                        "${form.instruction} 反復の中で捕捉（$cause）",
                        states = failing.zip(outer).flatMap { (before, each) ->
                            listOf(before, SourceState(BASE_DEPTH + 1, each))
                        },
                        executed = outer,
                    ) {
                        expand(form, EACH_TARGET)
                        forEachSource { tryCatch({ failInside(form, fail) }) { observeAndCapture() } }
                    },
                    source.checkUnwind(
                        "${form.instruction} 反復の外で捕捉（$cause）",
                        states = failing.take(1) + SourceState(BASE_DEPTH, base),
                        executed = listOf(base),
                    ) {
                        tryCatch({
                            expand(form, EACH_TARGET)
                            forEachSource { failInside(form, fail) }
                        }) { observeAndCapture() }
                    },
                    source.checkUnwind(
                        "${form.instruction} 捕捉しない例外（$cause）",
                        states = failing.take(1),
                        executed = emptyList(),
                        thrown = McvmRuntimeException::class.java,
                    ) {
                        expand(form, EACH_TARGET)
                        forEachSource { failInside(form, fail) }
                    },
                )
            }
            caught + source.checkUnwind(
                "${form.instruction} 命令数の上限による打ち切り",
                states = failing.take(1),
                executed = emptyList(),
                thrown = McvmInstructionLimitException::class.java,
                maxInstruction = UNWIND_LIMIT,
            ) {
                // 打ち切りは例外テーブルでは捕捉されないため、ハンドラーの記録は残らない
                tryCatch({
                    expand(form, EACH_TARGET)
                    forEachSource { failInside(form) { jumpToSelf() } }
                }) { observeAndCapture() }
            }
        }
    }

    /** [checkUnwind] の VM に登録するネイティブ関数と、確認する関数。 */
    private const val LEAK_SOURCE: String = "leakSource()"
    private const val OBSERVE: String = "observe()"
    private const val IS_BREAK_TARGET: String = "isBreakTarget()"
    private const val UNWIND_MAIN: String = "main()"

    /** `break` する番の実行者と、コマンドとしても修飾としても誤りになる文字列。 */
    private const val BREAK_TARGET: String = "b"
    private const val UNKNOWN_COMMAND: String = "mcvm_none"

    /** 現在の source の実行者が b なら、一番上の反復要素を取り除いて [end] へ移る。 */
    private fun FrameImage.breakAtB(end: Int) {
        val next = createAnchor()
        call(IS_BREAK_TARGET)
        append(I.SETF, I.JEL)
        appendIndex(next)
        append(I.SRC_POP, I.JMP)
        appendIndex(end)
        placeAnchor(next)
    }

    /**
     * [body] を 1 回呼び出し、途中と終わった後の source スタックの状態と、実行されたコマンドの source を確認して 1 行で表示する。
     *
     * 終わった後は、深さが [BASE_DEPTH]、現在の source が呼び出しの前と同じオブジェクトで、
     * 続けて実行したコマンドもその source で実行されることを、いつも確認する。
     *
     * @param states [body] の中の `observe()` が記録するはずの状態。
     * @param executed [body] の中の `say` が実行されるはずの source。
     * @param thrown Kotlin へ届くはずの例外のクラス。正常に終わるはずなら null。
     */
    private fun CommandSourceStack.checkUnwind(
        subject: String,
        states: List<SourceState>,
        executed: List<SourceView>,
        thrown: Class<out McvmRuntimeException>? = null,
        maxInstruction: Int = 65_536,
        body: FrameImage.() -> Unit,
    ): Boolean {
        val base = this
        val actualStates = mutableListOf<SourceState>()
        val vm = scenarioVm(maxInstruction) { vm ->
            // 積んだまま戻る。例外と打ち切りの巻き戻しは、この要素も取り除く
            native(LEAK_SOURCE) { vm.currentSource?.let { vm.pushSource(it.withPosition(Vec3.ZERO)) } }
            native(OBSERVE) { actualStates += vm.sourceState() }
            native(IS_BREAK_TARGET) { vm.pushInt(if (vm.currentSource?.entity?.label == BREAK_TARGET) 1 else 0) }
            function(UNWIND_MAIN) {
                body()
                append(I.RET)
            }
        }
        var actualThrown: McvmRuntimeException? = null
        var after: SourceState? = null
        var restored = false
        val actualExecuted = captureSources {
            vm.withSource(base) {
                try {
                    call(UNWIND_MAIN)
                } catch (e: McvmRuntimeException) {
                    actualThrown = e
                }
                after = sourceState()
                restored = currentSource === base
                this.run(CAPTURE_COMMAND)
            }
        }.map { it.view(summoned = false) }

        val expectedAfter = SourceState(BASE_DEPTH, view(summoned = false))
        val expectedExecuted = executed + view(summoned = false)
        val passed = actualStates == states && actualExecuted == expectedExecuted &&
            after == expectedAfter && restored && actualThrown?.javaClass == thrown
        val depths = "途中の深さ ${actualStates.map { it.depth }}、終了後の深さ ${after?.depth}、" +
            "実行者の順 ${actualExecuted.map { it.entity }}"
        val detail = if (passed) depths else {
            "期待値 途中 $states、終了後 $expectedAfter（同じ source）、実行 $expectedExecuted、" +
                "例外 ${thrown?.simpleName ?: "なし"} / 実際の値 途中 $actualStates、" +
                "終了後 $after（${if (restored) "同じ" else "別の"} source）、実行 $actualExecuted、" +
                "例外 ${actualThrown?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "なし"}"
        }
        return judge("srcunwind", passed, subject, detail)
    }

    /** Minecraft 自身の `execute` で [modifiers] を付けて実行したときの source の内容。 */
    private fun CommandSourceStack.executedViews(modifiers: String): List<SourceView> =
        captureSources { execute(modifiers) }.map { it.view(summoned = false) }

    // ---- srccache: 修飾の解析結果の再利用 ----

    /**
     * `srccache`: `src_withd` の解析結果を再利用しても、対象がその時点の状態で選び直され、`src_with` と `execute` と同じ結果に
     * なることと、権限の低い source で同じ文字列を使ったときに、再利用しない場合と同じ失敗になることを確認する
     * （vm-source-instructions の要件 7.2, 7.3, 7.6, 7.8, 8.6）。
     *
     * 手動の手順（準備は [sourceExpansion] の 1. と 2. と同じ。スーパーフラットなど、バイオームが平原の場所に立つ）:
     * 1. チャットで `!mcvm srccache` を実行する。1 行目に `srccache: 実行 1 回目`、`コマンドツリー: 初回`、`サーバー: 初回` と出る。
     * 2. 続く行がすべて `srccache: OK` で始まり、最後の行が `srccache: まとめ: すべて OK（n / n）` で始まることを確認する。
     *    `if biome` の行は平原なら `1 件`、`if predicate` の行は `1 件` になる。
     *    平原以外では `if biome` が `0 件` になり、`OK` でも 5. の確認にはならない。
     * 3. もう一度 `!mcvm srccache` を実行する。1 行目が `実行 2 回目`、コマンドツリーもサーバーも `前回と同じ` になり、
     *    結果は 2. と同じになる。
     * 4. `/reload` を実行し、終わってから `!mcvm srccache` を実行する。1 行目のコマンドツリーが `置き換わった`、サーバーは
     *    `前回と同じ` になり、結果は 2. と同じになる（7.8）。
     * 5. ワールドを抜け、ゲームを終了せずに別のワールド（チートを許可した、平原の場所）に入り、`!mcvm srccache` を実行する。
     *    1 行目のコマンドツリーもサーバーも `置き換わった` になり、結果は 2. と同じになる（7.8）。
     * 6. （省略可）`/reload` でデータパックの変更が反映されることを確認する。ワールドのフォルダーの `datapacks/mcvm_reload/` に
     *    次の 2 つのファイルを置いて `/reload` し、`!mcvm srccache` を実行すると、`if predicate` の行が `OK … 0 件 []` に変わる。
     *    `/datapack disable "file/mcvm_reload"` の後にもう一度実行すると、`1 件` に戻る。
     *    - `pack.mcmeta`: `{"pack":{"description":"mcvm","min_format":107,"max_format":107}}`
     *    - `data/mcvm_testmod/predicate/reload_check.json`: `{"condition":"minecraft:any_of","terms":[]}`
     *
     * この確認で分かることと、分からないこと:
     * - VM と、[CACHE_CASES] の固定の文字列は、ゲームを終了するまで同じものを使い続ける。古い解析結果が残って使われれば、
     *   5. の `if biome`（前のワールドのバイオームを指したまま）と、6. の `if predicate`（古い条件のまま）が
     *   `execute` と食い違い、`NG` になる。
     * - 4. だけでは、データの中身が変わらないため、古い解析結果が使われても `NG` にはならない。`/reload` でコマンドツリーが
     *   置き換わったことと、その後も正しく動くことだけが分かる。
     * - 解析結果が実際に再利用されたか、破棄されたかは、本体の内部の状態なので表示できない。保持と破棄の規則は単体テストで
     *   確かめている。このシナリオは、結果が再利用しない場合と同じであることだけを確かめる。
     * - 権限の確認では、保持が権限レベルごとに分かれていることも、失敗が同じになる理由になる。バニラのコマンドだけでは
     *   両者を区別できないため、どちらの仕組みが働いたかは分からない。
     */
    private fun sourceCache(source: CommandSourceStack) {
        if (!source.canCapture("srccache")) return
        source.announceCacheRun()
        val level = (source.permissions() as? LevelBasedPermissionSet)?.level()
        val reusable = source.judge(
            "srccache",
            level != null,
            "解析結果を再利用できる文脈",
            "権限レベル ${level ?: "なし（毎回解析されるため、再利用の確認にならない）"}",
        )
        val passed = withSourceTestEntities(source) {
            checkReselection(source) + checkReloadedData(source) +
                checkPermissions(source, "高い権限が先", listOf(true, false, true)) +
                checkPermissions(source, "低い権限が先", listOf(false, true, false))
        }
        source.summarize("srccache", passed + reusable)
    }

    /** `srccache` を実行した回数（ゲームを終了するまで、ワールドを開き直しても続く）。 */
    private var cacheRuns: Int = 0

    /** 前回の `srccache` のコマンドツリーとサーバー。閉じたワールドを残さないように、弱い参照で持つ。 */
    private var previousTree: WeakReference<Any>? = null
    private var previousServer: WeakReference<Any>? = null

    /** 実行の回数と、前回の実行からコマンドツリーとサーバーが置き換わったかを表示する。 */
    private fun CommandSourceStack.announceCacheRun() {
        fun WeakReference<Any>?.comparedWith(current: Any): String = when {
            this == null -> "初回"
            get() === current -> "前回と同じ"
            else -> "置き換わった"
        }

        cacheRuns++
        val tree = server.commands.dispatcher
        info(
            "srccache: 実行 $cacheRuns 回目（同じ VM と同じ固定の文字列を使い続ける）、" +
                "コマンドツリー: ${previousTree.comparedWith(tree)}、サーバー: ${previousServer.comparedWith(server)}",
        )
        previousTree = WeakReference(tree)
        previousServer = WeakReference(server)
    }

    /** 実行をまたいで使い続ける固定の修飾。添字は [cacheVm] の関数の番号になる。 */
    private val CACHE_CASES: List<SourceCase> = listOf(
        SourceCase(EACH_TARGET, TARGET_COUNT),
        SourceCase("if biome ~ ~ ~ minecraft:plains", null),
        SourceCase("if predicate mcvm_testmod:reload_check", null),
    )

    /** 実行をまたいで使い続ける VM。`/reload` やワールドの入り直しの後も、作り直さない。 */
    private val cacheVm: Mcvm by lazy {
        scenarioVm {
            CACHE_CASES.forEachIndexed { index, case ->
                for (form in SOURCE_FORMS) {
                    function(form.signature(index)) {
                        expand(form, case.modifiers)
                        forEachSource { rund(CAPTURE_COMMAND) }
                        append(I.RET)
                    }
                }
            }
        }
    }

    /** 同じ修飾をくり返す間に、起点と対象を変える。毎回、その時点の状態で選び直される（要件 7.2, 7.3）。 */
    private fun checkReselection(source: CommandSourceStack): List<Boolean> {
        fun check(note: String, vararg order: String, context: CommandSourceStack = source): Boolean {
            val case = SourceCase(EACH_TARGET, order.size, order = order.asList())
            return source.compareWithExecute("srccache", cacheVm, 0, case, "（$note）", context)
        }

        val before = listOf(
            check("1 回目", "a", "b", "c"),
            check("2 回目", "a", "b", "c"),
            check("起点を c の近くにする", "c", "a", "b", context = source.withPosition(source.position.add(4.0, 0.0, 0.0))),
        )
        source.quietly("tp $TARGET_A ~6 ~ ~")
        val moved = check("a を遠くへ動かした後", "b", "c", "a")
        source.quietly("summon armor_stand ~ ~ ~4 ${testEntityNbt("d", "mcvm_src_target")}")
        val added = check("d を加えた後", "b", "c", "d", "a")
        source.quietly("kill @e[tag=mcvm_src_is_b]")
        val removed = check("b を取り除いた後", "c", "d", "a")
        return before + moved + added + removed
    }

    /** ワールドのレジストリーとデータパックの内容を、解析の時点で参照する修飾（要件 7.8）。 */
    private fun checkReloadedData(source: CommandSourceStack): List<Boolean> =
        CACHE_CASES.withIndex().drop(1).map { (index, case) -> source.compareWithExecute("srccache", cacheVm, index, case) }

    /** 1 回の展開と反復の結果。[error] は捕捉した例外の説明（無ければ null）。 */
    private data class CacheOutcome(val error: String?, val executed: List<SourceView>) {
        override fun toString(): String = if (error == null) "成功 ${executed.size} 件" else "失敗 $error（${executed.size} 件）"
    }

    /**
     * 同じ固定の文字列を、[highPermissions] の順に権限を変えて（true は元の権限、false は下げた権限）展開する（要件 7.6）。
     *
     * どの順でも、元の権限では成功し、下げた権限では `execute` と同じエラー文で失敗して、`src_withd` の結果は
     * 解析結果を保持しない `src_with` と同じになる。前の実行の保持が残っていると順序の確認にならないため、
     * 修飾の文字列は実行の回数と [label] ごとに変える。
     */
    private fun checkPermissions(source: CommandSourceStack, label: String, highPermissions: List<Boolean>): List<Boolean> {
        val order = if (highPermissions.first()) "high" else "low"
        val modifiers = "as @e[tag=mcvm_src_target,tag=!mcvm_run_${cacheRuns}_$order,sort=nearest]"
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
        val lowered = source.withPermission(LevelBasedPermissionSet.ALL)
        val denied = lowered.executeError(modifiers)
        val allowed = source.executedViews(modifiers)

        fun outcome(form: SourceForm, context: CommandSourceStack): CacheOutcome {
            var error: String? = null
            val executed = captureSources {
                vm.withSource(context) {
                    call(form.signature(0))
                    if (stackDepth(StackType.OBJECT) > 0) error = takeCaughtException()
                }
            }
            return CacheOutcome(error, executed.map { it.view(summoned = false) })
        }

        return highPermissions.mapIndexed { index, high ->
            val context = if (high) source else lowered
            val fixed = outcome(SourceForm.FIXED, context)
            val dynamic = outcome(SourceForm.DYNAMIC, context)
            val error = fixed.error
            val expected = if (high) {
                fixed == CacheOutcome(null, allowed) && allowed.size == TARGET_COUNT
            } else {
                denied != null && error != null && error.startsWith("$commandException: ") && denied in error &&
                    fixed.executed.isEmpty()
            }
            val passed = expected && fixed == dynamic
            val expectation = if (high) "成功 $TARGET_COUNT 件" else "失敗 $commandException: …$denied…"
            val detail = if (passed) "$fixed" else "期待値 $expectation / src_withd: $fixed / src_with: $dynamic"
            source.judge("srccache", passed, "$label ${index + 1} 回目（${if (high) "元の" else "下げた"}権限）", detail)
        }
    }

    // ---- safe: 保護版のコマンド命令 ----

    /**
     * `safe`: 保護版の命令 `srun` / `seval` / `srund` / `sevald` / `srunall` が、実行の失敗だけを保護し、解析の失敗は
     * 対応する既存の命令（`run` / `eval` / `rund` / `evald` / `runall`）と同じメッセージの例外にすることを確認する。
     *
     * 手動の手順（準備は [sourceExpansion] の 1. と 2. と同じ）:
     * 1. チャットで `!mcvm safe` を実行する。
     * 2. まとめの行までが、次の順にすべて `safe: OK` で始まることを確認する（`NG` は赤字で、期待と違う命令ごとの結果が続く）。
     *    1 つの行で 5 つの命令と、対応する既存の命令を [SAFE_REPEAT] 回ずつ実行して比べる。固定の命令（`srund` / `sevald` /
     *    `srunall`）の 2 回目以降は、解析結果の保持の規則を通る（解析できない文字列は、毎回解析する扱いになる）。
     *    - 成功: 既存の命令と同じ結果になる。
     *    - 実行の失敗（対象が見つからない）: 既存の命令は例外になる。保護版は次の命令へ進み、`seval` / `sevald` だけが `0` を積む。
     *      文脈へ表示されたメッセージは、既存の命令と同じになる。
     *    - 解析の失敗（構文の間違い・存在しないコマンド・途中で終わるコマンド・権限の不足）: 保護版も `mcvm.lang.CommandException` に
     *      なり、メッセージが既存の命令と同じになる。`command failed: <コマンド>: ` に続く内容は、途中で終わるコマンドでは `unknown command: <コマンド>`、
     *      ほかは Minecraft のエラー文（ゲームの言語設定に従う）。
     *    - `runall`: 最初の失敗で終わる（`[10]`）。`srunall`: 失敗したコマンドの後も続く（`[10, 20, 30]`）。
     *      `srunall`（途中に解析の失敗）: その時点で例外になる（`[10, 20]`）。数は、実行されたコマンドの印（水平の向き）である。
     * 3. `safe: まとめ: すべて OK（n / n）` と出ることを確認する。
     * 4. チャットの比較: `safe: ==== チャットの比較` の行の後に、同じコマンドを `run`（失敗は `try` で捕捉）と `srun` で 1 回ずつ
     *    実行した表示が、見出しの行に続いて出る。次の 2 組のそれぞれで、`run` の見出しと `srun` の見出しの下の表示が、
     *    文言・色・行数とも同じであることを目で確かめる。
     *    - 失敗: エンティティが見つからない旨の赤字が 1 行ずつ。
     *    - 成功: ゲーム内時刻の表示が 1 行ずつ（ゲームルールでコマンドの結果の表示を切っていれば、どちらも出ない）。
     * 5. 名前の扱い: `safe: 参考` で始まる行に、存在しない目的と、存在しない関数の名前を使ったコマンドが、命令ごとに
     *    「保護された」か「例外になった」か、既存の命令ではどのメッセージになるかが表示される。
     *    合否の判定には含めない。表示された内容を控える。
     * 6. `safe: 終わり` の行が出ることを確認する。
     *
     * 使うコマンドは、読み取りだけのものと、放送を止める `say` だけである。エンティティ・目的・関数は作らず、ワールドの内容は変えない。
     */
    private fun safe(source: CommandSourceStack) {
        if (!source.canCapture("safe")) return
        val lowered = source.withPermission(LevelBasedPermissionSet.ALL)
        val results = listOf(
            source.checkSafeSuccess(GAME_MASTER_COMMAND),
            source.checkProtected("対象が見つからない", MISSING_TARGET),
            source.checkThrown("構文の間違い", "time query gametime nope"),
            source.checkThrown("構文の間違い（引数）", "data get entity @e[tag=$NONE_TAG,limit=nope]"),
            source.checkThrown("存在しないコマンド", SAFE_UNKNOWN_COMMAND),
            source.checkThrown("途中で終わる", "time query", "unknown command: time query"),
            source.checkThrown("途中で終わる（修飾だけ）", "execute as @s", "unknown command: execute as @s"),
            source.checkThrown("権限の不足", GAME_MASTER_COMMAND, context = lowered),
        ) + checkSafeRunAll(source)
        source.summarize("safe", results)

        source.info("safe: ==== チャットの比較（見出しの下の表示を run と srun で見比べる） ====")
        source.showSameChat("失敗", MISSING_TARGET)
        source.showSameChat("成功", GAME_MASTER_COMMAND)
        source.info("safe: ==== チャットの比較 ここまで ====")

        source.showNameHandling("存在しない目的", "scoreboard players get @s mcvm_safe_no_such_objective")
        source.showNameHandling("存在しない関数", "function mcvm_testmod:safe_no_such_function")
        source.info("safe: 終わり")
    }

    /** 見つかる対象が無い、読み取りだけのコマンド。 */
    private const val MISSING_TARGET: String = "data get entity @e[tag=mcvm_none,limit=1]"
    private const val SAFE_UNKNOWN_COMMAND: String = "mcvm_safe_no_such_command"
    private const val COMMAND_EXCEPTION: String = "mcvm.lang.CommandException"

    /** `safe` で、同じ命令をくり返す回数。固定の命令で、保持の規則を通る 2 回目以降も確かめるため 2 以上にする。 */
    private const val SAFE_REPEAT: Int = 3

    /** `safe` で、命令の前から Int スタックにある値。命令が既存の値を変えないことを確かめる。 */
    private const val SAFE_EXISTING_VALUE: Int = 7

    /** 既存のコマンド命令 [original] と、その保護版 [protected] の組。[pushesResult] は結果を Int スタックに積むかどうか。 */
    private enum class SafeForm(val original: Int, val protected: Int, val pushesResult: Boolean) {
        RUN(I.RUN, I.SRUN, false),
        EVAL(I.EVAL, I.SEVAL, true),
        RUND(I.RUND, I.SRUND, false),
        EVALD(I.EVALD, I.SEVALD, true),
        RUNALL(I.RUNALL, I.SRUNALL, false);

        /** [safe] なら保護版、そうでなければ既存の命令の名前。 */
        fun instruction(safe: Boolean): String = (if (safe) "s" else "") + name.lowercase()

        /** [instruction] の命令を実行する関数のシグネチャ。 */
        fun signature(safe: Boolean): String = "${instruction(safe)}()"
    }

    /** [form] の命令（[safe] なら保護版）で [command] を実行する命令を書き込む。 */
    private fun FrameImage.execute(form: SafeForm, safe: Boolean, command: String) {
        val opcode = if (safe) form.protected else form.original
        when (form) {
            SafeForm.RUN, SafeForm.EVAL -> {
                text(command)
                append(opcode)
            }
            SafeForm.RUND, SafeForm.EVALD -> {
                append(opcode)
                appendIndex(addStringPool(command))
            }
            SafeForm.RUNALL -> {
                append(opcode)
                appendIndex(addCommandArray(command))
            }
        }
    }

    /**
     * 命令を 1 回実行した結果。[error] は捕捉した例外（無ければ null）、[ints] は Int スタックに残った値、
     * [continued] は次の命令へ進んだかどうか、[shown] は文脈へ表示されたメッセージ。
     */
    private data class SafeOutcome(
        val error: String?,
        val ints: List<Int>,
        val continued: Boolean,
        val shown: List<String>,
    ) {
        override fun toString(): String =
            "${error ?: "例外なし"}、Int スタック $ints、${if (continued) "次の命令へ進んだ" else "中断した"}、表示 $shown"
    }

    /** [form] の保護版の結果 [safe] と、対応する既存の命令の結果 [original]。 */
    private class SafeComparison(val form: SafeForm, val safe: SafeOutcome, val original: SafeOutcome)

    /**
     * [command] を 5 組の命令で [SAFE_REPEAT] 回ずつ、[context] の文脈で実行して結果を返す。
     * 文脈へ表示されたメッセージは記録だけして、チャットには出さない。
     */
    private fun compareSafeForms(command: String, context: CommandSourceStack): List<SafeComparison> {
        var continued = false
        val vm = scenarioVm {
            native("continued()") { continued = true }
            for (form in SafeForm.entries) {
                for (safe in listOf(true, false)) {
                    function(form.signature(safe)) {
                        catchingAll {
                            append(I.PUSH_1, SAFE_EXISTING_VALUE)
                            execute(form, safe, command)
                            call("continued()")
                        }
                    }
                }
            }
        }

        fun outcome(form: SafeForm, safe: Boolean): SafeOutcome {
            continued = false
            val shown = mutableListOf<String>()
            return vm.withSource(context.recordingMessages(shown, forward = false)) {
                call(form.signature(safe))
                val error = if (stackDepth(StackType.OBJECT) > 0) takeCaughtException() else null
                val ints = List(stackDepth(StackType.INT)) { popInt() }.asReversed()
                SafeOutcome(error, ints, continued, shown)
            }
        }
        return SafeForm.entries.flatMap { form ->
            List(SAFE_REPEAT) { SafeComparison(form, safe = outcome(form, true), original = outcome(form, false)) }
        }
    }

    /**
     * [comparisons] がすべて [isExpected] を満たすかを 1 行で表示する。満たさなければ、期待と違う命令ごとの最初の結果を続ける。
     */
    private fun CommandSourceStack.judgeSafe(
        subject: String,
        comparisons: List<SafeComparison>,
        expectation: String,
        isExpected: (SafeComparison) -> Boolean,
    ): Boolean {
        val unexpected = comparisons.filterNot(isExpected).distinctBy { it.form }
        val detail = if (unexpected.isEmpty()) expectation else
            "期待値 $expectation" + unexpected.joinToString("") {
                " / ${it.form.instruction(true)}: ${it.safe} / ${it.form.instruction(false)}: ${it.original}"
            }
        return judge("safe", unexpected.isEmpty(), subject, detail)
    }

    /** 成功する [command] の結果が、既存の命令と同じになる。 */
    private fun CommandSourceStack.checkSafeSuccess(command: String): Boolean =
        judgeSafe("成功 [$command]", compareSafeForms(command, this), "既存の命令と同じ結果") {
            it.safe == it.original && it.safe.error == null && it.safe.continued
        }

    /** 実行に失敗する [command] で、既存の命令は例外になり、保護版は次へ進む（結果を積む命令だけが 0 を積む）。 */
    private fun CommandSourceStack.checkProtected(label: String, command: String): Boolean {
        val comparisons = compareSafeForms(command, this)
        val message = comparisons.firstNotNullOfOrNull { it.original.error }
        return judgeSafe(
            "$label [$command]",
            comparisons,
            "保護されて次へ進み、seval / sevald だけが 0 を積む（既存の命令: $message）",
        ) {
            val original = it.original
            val error = original.error
            val ints = listOf(SAFE_EXISTING_VALUE) + if (it.form.pushesResult) listOf(0) else emptyList()
            error != null && error.startsWith("$COMMAND_EXCEPTION: ") && !original.continued &&
                original.shown.isNotEmpty() && original.shown.all { shown -> shown in error } &&
                it.safe == SafeOutcome(null, ints, continued = true, original.shown)
        }
    }

    /**
     * 解析に失敗する [command] で、保護版も既存の命令と同じ例外になり、文脈へ何も表示されない（表示があれば、実行の失敗である）。
     * [message] が null でなければ、例外のメッセージが `command failed: <コマンド>: ` に [message] を続けたものと一致することも確かめる。
     */
    private fun CommandSourceStack.checkThrown(
        label: String,
        command: String,
        message: String? = null,
        context: CommandSourceStack = this,
    ): Boolean {
        val comparisons = compareSafeForms(command, context)
        val expected = message?.let { "$COMMAND_EXCEPTION: command failed: $command: $it" }
        val shownError = expected ?: comparisons.firstNotNullOfOrNull { it.original.error }
        return judgeSafe("$label [$command]", comparisons, "既存の命令と同じ例外: $shownError") {
            val error = it.original.error
            error != null && error.startsWith("$COMMAND_EXCEPTION: ") && (expected == null || error == expected) &&
                !it.original.continued && it.original.shown.isEmpty() && it.safe == it.original
        }
    }

    /**
     * `runall` は最初の失敗で終わり、`srunall` は実行の失敗の後も続き、解析の失敗では終わることを確かめる。
     * 実行されたコマンドは、水平の向きを印にした記録用の `say` で見分ける。
     */
    private fun checkSafeRunAll(source: CommandSourceStack): List<Boolean> {
        fun marked(yaw: Int): String = "execute rotated $yaw 0 run $CAPTURE_COMMAND"
        val failing = arrayOf(marked(10), MISSING_TARGET, marked(20), MISSING_TARGET, marked(30))
        val rejected = arrayOf(marked(10), MISSING_TARGET, marked(20), SAFE_UNKNOWN_COMMAND, marked(30))
        val vm = scenarioVm {
            fun define(signature: String, opcode: Int, commands: Array<String>) = function(signature) {
                catchingAll {
                    append(opcode)
                    appendIndex(addCommandArray(*commands))
                }
            }
            define("runall()", I.RUNALL, failing)
            define("srunall()", I.SRUNALL, failing)
            define("rejected()", I.SRUNALL, rejected)
        }

        fun check(subject: String, signature: String, expected: List<Int>, throws: Boolean): Boolean {
            val outcomes = List(SAFE_REPEAT) {
                var error: String? = null
                val executed = captureSources {
                    vm.withSource(source.recordingMessages(mutableListOf(), forward = false)) {
                        call(signature)
                        if (stackDepth(StackType.OBJECT) > 0) error = takeCaughtException()
                    }
                }
                executed.map { it.rotation.y.toInt() } to error
            }
            val passed = outcomes.all { (executed, error) ->
                executed == expected &&
                    if (throws) error != null && error.startsWith("$COMMAND_EXCEPTION: ") else error == null
            }
            val expectation = "実行された印 $expected、${if (throws) "例外あり" else "例外なし"}"
            val detail = if (passed) "$expectation（${outcomes.first().second ?: "最後まで実行"}）" else
                "期待値 $expectation / 実際の値 $outcomes"
            return source.judge("safe", passed, subject, detail)
        }
        return listOf(
            check("runall（比較用。途中に実行の失敗）", "runall()", listOf(10), throws = true),
            check("srunall（途中に実行の失敗が 2 つ）", "srunall()", listOf(10, 20, 30), throws = false),
            check("srunall（途中に実行の失敗と解析の失敗）", "rejected()", listOf(10, 20), throws = true),
        )
    }

    /** [command] を `run`（失敗は `try` で捕捉）と `srun` で 1 回ずつ実行し、Minecraft の表示を見出しの下にそのまま出す。 */
    private fun CommandSourceStack.showSameChat(label: String, command: String) {
        val vm = scenarioVm {
            for (safe in listOf(false, true)) {
                function(SafeForm.RUN.signature(safe)) { catchingAll { execute(SafeForm.RUN, safe, command) } }
            }
        }
        vm.withSource(this) {
            for (safe in listOf(false, true)) {
                info("safe: ---- $label [$command] を ${SafeForm.RUN.instruction(safe)} で実行 ----")
                call(SafeForm.RUN.signature(safe))
                if (stackDepth(StackType.OBJECT) > 0) popObject()
            }
        }
    }

    /** [command] の失敗が命令ごとに保護されたか例外になったかと、既存の命令でのメッセージを表示する。合否は判定しない。 */
    private fun CommandSourceStack.showNameHandling(label: String, command: String) {
        val comparisons = compareSafeForms(command, this)
        val handling = comparisons.groupBy { it.form }.map { (form, rounds) ->
            val states = rounds.map {
                when {
                    it.original.error == null -> "失敗しなかった"
                    it.safe.error == null -> "保護された"
                    else -> "例外になった（${it.safe.error}）"
                }
            }
            "${form.instruction(true)}: ${states.distinct().joinToString(" → ")}"
        }
        val messages = comparisons.map { it.original.error ?: "例外なし" }.distinct()
        info("safe: 参考 $label [$command] ${handling.joinToString("、")}")
        info("safe: 参考 $label 既存の命令: ${messages.joinToString(" / ")}")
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

/**
 * 一番上の反復要素の source を順に切り替えながら [body] をくり返す命令を書き込む。終わると次の命令へ続く。
 *
 * [body] には終わりのアンカーを渡す。`src_pop` の後にここへ移ると、`break` になる。
 */
private fun FrameImage.forEachSource(body: FrameImage.(Int) -> Unit) {
    val loop = createAnchor()
    val end = createAnchor()
    placeAnchor(loop)
    append(I.SRC_NEXT)
    appendIndex(end)
    body(end)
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

/**
 * [body] をすべての例外を捕捉する try で囲み、捕捉したら例外オブジェクトを捨てて [handler] を実行する命令を書き込む。
 * どちらの場合も次の命令へ続くため、反復の本体の中でも使える。
 */
private fun FrameImage.tryCatch(body: FrameImage.() -> Unit, handler: FrameImage.() -> Unit) {
    val start = createAnchor()
    val end = createAnchor()
    val caught = createAnchor()
    val next = createAnchor()
    val entry = addExceptionHandler(start, end, caught)
    append(I.TRY)
    appendIndex(entry)
    placeAnchor(start)
    body()
    placeAnchor(end)
    append(I.TRYEND)
    appendIndex(entry)
    append(I.JMP)
    appendIndex(next)
    placeAnchor(caught)
    append(I.DROP_O)
    handler()
    placeAnchor(next)
}
