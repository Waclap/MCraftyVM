// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.McvmCommandException

/**
 * 固定コマンドの解析結果の保持と再利用の規則（要件 1.1, 3.1, 3.3, 3.5, 4.1, 4.3, 5.1, 5.4–5.6, 6.2, 7.3）。
 *
 * 呼び出し回数を記録する偽の [FixedCommandParsing] を使い、Minecraft を起動せずに検証する。
 */
class FixedCommandCacheTest {
    /** 偽の文脈。権限レベル [level]（無ければ null）と、保持した解析結果を使えるかどうか [usable] を持つ。 */
    private data class Source(val level: Int?, val usable: Boolean = true)

    /** 各処理の呼び出し回数を記録し、挙動を差し替えられる偽の差し込み処理。 */
    private class FakeParsing : FixedCommandParsing<Source, Int, String> {
        var tree: Any = Any()
        var compile: (Int, String) -> String? = { level, command -> "cached:$command@$level" }
        var usable: (String, Source) -> Boolean = { _, source -> source.usable }
        var normal: (Source, String) -> String = { _, command -> "parsed:$command" }

        var treeOfCalls = 0
        var parseForCacheCalls = 0
        var isUsableByCalls = 0
        var parseCalls = 0

        override fun treeOf(source: Source): Any {
            treeOfCalls++
            return tree
        }

        override fun levelOf(source: Source): Int? = source.level

        override fun parseForCache(tree: Any, level: Int, command: String): String? {
            parseForCacheCalls++
            return compile(level, command)
        }

        override fun isUsableBy(parsed: String, source: Source): Boolean {
            isUsableByCalls++
            return usable(parsed, source)
        }

        override fun parse(source: Source, command: String): String {
            parseCalls++
            return normal(source, command)
        }
    }

    private val op = Source(level = 2)

    // --- 再利用 ---

    /** 初回はコンパイル用の文脈で解析して記録し、その結果を返す（要件 1.1）。 */
    @Test
    fun `the first resolve compiles once and returns the compiled result`() {
        val parsing = FakeParsing()
        val cache = FixedCommandCache(parsing)

        assertEquals("cached:say hi@2", cache.resolve(op, "say hi"))
        assertEquals(1, parsing.parseForCacheCalls)
        assertEquals(0, parsing.parseCalls)
        assertEquals(1, parsing.isUsableByCalls)
        assertEquals(1, cache.size)
    }

    /** 同じ文字列・同じ権限レベルの 2 回目は、どちらの解析も呼ばない（要件 1.1）。 */
    @Test
    fun `the second resolve skips both parsers`() {
        val parsing = FakeParsing()
        val cache = FixedCommandCache(parsing)

        cache.resolve(op, "say hi")
        assertEquals("cached:say hi@2", cache.resolve(op, "say hi"))

        assertEquals(1, parsing.parseForCacheCalls)
        assertEquals(0, parsing.parseCalls)
        assertEquals(2, parsing.isUsableByCalls)
    }

    /** 権限レベルが違えば別の項目として解析する（要件 3.1）。 */
    @Test
    fun `different levels are parsed separately`() {
        val parsing = FakeParsing()
        val cache = FixedCommandCache(parsing)

        assertEquals("cached:say hi@2", cache.resolve(Source(level = 2), "say hi"))
        assertEquals("cached:say hi@0", cache.resolve(Source(level = 0), "say hi"))

        assertEquals(2, parsing.parseForCacheCalls)
        assertEquals(2, cache.size)
    }

    /** 権限レベルが無ければ保持を読み書きせず、毎回通常の解析を行う（要件 6.2）。 */
    @Test
    fun `a source without a level is never stored and is parsed every time`() {
        val parsing = FakeParsing()
        val cache = FixedCommandCache(parsing)
        val custom = Source(level = null)

        assertEquals("parsed:say hi", cache.resolve(custom, "say hi"))
        assertEquals("parsed:say hi", cache.resolve(custom, "say hi"))

        assertEquals(2, parsing.parseCalls)
        assertEquals(0, parsing.parseForCacheCalls)
        assertEquals(0, parsing.treeOfCalls)
        assertEquals(0, parsing.isUsableByCalls)
        assertEquals(0, cache.size)
    }

    // --- キャッシュ不可 ---

    /** コンパイル用の文脈で解析できなければ「キャッシュ不可」を記録し、以後は通常の解析だけを行う（要件 3.5, 6.2）。 */
    @Test
    fun `a null compile result marks the key uncacheable`() {
        val parsing = FakeParsing().apply { compile = { _, _ -> null } }
        val cache = FixedCommandCache(parsing)

        assertEquals("parsed:kill @s", cache.resolve(op, "kill @s"))
        assertEquals("parsed:kill @s", cache.resolve(op, "kill @s"))
        assertEquals("parsed:kill @s", cache.resolve(op, "kill @s"))

        assertEquals(1, parsing.parseForCacheCalls)
        assertEquals(3, parsing.parseCalls)
        assertEquals(0, parsing.isUsableByCalls)
        assertEquals(1, cache.size)
    }

    /** コンパイル用の文脈での解析の例外も「キャッシュ不可」として扱い、利用者には見せない（要件 3.5, 6.2）。 */
    @Test
    fun `a throwing compile marks the key uncacheable`() {
        val parsing = FakeParsing().apply { compile = { _, _ -> throw IllegalStateException("no entity") } }
        val cache = FixedCommandCache(parsing)

        assertEquals("parsed:kill @s", cache.resolve(op, "kill @s"))
        assertEquals("parsed:kill @s", cache.resolve(op, "kill @s"))

        assertEquals(1, parsing.parseForCacheCalls)
        assertEquals(2, parsing.parseCalls)
    }

    /** コンパイル用の文脈での解析の Error は捕捉しない。 */
    @Test
    fun `an error from compile is not caught`() {
        val error = StackOverflowError()
        val parsing = FakeParsing().apply { compile = { _, _ -> throw error } }
        val cache = FixedCommandCache(parsing)

        assertSame(error, assertFailsWith<StackOverflowError> { cache.resolve(op, "say hi") })
    }

    /** 通常の解析の例外はそのまま伝わり、何も記録されず、次も改めて解析する（要件 4.1, 4.3）。 */
    @Test
    fun `a parse failure propagates and the next resolve parses again`() {
        val failure = McvmCommandException("Unknown command")
        var fail = true
        val parsing = FakeParsing().apply {
            compile = { _, _ -> null }
            normal = { _, command -> if (fail) throw failure else "parsed:$command" }
        }
        val cache = FixedCommandCache(parsing)

        assertSame(failure, assertFailsWith<McvmCommandException> { cache.resolve(op, "foo") })
        fail = false
        assertEquals("parsed:foo", cache.resolve(op, "foo"))

        assertEquals(2, parsing.parseCalls)
    }

    /** 通常の解析の例外は、権限レベルが無い文脈でもそのまま伝わる（要件 4.1）。 */
    @Test
    fun `a parse failure propagates for a source without a level`() {
        val failure = McvmCommandException("Unknown command")
        val parsing = FakeParsing().apply { normal = { _, _ -> throw failure } }
        val cache = FixedCommandCache(parsing)

        assertSame(failure, assertFailsWith<McvmCommandException> { cache.resolve(Source(level = null), "foo") })
        assertEquals(0, cache.size)
    }

    // --- 使用可否 ---

    /** 現在の文脈で使えなければ通常の解析の結果を返し、保持は変えない（要件 3.3）。 */
    @Test
    fun `an unusable source falls back to parse and keeps the entry`() {
        val parsing = FakeParsing()
        val cache = FixedCommandCache(parsing)

        assertEquals("cached:time query gametime@2", cache.resolve(op, "time query gametime"))
        assertEquals("parsed:time query gametime", cache.resolve(Source(level = 2, usable = false), "time query gametime"))
        assertEquals("cached:time query gametime@2", cache.resolve(op, "time query gametime"))

        assertEquals(1, parsing.parseForCacheCalls)
        assertEquals(1, parsing.parseCalls)
        assertEquals(1, cache.size)
    }

    /** 新しく解析した結果も、使う前に使用可否を判定する（要件 3.3）。 */
    @Test
    fun `a freshly compiled entry is checked before use`() {
        val parsing = FakeParsing()
        val cache = FixedCommandCache(parsing)

        assertEquals("parsed:say hi", cache.resolve(Source(level = 2, usable = false), "say hi"))
        assertEquals("cached:say hi@2", cache.resolve(op, "say hi"))

        assertEquals(1, parsing.parseForCacheCalls)
        assertEquals(1, parsing.parseCalls)
    }

    /** 使用可否の判定の例外は利用者に見せず、通常の解析の結果を返す。保持は変えない（要件 3.3）。 */
    @Test
    fun `a throwing usability check falls back to parse and keeps the entry`() {
        var broken = false
        val parsing = FakeParsing().apply {
            usable = { _, _ -> if (broken) throw IllegalArgumentException("bad") else true }
        }
        val cache = FixedCommandCache(parsing)

        cache.resolve(op, "say hi")
        broken = true
        assertEquals("parsed:say hi", cache.resolve(op, "say hi"))
        broken = false
        assertEquals("cached:say hi@2", cache.resolve(op, "say hi"))

        assertEquals(1, parsing.parseForCacheCalls)
        assertEquals(1, parsing.parseCalls)
        assertEquals(1, cache.size)
    }

    // --- 破棄 ---

    /** コマンドツリーが置き換わると全件を破棄し、改めて解析する（要件 5.1, 5.6）。 */
    @Test
    fun `a new command tree clears all entries`() {
        val parsing = FakeParsing()
        val cache = FixedCommandCache(parsing)

        cache.resolve(op, "a")
        cache.resolve(op, "b")
        assertEquals(2, cache.size)

        parsing.tree = Any()
        cache.resolve(op, "a")

        assertEquals(1, cache.size)
        assertEquals(3, parsing.parseForCacheCalls)
    }

    /** 等しいが同一でないコマンドツリーも置き換えとして扱う（要件 5.1）。 */
    @Test
    fun `tree change is detected by identity`() {
        val parsing = FakeParsing().apply { tree = String(charArrayOf('t')) }
        val cache = FixedCommandCache(parsing)

        cache.resolve(op, "a")
        parsing.tree = String(charArrayOf('t'))
        cache.resolve(op, "a")

        assertEquals(2, parsing.parseForCacheCalls)
    }

    /** [FixedCommandCache.clear] で全件を破棄し、次は改めて解析する（要件 5.6）。 */
    @Test
    fun `clear empties the cache`() {
        val parsing = FakeParsing()
        val cache = FixedCommandCache(parsing)

        cache.resolve(op, "a")
        cache.resolve(op, "b")
        cache.clear()

        assertEquals(0, cache.size)
        cache.resolve(op, "a")
        assertEquals(3, parsing.parseForCacheCalls)
    }

    // --- 上限と LRU ---

    /** 既定の上限は 4,096 件（要件 5.4）。 */
    @Test
    fun `the default capacity is 4096`() {
        assertEquals(4096, FixedCommandCache(FakeParsing()).capacity)
    }

    /** 上限は 1 以上でなければならない。 */
    @Test
    fun `capacity must be positive`() {
        assertFailsWith<IllegalArgumentException> { FixedCommandCache(FakeParsing(), capacity = 0) }
    }

    /** 上限を超えると、最も長く使われていない項目から破棄し、破棄した項目は次に改めて解析する（要件 5.4–5.6）。 */
    @Test
    fun `overflow evicts the least recently used entry`() {
        val parsing = FakeParsing()
        val cache = FixedCommandCache(parsing, capacity = 2)

        cache.resolve(op, "a")
        cache.resolve(op, "b")
        cache.resolve(op, "a") // a を最近使ったので、b が最も長く使われていない
        cache.resolve(op, "c")
        assertEquals(2, cache.size)
        assertEquals(3, parsing.parseForCacheCalls)

        cache.resolve(op, "a")
        assertEquals(3, parsing.parseForCacheCalls)

        cache.resolve(op, "b")
        assertEquals(4, parsing.parseForCacheCalls)
        assertEquals(2, cache.size)
    }

    /** キャッシュ不可の項目も上限に数え、件数は上限を超えない（要件 5.4）。 */
    @Test
    fun `size never exceeds capacity`() {
        val parsing = FakeParsing().apply { compile = { _, command -> if (command.startsWith("u")) null else command } }
        val cache = FixedCommandCache(parsing, capacity = 3)

        for (i in 0 until 20) {
            cache.resolve(Source(level = i % 4), if (i % 2 == 0) "u$i" else "c$i")
            assertTrue(cache.size <= 3)
        }
        assertEquals(3, cache.size)
    }
}
