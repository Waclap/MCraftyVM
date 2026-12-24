// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Minecraft 依存の局所化（要件 6.2, 7.2）をソースの走査で検査する。
 *
 * Gradle のテストは作業ディレクトリをプロジェクトのルートとして実行する。走査する
 * ファイル・ディレクトリが見つからないときは、検査が空振りで通らないように失敗させる。
 */
class MinecraftDependencyTest {
    /** 連携層のうち Minecraft・Fabric を import してはならないファイル（design.md の Allowed Dependencies）。 */
    private val minecraftFreeFiles = listOf(
        "McvmSourceStack.kt",
        "SourceIteration.kt",
        "SourceModifiers.kt", // Brigadier は参照してよい
        "McvmSourceRunner.kt",
        "CommandOutcome.kt",
        "MinecraftTickClock.kt",
        "SourceStackInstaller.kt",
    )

    /** 連携層より下の層のパッケージ。 */
    private val lowerLayers = listOf("memory", "model", "interpreter", "binary")

    private val minecraftAndFabric = listOf("net.minecraft", "net.fabricmc")

    @Test
    fun `minecraft-independent files of the integration layer do not reference minecraft or fabric`() {
        val violations = minecraftFreeFiles.flatMap { name ->
            val file = integrationDir / name
            assertTrue(file.isFile, "走査対象のファイルが見つからない: ${file.path}")
            file.referencesTo(minecraftAndFabric)
        }
        assertEquals(emptyList(), violations)
    }

    @Test
    fun `lower layers do not reference minecraft, fabric or the integration layer`() {
        val forbidden = minecraftAndFabric + "net.waclap.mcvm.minecraft"
        val violations = lowerLayers.flatMap { layer ->
            val dir = packageRoot / layer
            assertTrue(dir.isDirectory, "走査対象の層が見つからない: ${dir.path}")
            val sources = dir.kotlinSources()
            assertTrue(sources.isNotEmpty(), "層 $layer に Kotlin のソースが無い: ${dir.path}")
            sources.flatMap { it.referencesTo(forbidden) }
        }
        assertEquals(emptyList(), violations)
    }

    @Test
    fun `the mod has no mixin sources or mixin configurations`() {
        // src/main/java は存在しなくてよい（存在しなければ Mixin のソースも無い）。
        assertEquals(emptyList(), File("src/main/java").mixinSources(), "src/main/java に Mixin のソースがある")

        val resources = File("src/main/resources")
        assertTrue(resources.isDirectory, "リソースのディレクトリが見つからない: ${resources.path}")
        assertEquals(emptyList(), resources.mixinConfigs(), "Mixin の設定ファイルがある")
    }

    /** Mixin の検査そのものが、mixin のパスにある Java ソース・`@Mixin` 付きのソース・設定ファイルを見落とさないこと。 */
    @Test
    fun `the mixin scan detects mixin sources and configurations`() {
        val root = createTempDirectory("mcvm-mixin-scan").toFile()
        try {
            val underMixinPath = (root / "net/example/mixin/PlainMixin.java").withText("class PlainMixin {}")
            val annotated = (root / "net/example/Hook.java").withText("@Mixin(Foo.class)\nclass Hook {}")
            (root / "net/example/Plain.java").withText("class Plain {}")
            val config = (root / "example.mixins.json").withText("{}")
            (root / "fabric.mod.json").withText("{}")

            assertEquals(setOf(underMixinPath.path, annotated.path), root.mixinSources().toSet())
            assertEquals(listOf(config.path), root.mixinConfigs())
            assertEquals(emptyList(), (root / "absent").mixinSources())
        } finally {
            root.deleteRecursively()
        }
    }

    /** 検査そのものが参照を見落とさないこと（import・別名付き import・完全修飾名・コメントの除外）。 */
    @Test
    fun `the scanner detects imports and qualified references but ignores comments and look-alike packages`() {
        val source = """
            package net.waclap.mcvm.interpreter

            import net.minecraft.commands.CommandSourceStack
            import net.fabricmc.api.ModInitializer as Init
            import net.minecraftforge.Unrelated
            // net.minecraft.server.MinecraftServer はコメント
            /**
             * net.fabricmc.loader もコメント
             */
            val tick = net.minecraft.util.Mth.floor(1.0)
        """.trimIndent()

        val found = referencesIn("Sample.kt", source.lines(), minecraftAndFabric)

        assertEquals(
            listOf(
                "Sample.kt:3: import net.minecraft.commands.CommandSourceStack",
                "Sample.kt:4: import net.fabricmc.api.ModInitializer as Init",
                "Sample.kt:10: val tick = net.minecraft.util.Mth.floor(1.0)",
            ),
            found,
        )
    }

    /** 走査対象の存在を確かめた上で、検査の前提となるルートを返す。 */
    private val packageRoot: File
        get() {
            val root = File("src/main/kotlin/net/waclap/mcvm")
            if (!root.isDirectory) fail("ソースのルートが見つからない（作業ディレクトリ: ${File("").absolutePath}）")
            return root
        }

    private val integrationDir: File
        get() = packageRoot / "minecraft"

    private operator fun File.div(child: String): File = resolve(child)

    private fun File.kotlinSources(): List<File> =
        walk().filter { it.isFile && it.extension == "kt" }.toList()

    private fun File.withText(text: String): File = apply {
        parentFile?.mkdirs()
        writeText(text)
    }

    /** このディレクトリの下にある Mixin の Java ソース（mixin のパスにあるもの、または `@Mixin` を含むもの）。 */
    private fun File.mixinSources(): List<String> =
        walk()
            .filter { it.isFile && it.extension == "java" }
            .filter { file -> file.isUnderMixinPath() || "@Mixin" in file.readText() }
            .map { it.path }
            .toList()

    /** このディレクトリの下にある Mixin の設定ファイル（`*.mixins.json`）。 */
    private fun File.mixinConfigs(): List<String> =
        walk()
            .filter { it.isFile && it.name.endsWith(".mixins.json") }
            .map { it.path }
            .toList()

    private fun File.isUnderMixinPath(): Boolean =
        invariantSeparatorsPath.split('/').any { it.equals("mixin", ignoreCase = true) }

    private fun File.referencesTo(packages: List<String>): List<String> =
        referencesIn(path, readLines(), packages)

    /**
     * コメント以外の行で、packages のいずれか（またはその下位パッケージ）を参照している行を
     * `パス:行番号: 行` の形で返す。`net.minecraftforge` のような名前の似た別パッケージは含めない。
     */
    private fun referencesIn(path: String, lines: List<String>, packages: List<String>): List<String> {
        val patterns = packages.map { Regex("""(?<![\w.])${Regex.escape(it)}(?![\w])""") }
        return lines.withIndex()
            .filterNot { (_, line) -> line.isCommentLine() }
            .filter { (_, line) -> patterns.any { it.containsMatchIn(line) } }
            .map { (index, line) -> "$path:${index + 1}: ${line.trim()}" }
    }

    private fun String.isCommentLine(): Boolean {
        val trimmed = trim()
        return trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*")
    }
}
