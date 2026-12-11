// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * インタプリタのパッケージの依存関係の制約をソースの字句検査で確かめる（要件 20.1, 20.2）。
 *
 * - `src/main/kotlin/net/waclap/mcvm/interpreter/` のソースが Minecraft・Fabric・Minecraft 連携層・バイナリ層を
 *   import しない（要件 20.1）。完全修飾名での参照も同じく禁止する。
 * - インタプリタが Minecraft を必要としないことは、このテストを含む全テストが Minecraft を起動せずに
 *   `./gradlew test` で通ることで確かめる（要件 20.2）。
 *
 * 行コメント・ブロックコメント（KDoc を含む）と文字列リテラルの中身は検査の前に取り除く（説明文で誤検出しないため）。
 */
class InterpreterDependencyTest {

    /** 1 件の違反（ファイル名・行番号・行の内容）。 */
    private data class Violation(val file: String, val line: Int, val text: String) {
        override fun toString(): String = "$file:$line: $text"
    }

    @Test
    fun `interpreter sources do not depend on Minecraft, Fabric, minecraft or binary layers`() {
        val violations = interpreterSourceFiles().flatMap { findViolations(it.fileName.toString(), it.readText()) }
        assertTrue(violations.isEmpty(), "禁止パッケージへの依存:\n" + violations.joinToString("\n"))
    }

    @Test
    fun `interpreter sources all belong to the interpreter package`() {
        interpreterSourceFiles().forEach { file ->
            val packageLine = file.readText().lines().map { it.trim() }.firstOrNull { it.startsWith("package ") }
            assertEquals("package net.waclap.mcvm.interpreter", packageLine, "${file.fileName} の package 宣言")
        }
    }

    @Test
    fun `checker detects forbidden imports and fully qualified references only in code`() {
        val source = listOf(
            "package net.waclap.mcvm.interpreter",
            "import net.minecraft.world.level.Level",
            "import net.fabricmc.api.ModInitializer",
            "import net.waclap.mcvm.minecraft.Bridge",
            "import net.waclap.mcvm.binary.Reader as R",
            "val x = net.minecraft.core.BlockPos.ZERO",
            "import net.waclap.mcvm.memory.StackType",
            "import net.waclap.mcvm.binaryx.Other",
            "import net.minecraftx.Other",
            "// import net.minecraft.Ignored",
            "/** net.fabricmc の説明",
            " * net.waclap.mcvm.binary も説明 */",
            "val s = \"net.minecraft は文字列\" // net.fabricmc",
            "val t = 1 /* net.waclap.mcvm.minecraft */ + 2",
        ).joinToString("\n")
        assertEquals(listOf(2, 3, 4, 5, 6), findViolations("Sample.kt", source).map { it.line })
    }

    /** 1 つのソースの違反を集める。 */
    private fun findViolations(file: String, source: String): List<Violation> {
        val originalLines = source.lines()
        return stripCommentsAndStrings(source).lines().mapIndexedNotNull { index, code ->
            if (FORBIDDEN_PATTERN.containsMatchIn(code)) {
                Violation(file, index + 1, originalLines.getOrElse(index) { "" }.trim())
            } else {
                null
            }
        }
    }

    /**
     * コメントと文字列リテラル（生文字列を含む）の中身を空白に置き換える。改行は残すので行番号は変わらない。
     *
     * 文字列テンプレートの中は検査しない（インタプリタのソースでは完全修飾名をテンプレートの中に書かない）。
     */
    private fun stripCommentsAndStrings(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        fun blank(c: Char) {
            out.append(if (c == '\n') '\n' else ' ')
        }
        fun blankUntil(end: String) {
            while (i < source.length && !source.startsWith(end, i)) {
                if (source[i] == '\\' && end == "\"" && i + 1 < source.length) blank(source[i++])
                blank(source[i++])
            }
            repeat(end.length) { if (i < source.length) blank(source[i++]) }
        }
        while (i < source.length) {
            when {
                source.startsWith("//", i) -> while (i < source.length && source[i] != '\n') blank(source[i++])
                source.startsWith("/*", i) -> blankUntil("*/")
                source.startsWith("\"\"\"", i) -> {
                    repeat(3) { blank(source[i++]) }
                    blankUntil("\"\"\"")
                }
                source[i] == '"' -> {
                    blank(source[i++])
                    blankUntil("\"")
                }
                else -> out.append(source[i++])
            }
        }
        return out.toString()
    }

    private fun interpreterSourceFiles(): List<Path> {
        val dir = Paths.get(System.getProperty("user.dir")).resolve("src/main/kotlin/net/waclap/mcvm/interpreter")
        if (!dir.isDirectory()) fail("interpreter パッケージのソースディレクトリが見つからない: ${dir.toAbsolutePath()}")
        val files = Files.walk(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.extension == "kt" }.toList()
        }
        if (files.isEmpty()) fail("interpreter パッケージに Kotlin ソースが 1 つも無い（検査が空振りする）")
        if (files.none { it.fileName.toString() == "Mcvm.kt" }) fail("Mcvm.kt が見つからない: $dir")
        return files
    }

    private companion object {
        /** 依存してはならないパッケージ（要件 20.1）。 */
        val FORBIDDEN_PACKAGES = listOf(
            "net.minecraft",
            "net.fabricmc",
            "net.waclap.mcvm.minecraft",
            "net.waclap.mcvm.binary",
        )

        /** 名前の境界で一致させる（`binary` は `binaryx` に、`net.minecraft` は `net.minecraftx` に一致しない）。 */
        val FORBIDDEN_PATTERN = Regex(
            FORBIDDEN_PACKAGES.joinToString("|", prefix = "(?<![\\w.])(", postfix = ")(?![\\w])") { Regex.escape(it) },
        )
    }
}
