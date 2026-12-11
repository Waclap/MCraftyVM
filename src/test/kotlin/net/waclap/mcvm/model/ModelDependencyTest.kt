// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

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
 * model パッケージの依存関係の制約をソースの字句検査で確かめる。
 *
 * - Minecraft・Fabric・上位層（インタプリタ、Minecraft 連携、バイナリ）を参照しない（要件 14.3）。
 * - memory パッケージからは設計の Allowed Dependencies に挙げた公開型だけを import する（要件 14.4）。
 * - Kotlin の `internal` はモジュール単位で見えるため、`McvmMemory` / `Frame` の `internal` メンバー名と、
 *   `internal constructor` を持つ型の生成式がソースに現れないことを確かめる（要件 14.4）。
 *
 * コメントと文字列リテラルは検査の前に空白へ置き換える（KDoc の説明文で誤検出しないため）。
 * 文字列テンプレート `${...}` の中はコードとして検査する。
 */
class ModelDependencyTest {
    private companion object {
        /** 依存してはならないパッケージ。名前の境界で一致させる（`binary` は `binaryx` に一致しない）。 */
        val FORBIDDEN_PACKAGES = listOf(
            "net.minecraft",
            "com.mojang",
            "net.fabricmc",
            "net.waclap.mcvm.interpreter",
            "net.waclap.mcvm.minecraft",
            "net.waclap.mcvm.binary",
        )

        /** memory パッケージの完全修飾名。 */
        const val MEMORY_PACKAGE = "net.waclap.mcvm.memory"

        /** memory パッケージから import してよい公開型（設計の Allowed Dependencies）。 */
        val ALLOWED_MEMORY_TYPES = setOf(
            "McvmMemory",
            "McvmConfig",
            "FrameLayout",
            "McvmObject",
            "StackType",
            "StringArray",
            "McvmObjectArray",
        )

        /**
         * `McvmMemory` / `Frame` の `internal` メンバー名と `internal object` の名前。
         * vm-memory 側で `internal` メンバーを追加・改名したら、この一覧を更新する（Revalidation Trigger）。
         */
        val INTERNAL_MEMBER_NAMES = listOf(
            // スタック配列 8 種
            "intStack", "longStack", "stringStack", "objectStack",
            "intArrayStack", "longArrayStack", "stringArrayStack", "objectArrayStack",
            // スタックの位置 8 種
            "intTop", "longTop", "stringTop", "objectTop",
            "intArrayTop", "longArrayTop", "stringArrayTop", "objectArrayTop",
            // 変数リストとホルダー配列 7 種
            "varList", "longHolders", "stringHolders", "objectHolders",
            "intArrayHolders", "longArrayHolders", "stringArrayHolders", "objectArrayHolders",
            // フレームのベース 8 種
            "varListBase", "longHolderBase", "stringHolderBase", "objectHolderBase",
            "intArrayHolderBase", "longArrayHolderBase", "stringArrayHolderBase", "objectArrayHolderBase",
            // スタックの記録
            "markTops", "markTags", "markCount",
            // Frame の internal メンバー
            "caller", "markBase",
            // internal object
            "PackedBits",
        )

        /** `internal constructor` を持つ型。これらの生成式（`型名(`）が現れてはならない。 */
        val INTERNAL_CONSTRUCTOR_TYPES = listOf(
            "Frame",
            "VarList",
            "LongHolder",
            "StringHolder",
            "ObjectHolder",
            "IntArrayHolder",
            "LongArrayHolder",
            "StringArrayHolder",
            "ObjectArrayHolder",
            "StackMark",
        )

        val FORBIDDEN_PACKAGE_PATTERN = Regex(
            FORBIDDEN_PACKAGES.joinToString("|", prefix = "(?<![\\w.])(", postfix = ")(?![\\w])") { Regex.escape(it) },
        )

        /** memory パッケージからの import。`as` による別名も許す。 */
        val MEMORY_IMPORT_PATTERN = Regex("^\\s*import\\s+${Regex.escape(MEMORY_PACKAGE)}\\.([\\w.*]+)")

        /** 識別子として完全一致させる（`varListSize` は `varList` に一致しない）。 */
        val INTERNAL_MEMBER_PATTERN = Regex(
            INTERNAL_MEMBER_NAMES.joinToString("|", prefix = "(?<![\\w`])(", postfix = ")(?![\\w`])"),
        )

        /** 生成式。`.Frame(` のような修飾付きの呼び出しも含む。 */
        val INTERNAL_CONSTRUCTOR_PATTERN = Regex(
            INTERNAL_CONSTRUCTOR_TYPES.joinToString("|", prefix = "(?<!\\w)(", postfix = ")\\s*\\("),
        )
    }

    /** 1 件の違反（ファイル名・行番号・規則・行の内容）。 */
    private data class Violation(val file: String, val line: Int, val rule: String, val text: String) {
        override fun toString(): String = "$file:$line [$rule]: $text"
    }

    /** コードの文脈。文字列テンプレートの入れ子を表すためにスタックで持つ。 */
    private enum class Mode { CODE, BRACE, STRING, RAW_STRING, TEMPLATE }

    /**
     * コメント・文字列リテラル・文字リテラルの中身を空白に置き換える。改行は残すので行番号は変わらない。
     * 入れ子のブロックコメント（Kotlin の仕様）と、文字列テンプレート `${...}` の中のコードを扱う。
     */
    private fun stripCommentsAndStrings(source: String): String {
        val out = StringBuilder(source.length)
        val modes = ArrayDeque<Mode>().apply { addLast(Mode.CODE) }
        var i = 0

        fun blank(c: Char) {
            out.append(if (c == '\n') '\n' else ' ')
        }

        fun startsWithAt(token: String): Boolean = source.startsWith(token, i)

        while (i < source.length) {
            val c = source[i]
            when (modes.last()) {
                Mode.CODE, Mode.BRACE, Mode.TEMPLATE -> when {
                    startsWithAt("//") -> {
                        while (i < source.length && source[i] != '\n') blank(source[i++])
                    }
                    startsWithAt("/*") -> {
                        var depth = 0
                        while (i < source.length) {
                            if (startsWithAt("/*")) {
                                depth++
                                blank(source[i++]); blank(source[i++])
                            } else if (startsWithAt("*/")) {
                                depth--
                                blank(source[i++]); blank(source[i++])
                                if (depth == 0) break
                            } else {
                                blank(source[i++])
                            }
                        }
                    }
                    startsWithAt("\"\"\"") -> {
                        modes.addLast(Mode.RAW_STRING)
                        repeat(3) { blank(source[i++]) }
                    }
                    c == '"' -> {
                        modes.addLast(Mode.STRING)
                        blank(source[i++])
                    }
                    c == '\'' -> {
                        // 文字リテラル（'"' などで文字列と誤認しないため）
                        blank(source[i++])
                        while (i < source.length && source[i] != '\'') {
                            if (source[i] == '\\' && i + 1 < source.length) blank(source[i++])
                            blank(source[i++])
                        }
                        if (i < source.length) blank(source[i++])
                    }
                    c == '{' -> {
                        modes.addLast(Mode.BRACE)
                        out.append(source[i++])
                    }
                    c == '}' -> {
                        when (modes.last()) {
                            Mode.BRACE -> {
                                modes.removeLast()
                                out.append(source[i++])
                            }
                            Mode.TEMPLATE -> {
                                // テンプレートの終わり。文字列へ戻る
                                modes.removeLast()
                                blank(source[i++])
                            }
                            else -> out.append(source[i++])
                        }
                    }
                    else -> out.append(source[i++])
                }
                Mode.STRING, Mode.RAW_STRING -> {
                    val raw = modes.last() == Mode.RAW_STRING
                    when {
                        startsWithAt("\${") -> {
                            modes.addLast(Mode.TEMPLATE)
                            blank(source[i++]); blank(source[i++])
                        }
                        c == '$' && i + 1 < source.length && (source[i + 1].isLetter() || source[i + 1] == '_') -> {
                            // `$name` 形式のテンプレート。名前はコードとして残す
                            blank(source[i++])
                            while (i < source.length && (source[i].isLetterOrDigit() || source[i] == '_')) out.append(source[i++])
                        }
                        !raw && c == '\\' && i + 1 < source.length -> {
                            blank(source[i++]); blank(source[i++])
                        }
                        raw && startsWithAt("\"\"\"") -> {
                            // 閉じ引用符の直前に余分な " が続く場合も、最後の 3 つで閉じる
                            while (startsWithAt("\"\"\"\"")) blank(source[i++])
                            modes.removeLast()
                            repeat(3) { blank(source[i++]) }
                        }
                        !raw && c == '"' -> {
                            modes.removeLast()
                            blank(source[i++])
                        }
                        else -> blank(source[i++])
                    }
                }
            }
        }
        return out.toString()
    }

    /** 1 つのソースの全規則の違反を集める。 */
    private fun findViolations(file: String, source: String): List<Violation> {
        val originalLines = source.lines()
        val violations = mutableListOf<Violation>()
        stripCommentsAndStrings(source).lines().forEachIndexed { index, code ->
            fun report(rule: String) {
                violations += Violation(file, index + 1, rule, originalLines.getOrElse(index) { "" }.trim())
            }
            if (FORBIDDEN_PACKAGE_PATTERN.containsMatchIn(code)) report("禁止パッケージ")
            MEMORY_IMPORT_PATTERN.find(code)?.let { match ->
                val imported = match.groupValues[1]
                if (imported !in ALLOWED_MEMORY_TYPES) report("許可外の memory import: $imported")
            }
            INTERNAL_MEMBER_PATTERN.findAll(code).forEach { report("internal メンバー: ${it.groupValues[1]}") }
            INTERNAL_CONSTRUCTOR_PATTERN.findAll(code).forEach { report("internal constructor: ${it.groupValues[1]}") }
        }
        return violations
    }

    private fun modelSourceDir(): Path {
        val projectDir = Paths.get(System.getProperty("user.dir"))
        val dir = projectDir.resolve("src/main/kotlin/net/waclap/mcvm/model")
        if (!dir.isDirectory()) fail("model パッケージのソースディレクトリが見つからない: ${dir.toAbsolutePath()}")
        return dir
    }

    private fun modelSourceFiles(): List<Path> {
        val files = Files.walk(modelSourceDir()).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.extension == "kt" }.toList()
        }
        if (files.isEmpty()) fail("model パッケージに Kotlin ソースが 1 つも無い（検査が空振りする）")
        return files
    }

    @Test
    fun `model sources satisfy import and memory internal constraints`() {
        val violations = modelSourceFiles().flatMap { findViolations(it.fileName.toString(), it.readText()) }
        assertTrue(violations.isEmpty(), "依存関係の制約への違反:\n" + violations.joinToString("\n"))
    }

    @Test
    fun `model sources all belong to the model package`() {
        modelSourceFiles().forEach { file ->
            val packageLine = file.readText().lines().map { it.trim() }.firstOrNull { it.startsWith("package ") }
            assertEquals("package net.waclap.mcvm.model", packageLine, "${file.fileName} の package 宣言")
        }
    }

    @Test
    fun `checker detects forbidden imports and fully qualified references`() {
        val source = listOf(
            "package net.waclap.mcvm.model",
            "import net.minecraft.world.level.Level",
            "import com.mojang.logging.LogUtils",
            "import net.fabricmc.api.ModInitializer",
            "import net.waclap.mcvm.interpreter.Mcvm",
            "import net.waclap.mcvm.binary.Reader",
            "import net.waclap.mcvm.minecraft.Bridge",
            "val x = net.minecraft.core.BlockPos.ZERO",
            "import java.util.HashMap",
            "import net.waclap.mcvm.binaryx.Other",
            "// import net.minecraft.Ignored",
            "/** net.fabricmc の説明 */",
            "val s = \"net.minecraft は文字列\"",
        ).joinToString("\n")
        val lines = findViolations("Sample.kt", source).map { it.line }
        assertEquals(listOf(2, 3, 4, 5, 6, 7, 8), lines)
    }

    @Test
    fun `checker accepts only allowed memory types`() {
        val source = listOf(
            "package net.waclap.mcvm.model",
            "import net.waclap.mcvm.memory.McvmMemory",
            "import net.waclap.mcvm.memory.McvmConfig",
            "import net.waclap.mcvm.memory.FrameLayout",
            "import net.waclap.mcvm.memory.McvmObject",
            "import net.waclap.mcvm.memory.StackType",
            "import net.waclap.mcvm.memory.StringArray",
            "import net.waclap.mcvm.memory.McvmObjectArray",
            "import net.waclap.mcvm.memory.McvmMemoryException",
            "import net.waclap.mcvm.memory.Frame",
            "import net.waclap.mcvm.memory.*",
            "import net.waclap.mcvm.memory.PackedBits",
        ).joinToString("\n")
        val rules = findViolations("Sample.kt", source).map { it.line to it.rule }
        assertEquals(
            listOf(
                9 to "許可外の memory import: McvmMemoryException",
                10 to "許可外の memory import: Frame",
                11 to "許可外の memory import: *",
                12 to "許可外の memory import: PackedBits",
                12 to "internal メンバー: PackedBits",
            ),
            rules,
        )
    }

    @Test
    fun `checker detects internal member names as exact identifiers only`() {
        val source = listOf(
            "package net.waclap.mcvm.model",
            "val a = intStack[intTop - 1]",
            "val b = this.varList[varListBase]",
            "val c = frame.caller",
            "val d = markTops[markCount]",
            "val e = PackedBits.pack(1, 2)",
            "val f = layout.varListSize + layout.objectHolderSize",
            "val g = callerClass",
            "/** varList と intStack を説明するだけの KDoc */",
            "val h = \"varList\" // intTop",
            "val i = \"\${varList[0]}\"",
            "val j = '\"'; val k = objectHolders",
            "val l = \"top=\$markTags!\"",
        ).joinToString("\n")
        val found = findViolations("Sample.kt", source).map { it.line to it.rule }
        assertEquals(
            listOf(
                2 to "internal メンバー: intStack",
                2 to "internal メンバー: intTop",
                3 to "internal メンバー: varList",
                3 to "internal メンバー: varListBase",
                4 to "internal メンバー: caller",
                5 to "internal メンバー: markTops",
                5 to "internal メンバー: markCount",
                6 to "internal メンバー: PackedBits",
                11 to "internal メンバー: varList",
                12 to "internal メンバー: objectHolders",
                13 to "internal メンバー: markTags",
            ),
            found,
        )
    }

    @Test
    fun `checker detects constructor calls of internal constructor types`() {
        val source = listOf(
            "package net.waclap.mcvm.model",
            "val a = Frame(null, 0)",
            "val b = VarList (memory)",
            "val c = net.waclap.mcvm.memory.ObjectHolder(memory)",
            "val d = StackMark(3)",
            "fun frame(): Frame? = null",
            "val e: LongHolder? = null",
            "val f = FrameImage(1)",
            "val g = myFrame(1)",
            "/* Frame(x) は説明 /* 入れ子 */ VarList(y) */",
        ).joinToString("\n")
        val found = findViolations("Sample.kt", source).map { it.line to it.rule }
        assertEquals(
            listOf(
                2 to "internal constructor: Frame",
                3 to "internal constructor: VarList",
                4 to "internal constructor: ObjectHolder",
                5 to "internal constructor: StackMark",
            ),
            found,
        )
    }
}
