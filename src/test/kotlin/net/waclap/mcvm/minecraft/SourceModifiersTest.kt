// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.LiteralMessage
import com.mojang.brigadier.RedirectModifier
import com.mojang.brigadier.arguments.IntegerArgumentType.getInteger
import com.mojang.brigadier.arguments.IntegerArgumentType.integer
import com.mojang.brigadier.arguments.StringArgumentType.getString
import com.mojang.brigadier.arguments.StringArgumentType.word
import com.mojang.brigadier.builder.LiteralArgumentBuilder.literal
import com.mojang.brigadier.builder.RequiredArgumentBuilder.argument
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.McvmCommandException

/**
 * 解析済みの修飾の検査と展開（要件 1.3, 1.4, 2.2–2.5, 2.10）。
 *
 * 文字列を文脈とし、`execute` に似せた小さなコマンドツリーを使って、Minecraft を起動せずに実行する。
 * ツリーの修飾は、適用した文脈を [applied] に記録する。
 *
 * - `as <n>`: 文脈を `<文脈>/1` から `<文脈>/n` までの n 件に分ける。
 * - `at <label>`: 文脈を `<文脈>@<label>` に変える。
 * - `if entity <n>`: n が 0 なら 0 件、それ以外は元の文脈の 1 件。コマンドとしても実行できる。
 * - `reject <suffix>`: 文脈が suffix で終わるときだけ失敗する。
 * - `crash`: 実行時例外を投げる。
 * - `store result`: 対象外とする修飾。
 * - `run`: 最上位へ戻る。
 */
class SourceModifiersTest {
    /** 修飾を適用した文脈（適用した順）。 */
    private val applied = mutableListOf<String>()

    /** コマンドとして実行した回数。展開では増えない。 */
    private var executions = 0

    private val crash = IllegalStateException("modifier crashed")

    private val dispatcher = CommandDispatcher<String>().apply {
        val execute = register(literal("execute"))
        register(literal<String>("say").then(argument<String, String>("text", word()).executes { ++executions }))
        register(
            literal<String>("execute")
                .then(literal<String>("run").redirect(root))
                .then(
                    literal<String>("as").then(
                        argument<String, Int>("count", integer(0)).fork(
                            execute,
                            modifier { context -> (1..getInteger(context, "count")).map { "${context.source}/$it" } },
                        ),
                    ),
                )
                .then(
                    literal<String>("at").then(
                        argument<String, String>("label", word())
                            .fork(execute, modifier { listOf("${it.source}@${getString(it, "label")}") }),
                    ),
                )
                .then(
                    literal<String>("if").then(
                        literal<String>("entity").then(
                            argument<String, Int>("count", integer(0))
                                .fork(
                                    execute,
                                    modifier { if (getInteger(it, "count") > 0) listOf(it.source) else emptyList() },
                                )
                                .executes { ++executions },
                        ),
                    ),
                )
                .then(
                    literal<String>("reject").then(
                        argument<String, String>("suffix", word()).fork(
                            execute,
                            modifier { context ->
                                if (context.source.endsWith(getString(context, "suffix"))) {
                                    throw rejection("rejected ${context.source}")
                                }
                                listOf(context.source)
                            },
                        ),
                    ),
                )
                .then(literal<String>("crash").fork(execute, modifier { throw crash }))
                .then(
                    literal<String>("store")
                        .then(literal<String>("result").fork(execute, modifier { listOf(it.source) })),
                ),
        )
    }

    /** 適用した文脈を記録してから [apply] を呼ぶ修飾。 */
    private fun modifier(apply: (CommandContext<String>) -> List<String>) = RedirectModifier<String> { context ->
        applied += context.source
        apply(context)
    }

    private fun rejection(message: String): CommandSyntaxException =
        SimpleCommandExceptionType(LiteralMessage(message)).create()

    /** [modifiers] を解析して検査する。`store` を含む段階だけを対象外とする。 */
    private fun modifiersOf(modifiers: String): SourceModifiers<String> {
        val input = "execute $modifiers"
        val parse = dispatcher.parse(input, "parser")
        assertFalse(parse.reader.canRead(), "not fully parsed: $input")
        return SourceModifiers.of(parse.context.build(input), modifiers) { stage ->
            stage.nodes.none { it.node.name == "store" }
        }
    }

    private fun expand(modifiers: String, forkLimit: Int = 100): List<String> =
        modifiersOf(modifiers).expand("root", forkLimit)

    /** 検査で拒否され、どの修飾も適用されないことを確かめ、エラー文を返す。 */
    private fun rejectedMessage(modifiers: String): String {
        val failure = assertFailsWith<McvmCommandException> { expand(modifiers) }
        assertEquals(emptyList(), applied, "no modifier may run before the check")
        return failure.message.orEmpty()
    }

    // --- 展開 ---

    /** 左の修飾から順に、前の段階の並びを保って適用する。解析時の文脈は使わない（要件 1.3）。 */
    @Test
    fun `modifiers are applied from left to right in source order`() {
        assertEquals(
            listOf("root/1@x/1", "root/1@x/2", "root/2@x/1", "root/2@x/2"),
            expand("as 2 at x as 2"),
        )
        assertEquals(listOf("root", "root/1", "root/2", "root/1@x", "root/2@x"), applied)
    }

    /** 同じ解析結果を、別の文脈で何度でも展開できる（要件 1.3）。 */
    @Test
    fun `parsed modifiers can be expanded again from another source`() {
        val modifiers = modifiersOf("as 2")

        assertEquals(listOf("a/1", "a/2"), modifiers.expand("a", 100))
        assertEquals(listOf("b/1", "b/2"), modifiers.expand("b", 100))
    }

    /** 段階は左から順に並び、修飾ごとに 1 つある。 */
    @Test
    fun `stages are kept from left to right`() {
        val stages = modifiersOf("as 2 at x").stages

        assertEquals(listOf(listOf("execute", "as", "count"), listOf("at", "label")), stages.map { stage ->
            stage.nodes.map { it.node.name }
        })
    }

    /** 途中で 0 件になっても失敗せず、後の修飾は適用されない（要件 1.4）。 */
    @Test
    fun `expansion to no sources is not a failure`() {
        assertEquals(emptyList(), expand("as 0"))
        assertEquals(emptyList(), expand("as 2 if entity 0 at x"))
        assertEquals(listOf("root", "root", "root/1", "root/2"), applied)
    }

    /** コマンドとしても実行できる段階で終わる修飾を受け付け、コマンドは実行しない（要件 1.3）。 */
    @Test
    fun `a last stage that is also executable is only applied as a modifier`() {
        assertEquals(listOf("root/1", "root/2"), expand("as 2 if entity 1"))
        assertEquals(0, executions)
    }

    // --- 検査 ---

    /** 途中で終わる修飾を、原因と修飾文字列を示して拒否する（要件 2.2）。 */
    @Test
    fun `incomplete modifiers are rejected before any modifier runs`() {
        for (modifiers in listOf("as", "as 2 at", "as 2 if entity", "as 2 ")) {
            assertEquals("incomplete source modifiers: $modifiers", rejectedMessage(modifiers))
        }
    }

    /** `run` を、後にコマンドが続くかどうかによらず拒否する（要件 2.2）。 */
    @Test
    fun `run is rejected before any modifier runs`() {
        for (modifiers in listOf("run", "as 2 run", "as 2 run say hi", "run say hi", "as 2 run execute as 2")) {
            assertEquals("source modifiers must not contain 'run': $modifiers", rejectedMessage(modifiers))
        }
        assertEquals(0, executions)
    }

    /** 引数の値が `run` でも、修飾の `run` とは扱わない。 */
    @Test
    fun `an argument value named run is accepted`() {
        assertEquals(listOf("root@run"), expand("at run"))
    }

    /** 対象外の修飾を、どの位置にあっても拒否する（要件 2.3）。 */
    @Test
    fun `unsupported modifiers are rejected before any modifier runs`() {
        for (modifiers in listOf("store result", "as 2 store result", "as 2 store result at x")) {
            assertEquals("unsupported source modifier: $modifiers", rejectedMessage(modifiers))
        }
    }

    // --- 適用の失敗 ---

    /** 分かれた後の 1 件の失敗でも全体が失敗し、元のエラー文を保つ（要件 2.4, 2.10）。 */
    @Test
    fun `a failure for one source fails the whole expansion`() {
        val failure = assertFailsWith<McvmCommandException> { expand("as 3 reject 2 at x") }

        assertEquals("rejected root/2", failure.message)
        assertIs<CommandSyntaxException>(failure.cause)
        assertEquals(listOf("root", "root/1", "root/2"), applied)
    }

    /** 実行時例外は変換せずに伝える。変換は文脈スタックが行う。 */
    @Test
    fun `a runtime exception is passed through unchanged`() {
        assertSame(crash, assertFailsWith<IllegalStateException> { expand("as 2 crash") })
    }

    // --- 件数の上限 ---

    /** 上限の 1 つ手前は成功し、上限ちょうどは上限の値を示して失敗する（要件 2.5）。 */
    @Test
    fun `reaching the fork limit fails`() {
        assertEquals(4, expand("as 4", forkLimit = 5).size)

        val failure = assertFailsWith<McvmCommandException> { expand("as 5", forkLimit = 5) }
        assertTrue("5" in failure.message.orEmpty(), failure.message)
    }

    /** 件数は段階ごとに、それまでの文脈の結果と合わせて数え、達した時点で止める（要件 2.5）。 */
    @Test
    fun `the limit counts the accumulated results of each stage`() {
        assertEquals(4, expand("as 2 as 2", forkLimit = 5).size)
        applied.clear()

        assertFailsWith<McvmCommandException> { expand("as 3 as 2 at x", forkLimit = 6) }
        assertEquals(listOf("root", "root/1", "root/2", "root/3"), applied)
        applied.clear()

        assertFailsWith<McvmCommandException> { expand("as 3 as 2", forkLimit = 4) }
        assertEquals(listOf("root", "root/1", "root/2"), applied)
    }

    /** 途中の件数が上限に達すれば、後で減る修飾でも失敗する（要件 2.5）。 */
    @Test
    fun `an intermediate stage reaching the limit fails`() {
        assertFailsWith<McvmCommandException> { expand("as 5 if entity 0", forkLimit = 5) }
    }

    /** 結果が 0 件でも判定するので、上限 0 では必ず失敗し、上限 1 では 0 件だけが成功する（要件 2.5）。 */
    @Test
    fun `the limit is checked even when a source yields nothing`() {
        assertFailsWith<McvmCommandException> { expand("as 0", forkLimit = 0) }
        assertEquals(emptyList(), expand("as 0", forkLimit = 1))
        assertFailsWith<McvmCommandException> { expand("at x", forkLimit = 1) }
    }
}
