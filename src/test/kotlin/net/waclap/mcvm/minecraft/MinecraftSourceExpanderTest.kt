// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.ParseResults
import com.mojang.brigadier.RedirectModifier
import com.mojang.brigadier.arguments.IntegerArgumentType.getInteger
import com.mojang.brigadier.arguments.IntegerArgumentType.integer
import com.mojang.brigadier.arguments.StringArgumentType.word
import com.mojang.brigadier.builder.LiteralArgumentBuilder.literal
import com.mojang.brigadier.builder.RequiredArgumentBuilder.argument
import com.mojang.brigadier.context.ContextChain
import com.mojang.brigadier.exceptions.CommandSyntaxException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import net.minecraft.commands.execution.ChainModifiers
import net.minecraft.commands.execution.CustomModifierExecutor
import net.minecraft.commands.execution.ExecutionControl
import net.waclap.mcvm.interpreter.McvmCommandException

/**
 * 修飾文字列の解析と拒否、解析結果の再利用（vm-source-instructions 要件 2.1–2.3, 7.1–7.3, 7.5–7.8）。
 *
 * 文字列を文脈とする、`execute` に似せた小さなコマンドツリーを使い、Minecraft を起動せずに実行する。
 * Minecraft 本体のツリーと文脈を使う部分は、ゲーム内で確認する。
 */
class MinecraftSourceExpanderTest {
    private val dispatcher = dispatcher()

    /** `admin` で始まる文脈だけが `secret` を使える、小さな `execute` のツリー。 */
    private fun dispatcher() = CommandDispatcher<String>().apply {
        val execute = register(literal("execute"))
        val keep = RedirectModifier<String> { listOf(it.source) }
        register(literal<String>("say").then(argument<String, String>("text", word()).executes { 1 }))
        register(
            literal<String>("execute")
                .then(literal<String>("run").redirect(root))
                .then(
                    literal<String>("as").then(
                        argument<String, Int>("count", integer(0)).fork(execute) { context ->
                            (1..getInteger(context, "count")).map { "${context.source}/$it" }
                        },
                    ),
                )
                .then(literal<String>("at").then(argument<String, String>("store", word()).fork(execute, keep)))
                .then(literal<String>("secret").requires { it.startsWith("admin") }.fork(execute, keep))
                .then(literal<String>("store").then(literal<String>("result").fork(execute, keep)))
                .then(literal<String>("if").then(literal<String>("function").fork(execute, CustomModifier))),
        )
    }

    /** `if function` と同じ仕組みの修飾。 */
    private object CustomModifier : CustomModifierExecutor.ModifierAdapter<String> {
        override fun apply(
            source: String,
            sources: List<String>,
            chain: ContextChain<String>,
            modifiers: ChainModifiers,
            control: ExecutionControl<String>,
        ) = error("must not be applied")
    }

    /** Minecraft の `Commands.validateParseResults` と同じ規則の検査。本物は、Minecraft を起動しないと使えない。 */
    private fun validate(parse: ParseResults<String>) {
        if (!parse.reader.canRead()) return
        val errors = CommandSyntaxException.BUILT_IN_EXCEPTIONS
        throw parse.exceptions.values.singleOrNull()
            ?: if (parse.context.range.isEmpty) {
                errors.dispatcherUnknownCommand().createWithContext(parse.reader)
            } else {
                errors.dispatcherUnknownArgument().createWithContext(parse.reader)
            }
    }

    private fun parse(
        modifiers: String,
        source: String = "admin",
        dispatcher: CommandDispatcher<String> = this.dispatcher,
    ): SourceModifiers<String> = MinecraftSourceExpander.parseModifiers(dispatcher, source, modifiers, ::validate)

    private fun failureOf(modifiers: String, source: String = "admin"): McvmCommandException =
        assertFailsWith<McvmCommandException>(modifiers) { parse(modifiers, source) }

    @Test
    fun `complete modifiers are parsed and expanded`() {
        assertEquals(listOf("root/1", "root/2"), parse("as 2 at run").expand("root", 100))
    }

    /** 空・空白だけの修飾文字列（要件 2.2）。 */
    @Test
    fun `blank modifiers are rejected`() {
        for (modifiers in listOf("", " ", "  \t")) {
            assertEquals("empty source modifiers: $modifiers", failureOf(modifiers).message)
        }
    }

    /** 後ろに空白があっても、途中で終わる修飾として拒否する（要件 2.2）。 */
    @Test
    fun `incomplete modifiers name the cause and the modifiers`() {
        for (modifiers in listOf("as", "as ", "as 2 at", "as 2 at ", "as 2 at  ", "as 2 ", "as 2  ")) {
            assertEquals("incomplete source modifiers: $modifiers", failureOf(modifiers).message)
        }
    }

    /** `run` の後のコマンドが無くても、正しくても、誤っていても、`run` を原因として示す（要件 2.2）。 */
    @Test
    fun `run is rejected whatever follows it`() {
        for (modifiers in listOf("run", "as 2 run", "as 2 run ", "as 2 run say hi", "run say", "run say ", "as 2 run nope x")) {
            assertEquals("source modifiers must not contain 'run': $modifiers", failureOf(modifiers).message)
        }
    }

    /** 構文と権限の誤りは、Minecraft のエラー文のままにする（要件 2.1）。 */
    @Test
    fun `syntax and permission errors keep the original message`() {
        for ((modifiers, source) in listOf("as x" to "admin", "as 2 nope" to "admin", "nope run say hi" to "admin", "secret" to "user")) {
            val failure = failureOf(modifiers, source)
            val cause = assertIs<CommandSyntaxException>(failure.cause, modifiers)
            assertEquals(cause.message, failure.message)
        }
    }

    /** `store` と独自の仕組みの修飾は対象外。引数の名前が `store` のものは対象（要件 2.3）。 */
    @Test
    fun `unsupported modifiers are rejected`() {
        for (modifiers in listOf("store result", "as 2 store result at x", "if function", "as 2 if function")) {
            assertEquals("unsupported source modifier: $modifiers", failureOf(modifiers).message)
        }
        assertEquals(1, parse("at x").stages.size)
    }

    /** コンパイル用の文脈 `admin:compile` で解析して保持する差し込み処理。 */
    private inner class Parsing : FixedCommandParsing<String, Int, SourceModifiers<String>> {
        var tree = dispatcher
        var compiled = 0
        var parsed = 0

        override fun treeOf(source: String): Any = tree

        override fun levelOf(source: String): Int = 2

        override fun parseForCache(tree: Any, level: Int, command: String): SourceModifiers<String>? {
            compiled++
            return try {
                parse(command, "admin:compile", dispatcher = this.tree)
            } catch (_: McvmCommandException) {
                null
            }
        }

        override fun isUsableBy(parsed: SourceModifiers<String>, source: String): Boolean =
            parsed.stages.all { stage -> stage.nodes.all { it.node.canUse(source) } }

        override fun parse(source: String, command: String): SourceModifiers<String> {
            parsed++
            return this@MinecraftSourceExpanderTest.parse(command, source, tree)
        }
    }

    /** 再利用した解析結果も、解析時の文脈ではなく、現在の文脈で展開する（要件 7.1–7.3）。 */
    @Test
    fun `retained modifiers are applied to the current source`() {
        val parsing = Parsing()
        val cache = FixedCommandCache(parsing)

        assertEquals(listOf("a/1", "a/2"), cache.resolve("a", "as 2 at x").expand("a", 100))
        assertEquals(listOf("b/1", "b/2"), cache.resolve("b", "as 2 at x").expand("b", 100))
        assertEquals(1, parsing.compiled)
        assertEquals(0, parsing.parsed)
    }

    /** 後ろの段階だけが許されない文脈でも、保持した解析結果を使わずに解析の失敗になる（要件 7.6）。 */
    @Test
    fun `retained modifiers do not bypass the requirement of a later stage`() {
        val cache = FixedCommandCache(Parsing())
        cache.resolve("admin", "as 2 secret")

        val failure = assertFailsWith<McvmCommandException> { cache.resolve("user", "as 2 secret") }
        assertIs<CommandSyntaxException>(failure.cause)
    }

    /** 拒否は毎回同じ失敗になり、ツリーが置き換わって解析できるようになれば成功する（要件 7.7, 7.8）。 */
    @Test
    fun `rejections are repeated until the tree is replaced`() {
        val parsing = Parsing().apply { tree = CommandDispatcher() }
        val cache = FixedCommandCache(parsing)
        val messages = List(2) { assertFailsWith<McvmCommandException> { cache.resolve("a", "as 1") }.message }
        assertEquals(1, messages.toSet().size)

        parsing.tree = dispatcher()

        assertEquals(listOf("a/1"), cache.resolve("a", "as 1").expand("a", 100))
    }
}
