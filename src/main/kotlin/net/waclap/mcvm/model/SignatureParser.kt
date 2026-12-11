// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * 型・クラス・メソッドシグネチャを文法どおりに解析し、不正を位置つきで拒否する（要件 1.1–1.8）。
 *
 * 文法（空白は一切許さない）:
 * ```
 * type        := "[" ? element
 * element     := "Z" | "C" | "B" | "S" | "I" | "L" | "F" | "D" | "T" | "^" className
 * classSig    := "^" className
 * method      := name "(" typeList ")" typeList
 * constructor := "(" typeList ")"
 * typeList    := 空 | type ( ";" type )*
 * className, name := 1 文字以上。; ( ) [ ^ と空白文字を含まない
 * ```
 *
 * 失敗時は [DefinitionError.INVALID_SIGNATURE] の [McvmDefinitionException] を送出し、
 * detail に元の文字列・0 始まりの位置・理由を含める（要件 1.7）。
 * 文法に別表記が無いため、正しい入力の正規化文字列は入力と同一になる（要件 1.8）。
 */
object SignatureParser {
    /** 型シグネチャを解析する（要件 1.1, 1.2, 1.3）。 */
    fun parseType(text: String): TypeSignature {
        val cursor = Cursor(text)
        val type = cursor.type()
        cursor.expectEnd()
        return type
    }

    /** クラスシグネチャ `^{クラス名}` からクラス名を取り出す（要件 1.4）。例: `"^a.b"` → `"a.b"`。 */
    fun parseClassSignature(text: String): String {
        val cursor = Cursor(text)
        if (cursor.current != '^') cursor.fail("missing '^'")
        cursor.advance()
        val name = cursor.className()
        cursor.expectEnd()
        return name
    }

    /** クラス名が文法に合う（1 文字以上で、`; ( ) [ ^` と空白文字を含まない）なら true。 */
    fun isValidClassName(name: String): Boolean = name.isNotEmpty() && name.none { it.isForbidden }

    /**
     * メソッドシグネチャ `{関数名}(t0;...;tn)tr0;...`、またはコンストラクター形式 `(t0;...;tn)` を解析する（要件 1.5, 1.6）。
     *
     * @param id 生成する [MethodSignature] の VM 内の通し番号（intern 表が与える）。
     */
    internal fun parseMethod(text: String, id: Int): MethodSignature {
        val cursor = Cursor(text)
        val name = cursor.methodName()
        cursor.advance() // "("
        val params = cursor.typeList(closedByParen = true)
        val returns = if (name.isEmpty()) {
            if (!cursor.atEnd) cursor.fail("constructor cannot have return types")
            emptyList()
        } else {
            cursor.typeList(closedByParen = false)
        }
        return MethodSignature(id, name, params, returns, text)
    }

    /** クラス名・関数名に使えない文字か。 */
    private val Char.isForbidden: Boolean get() = this in FORBIDDEN || isWhitespace()

    private const val FORBIDDEN = ";()[^"

    private val KINDS_BY_CODE: Map<Char, TypeKind> = TypeKind.entries.associateBy { it.code }

    /** 解析中の文字列と現在位置。 */
    private class Cursor(val text: String) {
        var position: Int = 0
            private set

        val atEnd: Boolean get() = position >= text.length

        /** 現在位置の文字。末尾なら null。 */
        val current: Char? get() = text.getOrNull(position)

        fun advance() {
            position++
        }

        /** [at] の位置を問題の位置として、元の文字列・位置・理由つきで拒否する（要件 1.7）。 */
        fun fail(reason: String, at: Int = position): Nothing =
            throw McvmDefinitionException(DefinitionError.INVALID_SIGNATURE, "\"$text\" at $at: $reason")

        /** 現在位置の文字を文法に合わない文字として拒否する。 */
        fun unexpected(): Nothing = fail(current?.let { "unexpected character '$it'" } ?: "unexpected end")

        /** 末尾に達していなければ余分な文字として拒否する。 */
        fun expectEnd() {
            if (!atEnd) unexpected()
        }

        /** `type := "[" ? element`（要件 1.2, 1.3）。 */
        fun type(): TypeSignature {
            val isArray = current == '['
            if (isArray) {
                advance()
                if (current == '[') fail("multi-dimensional array")
            }
            val code = current
            if (code == null || code == ';' || code == ')') fail("empty element")
            val kind = KINDS_BY_CODE[code] ?: fail("unknown type '$code'")
            advance()
            val className = if (kind == TypeKind.OBJECT) className() else null
            return TypeSignature(kind, isArray, className)
        }

        /** 禁止文字の手前までをクラス名として読む。空なら拒否する。 */
        fun className(): String {
            val start = position
            val name = readName()
            if (name.isEmpty()) fail("empty class name", at = start)
            return name
        }

        /** 関数名を読み、`(` の位置で止まる。コンストラクター形式なら空文字列を返す。 */
        fun methodName(): String {
            val name = readName()
            when (current) {
                '(' -> return name
                null -> fail(if (name.isEmpty()) "empty name" else "missing '('")
                else -> unexpected()
            }
        }

        /**
         * `typeList := 空 | type ( ";" type )*`。
         *
         * @param closedByParen 引数の並びなら true（`)` で閉じ、その `)` を読み進める）。戻り値の並びなら false（末尾で終わる）。
         */
        fun typeList(closedByParen: Boolean): List<TypeSignature> = buildList {
            if (closesList(closedByParen)) return@buildList
            while (true) {
                add(type())
                when (current) {
                    ';' -> {
                        val semicolon = position
                        advance()
                        if (atEnd || current == ')') fail("trailing ';'", at = semicolon)
                    }
                    else -> if (closesList(closedByParen)) return@buildList else unexpected()
                }
            }
        }

        /** 並びの終端にいれば true。引数の並びでは `)` を読み進め、末尾なら `)` の欠落として拒否する。 */
        private fun closesList(closedByParen: Boolean): Boolean = when {
            !closedByParen -> atEnd
            atEnd -> fail("missing ')'")
            current == ')' -> {
                advance()
                true
            }
            else -> false
        }

        private fun readName(): String {
            val start = position
            while (current?.isForbidden == false) advance()
            return text.substring(start, position)
        }
    }
}
