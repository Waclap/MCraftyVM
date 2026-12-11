// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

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
 * バイナリ形式のパッケージの依存関係と範囲の制約をソースの字句検査で確かめる（要件 8.1, 8.2, 8.4）。
 *
 * 検査対象は `src/main/kotlin/net/waclap/mcvm/binary/` 配下のすべての Kotlin ソース（公開の入口
 * `McvmBinaryReader` / `McvmBinaryWriter` を含む）。
 *
 * - Minecraft・Fabric・インタプリタ・Minecraft 連携層に依存しない（要件 8.1）。import と完全修飾名の両方を禁止する。
 * - データパック・mod リソース・ワールドデータから定義を自動的に読み込まない（要件 8.2）。入口は呼び出し側から渡された
 *   バイト列・ストリームだけを扱うので、入口を含む全ソースでリソース・ファイルの探索に使う API
 *   （`ResourceManager`、クラスローダー経由のリソース、`ServiceLoader`、ファイルシステム）を参照しないことを確かめる。
 * - 圧縮・署名・暗号化を行わない（要件 8.4）。`java.util.zip`・`javax.crypto`・`java.security` を参照しない。
 *
 * 行コメント・ブロックコメント（KDoc を含む）と文字列リテラルの中身は検査の前に取り除く（説明文で誤検出しないため）。
 */
class BinaryDependencyTest {

    /** 1 件の違反（ファイル名・行番号・行の内容）。 */
    private data class Violation(val file: String, val line: Int, val text: String) {
        override fun toString(): String = "$file:$line: $text"
    }

    @Test
    fun `binary sources do not depend on Minecraft, Fabric, interpreter or minecraft layers`() {
        val violations = binarySourceFiles().flatMap { findViolations(it.fileName.toString(), it.readText(), LAYER_PATTERN) }
        assertTrue(violations.isEmpty(), "禁止パッケージへの依存（要件 8.1）:\n" + violations.joinToString("\n"))
    }

    @Test
    fun `binary sources do not load definitions from datapacks, resources or files`() {
        val violations = binarySourceFiles().flatMap { findViolations(it.fileName.toString(), it.readText(), RESOURCE_PATTERN) }
        assertTrue(violations.isEmpty(), "リソース・ファイルを探索する API の参照（要件 8.2）:\n" + violations.joinToString("\n"))
    }

    @Test
    fun `binary sources do not use compression, signing or encryption APIs`() {
        val violations = binarySourceFiles().flatMap { findViolations(it.fileName.toString(), it.readText(), CODEC_PATTERN) }
        assertTrue(violations.isEmpty(), "圧縮・署名・暗号化の API の参照（要件 8.4）:\n" + violations.joinToString("\n"))
    }

    @Test
    fun `binary sources all belong to the binary package`() {
        binarySourceFiles().forEach { file ->
            val packageLine = file.readText().lines().map { it.trim() }.firstOrNull { it.startsWith("package ") }
            assertEquals("package net.waclap.mcvm.binary", packageLine, "${file.fileName} の package 宣言")
        }
    }

    @Test
    fun `layer checker detects forbidden imports and fully qualified references only in code`() {
        val source = listOf(
            "package net.waclap.mcvm.binary",
            "import net.minecraft.world.level.Level",
            "import net.fabricmc.api.ModInitializer",
            "import net.waclap.mcvm.interpreter.Mcvm",
            "import net.waclap.mcvm.minecraft.Bridge as B",
            "val x = net.minecraft.core.BlockPos.ZERO",
            "import net.waclap.mcvm.model.McvmClass",
            "import net.waclap.mcvm.interpreterx.Other",
            "import net.minecraftx.Other",
            "// import net.minecraft.Ignored",
            "/** net.fabricmc の説明",
            " * net.waclap.mcvm.interpreter も説明 */",
            "val s = \"net.minecraft は文字列\" // net.fabricmc",
            "val t = 1 /* net.waclap.mcvm.minecraft */ + 2",
        ).joinToString("\n")
        assertEquals(listOf(2, 3, 4, 5, 6), findViolations("Sample.kt", source, LAYER_PATTERN).map { it.line })
    }

    @Test
    fun `resource checker detects resource and file system access only in code`() {
        val source = listOf(
            "package net.waclap.mcvm.binary",
            "import java.nio.file.Files",
            "val r: ResourceManager? = null",
            "val u = javaClass.getResource(\"/x\")",
            "val v = javaClass.classLoader.getResourceAsStream(\"x\")",
            "val l = ServiceLoader.load(Any::class.java)",
            "val f = java.io.File(\"a\")",
            "import java.io.InputStream",
            "val n = MyResourceManagerLike()",
            "// ResourceManager の説明",
            "val s = \"getResource は文字列\"",
            "val w = Files.readAllBytes(p)",
        ).joinToString("\n")
        assertEquals(listOf(2, 3, 4, 5, 6, 7, 12), findViolations("Sample.kt", source, RESOURCE_PATTERN).map { it.line })
    }

    @Test
    fun `codec checker detects compression, signing and encryption APIs only in code`() {
        val source = listOf(
            "package net.waclap.mcvm.binary",
            "import java.util.zip.GZIPOutputStream",
            "import javax.crypto.Cipher",
            "import java.security.Signature",
            "val d = java.util.zip.Deflater()",
            "import java.util.Objects",
            "import java.util.zipx.Other",
            "/* java.util.zip は使わない */",
            "val s = \"javax.crypto\"",
        ).joinToString("\n")
        assertEquals(listOf(2, 3, 4, 5), findViolations("Sample.kt", source, CODEC_PATTERN).map { it.line })
    }

    /** 1 つのソースの違反を集める。 */
    private fun findViolations(file: String, source: String, pattern: Regex): List<Violation> {
        val originalLines = source.lines()
        return stripCommentsAndStrings(source).lines().mapIndexedNotNull { index, code ->
            if (pattern.containsMatchIn(code)) {
                Violation(file, index + 1, originalLines.getOrElse(index) { "" }.trim())
            } else {
                null
            }
        }
    }

    /**
     * コメントと文字列リテラル（生文字列を含む）の中身を空白に置き換える。改行は残すので行番号は変わらない。
     *
     * 文字列テンプレートの中は検査しない（バイナリ形式のソースでは禁止対象をテンプレートの中に書かない）。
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

    private fun binarySourceFiles(): List<Path> {
        val dir = Paths.get(System.getProperty("user.dir")).resolve("src/main/kotlin/net/waclap/mcvm/binary")
        if (!dir.isDirectory()) fail("binary パッケージのソースディレクトリが見つからない: ${dir.toAbsolutePath()}")
        val files = Files.walk(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.extension == "kt" }.toList()
        }
        if (files.isEmpty()) fail("binary パッケージに Kotlin ソースが 1 つも無い（検査が空振りする）")
        ENTRY_POINTS.filter { entry -> files.none { it.fileName.toString() == entry } }.forEach { missing ->
            fail("公開の入口 $missing が見つからない（入口が検査対象から漏れる）: $dir")
        }
        return files
    }

    private companion object {
        /** 検査対象に必ず含まれるべき公開の入口（要件 8.2 の検査は入口も対象にする）。 */
        val ENTRY_POINTS = listOf("McvmBinaryReader.kt", "McvmBinaryWriter.kt")

        /** パッケージ名を名前の境界で一致させる正規表現を作る（`net.minecraft` は `net.minecraftx` に一致しない）。 */
        fun packagePattern(packages: List<String>): Regex = Regex(
            packages.joinToString("|", prefix = "(?<![\\w.])(", postfix = ")(?![\\w])") { Regex.escape(it) },
        )

        /** 識別子を語の境界で一致させる正規表現を作る（`ResourceManager` は `MyResourceManagerLike` に一致しない）。 */
        fun identifierPattern(identifiers: List<String>): Regex = Regex(
            identifiers.joinToString("|", prefix = "(?<![\\w])(", postfix = ")(?![\\w])") { Regex.escape(it) },
        )

        /** 依存してはならない層（要件 8.1）。 */
        val LAYER_PATTERN = packagePattern(
            listOf(
                "net.minecraft",
                "net.fabricmc",
                "net.waclap.mcvm.interpreter",
                "net.waclap.mcvm.minecraft",
            ),
        )

        /**
         * データパック・リソース・ファイルを探索する API（要件 8.2）。
         *
         * パッケージ（ファイルシステム）と、import なしで届くリソース取得の識別子の両方を見る。
         */
        val RESOURCE_PATTERN = Regex(
            packagePattern(listOf("java.nio.file", "java.io.File")).pattern + "|" +
                identifierPattern(
                    listOf(
                        "ResourceManager",
                        "getResource",
                        "getResources",
                        "getResourceAsStream",
                        "getSystemResource",
                        "getSystemResourceAsStream",
                        "ServiceLoader",
                        "File",
                        "FileInputStream",
                        "RandomAccessFile",
                        "Files",
                        "Paths",
                    ),
                ).pattern,
        )

        /** 圧縮・署名・暗号化の API（要件 8.4）。 */
        val CODEC_PATTERN = packagePattern(listOf("java.util.zip", "javax.crypto", "java.security"))
    }
}
