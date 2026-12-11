// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.readLines
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * memory パッケージが Minecraft・Fabric・上位層（クラスモデル、インタプリタ、
 * バイナリ、Minecraft 連携）に依存していないことをソースの走査で確かめる（14.1, 14.3）。
 */
class MemoryDependencyTest {
    /** 依存してはならないパッケージ。名前の境界で一致させる（`model` は `modelx` に一致しない）。 */
    private val forbiddenPackages = listOf(
        "net.minecraft",
        "com.mojang",
        "net.fabricmc",
        "net.waclap.mcvm.model",
        "net.waclap.mcvm.interpreter",
        "net.waclap.mcvm.binary",
        "net.waclap.mcvm.minecraft",
    )

    private val forbiddenPattern = Regex(
        forbiddenPackages.joinToString("|", prefix = "(?<![\\w.])(", postfix = ")(?![\\w])") { Regex.escape(it) },
    )

    /** 1 件の違反（ファイル名・行番号・行の内容）。 */
    private data class Violation(val file: String, val line: Int, val text: String) {
        override fun toString(): String = "$file:$line: $text"
    }

    /**
     * Kotlin ソースの行列から禁止パッケージへの参照を探す。
     * import 行に加えて、コード中の完全修飾名での参照も違反とする。コメント行は対象外。
     */
    private fun findViolations(file: String, lines: List<String>): List<Violation> {
        var inBlockComment = false
        val violations = mutableListOf<Violation>()
        lines.forEachIndexed { index, raw ->
            val line = raw.trim()
            val wasInBlockComment = inBlockComment
            if (line.startsWith("/*")) inBlockComment = true
            val isComment = wasInBlockComment || inBlockComment || line.startsWith("//") || line.startsWith("*")
            if (inBlockComment && line.contains("*/")) inBlockComment = false
            if (isComment) return@forEachIndexed
            val code = line.substringBefore("//")
            if (forbiddenPattern.containsMatchIn(code)) violations += Violation(file, index + 1, line)
        }
        return violations
    }

    private fun memorySourceDir(): Path {
        val projectDir = Paths.get(System.getProperty("user.dir"))
        val dir = projectDir.resolve("src/main/kotlin/net/waclap/mcvm/memory")
        if (!dir.isDirectory()) fail("memory パッケージのソースディレクトリが見つからない: ${dir.toAbsolutePath()}")
        return dir
    }

    private fun memorySourceFiles(): List<Path> {
        val files = Files.walk(memorySourceDir()).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.extension == "kt" }.toList()
        }
        if (files.isEmpty()) fail("memory パッケージに Kotlin ソースが 1 つも無い（検査が空振りする）")
        return files
    }

    @Test
    fun `memory パッケージは Minecraft・Fabric・上位層を参照しない`() {
        val files = memorySourceFiles()
        val violations = files.flatMap { findViolations(it.fileName.toString(), it.readLines()) }
        assertTrue(violations.isEmpty(), "禁止パッケージへの依存:\n" + violations.joinToString("\n"))
    }

    @Test
    fun `memory パッケージのソースはすべて memory パッケージに属する`() {
        memorySourceFiles().forEach { file ->
            val packageLine = file.readLines().map { it.trim() }.firstOrNull { it.startsWith("package ") }
            assertEquals("package net.waclap.mcvm.memory", packageLine, "${file.fileName} の package 宣言")
        }
    }

    @Test
    fun `検査は禁止 import と完全修飾参照を検出し、許可された参照とコメントは通す`() {
        val source = listOf(
            "package net.waclap.mcvm.memory",
            "import net.minecraft.world.level.Level",
            "import com.mojang.logging.LogUtils",
            "import net.fabricmc.api.ModInitializer",
            "import net.waclap.mcvm.model.McvmModel",
            "import net.waclap.mcvm.interpreter.Mcvm",
            "import net.waclap.mcvm.binary.Reader",
            "import net.waclap.mcvm.minecraft.Bridge",
            "val x = net.minecraft.core.BlockPos.ZERO",
            "import java.util.Arrays",
            "import net.waclap.mcvm.modelling.Other",
            "// import net.minecraft.Ignored",
            "/**",
            " * net.fabricmc の説明",
            " */",
        )
        val lines = findViolations("Sample.kt", source).map { it.line }
        assertEquals(listOf(2, 3, 4, 5, 6, 7, 8, 9), lines)
    }
}
