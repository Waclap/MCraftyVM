// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import java.io.IOException
import java.lang.ref.WeakReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.interpreter.McvmCommandException
import net.waclap.mcvm.interpreter.McvmInstructionLimitException
import net.waclap.mcvm.memory.AllocationMeter

/**
 * 文脈スタック上の反復要素の規則（要件 1.4, 1.5, 2.6, 2.9, 3.3, 3.5–3.7, 3.10, 6.1–6.5, 6.8）。
 *
 * 文字列を文脈とし、展開を差し替えた文脈スタックを使って、Minecraft を起動せずに実行する。
 */
class SourceIterationStackTest {
    /** 展開を [expansion] に差し替え、実行したコマンドを「文脈:コマンド」の形で記録する文脈スタック。 */
    private class ExpandingStack(
        val commands: MutableList<String> = mutableListOf(),
        private val expansion: (source: String, modifiers: String) -> List<String>,
    ) : McvmSourceStack<String>({ source, command ->
        commands += "$source:$command"
        1
    }) {
        /** 展開に渡された起点の文脈・修飾文字列・固定かどうか。 */
        val expandCalls = mutableListOf<Triple<String, String, Boolean>>()

        override fun expandSource(source: String, modifiers: String, fixed: Boolean): List<String> {
            expandCalls += Triple(source, modifiers, fixed)
            return expansion(source, modifiers)
        }
    }

    /** 修飾文字列を空白で区切った各語を文脈とし、`root` を積んだ文脈スタックを返す。 */
    private fun splittingStack(): ExpandingStack =
        ExpandingStack { _, modifiers -> modifiers.split(' ').filter { it.isNotEmpty() } }.apply { push("root") }

    // --- 展開と切り替え ---

    /** 展開は一番上の文脈・修飾文字列・固定かどうかを受け取り、反復要素を 1 つ積む（要件 1.5, 6.2, 6.3）。 */
    @Test
    fun `expansion pushes one element whose current source is the origin`() {
        val stack = splittingStack()

        stack.expandFromVm("a b", fixed = true)

        assertEquals(listOf(Triple("root", "a b", true)), stack.expandCalls)
        assertEquals(2, stack.size)
        assertEquals("root", stack.peek())
        assertTrue(stack.hasIterationAbove(1))
        stack.expandFromVm("c", fixed = false)
        assertEquals(Triple("root", "c", false), stack.expandCalls.last())
    }

    /** 切り替えた文脈は次の切り替えまでコマンドに使われ、終わると下の文脈に戻る（要件 3.3, 3.5）。 */
    @Test
    fun `advance switches the source in order and removes the finished iteration`() {
        val stack = splittingStack()
        stack.expandFromVm("a b", fixed = false)
        stack.execute("before")

        while (stack.advance()) {
            assertEquals(2, stack.size)
            stack.execute("one")
            stack.execute("two")
        }
        stack.execute("after")

        assertEquals(listOf("root:before", "a:one", "a:two", "b:one", "b:two", "root:after"), stack.commands)
        assertEquals(1, stack.size)
        assertFalse(stack.hasIterationAbove(0))
    }

    /** 0 件の展開は失敗ではなく、空の反復要素を積む（要件 1.4, 1.5）。 */
    @Test
    fun `an empty expansion pushes an iteration that ends at the first advance`() {
        val stack = splittingStack()

        stack.expandFromVm("", fixed = false)
        assertEquals(2, stack.size)
        assertEquals("root", stack.peek())
        assertTrue(stack.hasIterationAbove(1))

        assertFalse(stack.advance())
        assertEquals(1, stack.size)
        assertEquals("root", stack.peek())
    }

    /** 内側の展開は外側の現在の文脈を起点にし、内側が終わるまで外側の位置を保つ（要件 3.3, 3.6）。 */
    @Test
    fun `nested iterations keep the outer position`() {
        val stack = ExpandingStack { source, modifiers -> modifiers.split(' ').map { "$source/$it" } }
        stack.push("root")
        val visited = mutableListOf<String?>()

        stack.expandFromVm("a b", fixed = false)
        while (stack.advance()) {
            visited += stack.peek()
            stack.expandFromVm("x y", fixed = false)
            assertEquals(3, stack.size)
            while (stack.advance()) visited += stack.peek()
        }

        assertEquals(
            listOf<String?>("root/a", "root/a/x", "root/a/y", "root/b", "root/b/x", "root/b/y"),
            visited,
        )
        assertEquals(1, stack.size)
    }

    /** 展開の後に、返した一覧が変わっても、反復する文脈は変わらない（要件 3.7）。 */
    @Test
    fun `later changes to the returned list do not affect the iteration`() {
        val returned = mutableListOf("a", "b", "c")
        val stack = ExpandingStack { _, _ -> returned }
        stack.push("root")
        stack.expandFromVm("m", fixed = false)

        assertTrue(stack.advance())
        returned.clear()
        returned += "z"

        val rest = buildList { while (stack.advance()) add(stack.peek()) }
        assertEquals(listOf<String?>("b", "c"), rest)
    }

    /** 切り替え・判定・巻き戻しのくり返しで確保しない（要件 3.10）。 */
    @Test
    fun `advance and the clean-up operations do not allocate`() {
        val count = 200_000
        val sources = List(count) { if (it % 2 == 0) "even" else "odd" }
        val stack = ExpandingStack { _, _ -> sources }
        stack.push("root")
        stack.expandFromVm("many", fixed = false)
        var switched = 0

        val bytes = AllocationMeter.allocatedBytes(iterations = 100_000) {
            if (stack.hasIterationAbove(1) && stack.advance()) switched++
            stack.push("extra")
            stack.dropIterations(2)
            stack.rewind(2)
        }

        // 計測そのもののわずかな確保は許す（10 万回のどれかの操作が毎回確保すれば、大きく超える）
        assertTrue(bytes <= 1_024, "allocated $bytes bytes")
        assertEquals(120_000, switched)
        assertEquals(2, stack.size)
    }

    // --- 展開の失敗 ---

    /** 文脈が無ければ、コマンドの実行と同じ原因の失敗になり、展開を呼ばない（要件 2.6, 2.9）。 */
    @Test
    fun `expansion without a source fails like command execution`() {
        val stack = ExpandingStack { _, _ -> listOf("a") }

        val error = assertFailsWith<McvmCommandException> { stack.expandFromVm("as @a", fixed = false) }

        assertEquals("no command source: as @a", error.message)
        assertEquals(emptyList(), stack.expandCalls)
        assertEquals(0, stack.size)
    }

    /** 展開を上書きしない文脈スタックは、対応していないことを示す失敗になり、何も積まない（要件 6.8, 2.9）。 */
    @Test
    fun `a stack without expansion support fails and stays unchanged`() {
        val stack = McvmSourceStack<String>({ _, _ -> 1 })
        stack.push("root")

        for (fixed in listOf(false, true)) {
            val error = assertFailsWith<McvmCommandException> { stack.expandFromVm("as @a", fixed) }
            assertEquals("command executor does not support source modifiers: as @a", error.message)
        }

        assertEquals(1, stack.size)
        assertEquals("root", stack.peek())
        assertFalse(stack.hasIterationAbove(0))
    }

    /** 展開の失敗では何も積まず、外側の反復の位置も変えない（要件 2.9）。 */
    @Test
    fun `a failed expansion leaves the outer iteration unchanged`() {
        val failure = McvmCommandException("No entity was found")
        val stack = ExpandingStack { _, modifiers -> if (modifiers == "bad") throw failure else listOf("a", "b") }
        stack.push("root")
        stack.expandFromVm("good", fixed = false)
        assertTrue(stack.advance())

        assertSame(failure, assertFailsWith<McvmCommandException> { stack.expandFromVm("bad", fixed = false) })

        assertEquals(2, stack.size)
        assertEquals("a", stack.peek())
        assertTrue(stack.advance())
        assertEquals("b", stack.peek())
    }

    /** 展開の途中で積まれた要素は、失敗したときに残らない（要件 2.9）。 */
    @Test
    fun `sources pushed by a failing expansion are removed`() {
        lateinit var stack: ExpandingStack
        stack = ExpandingStack { _, modifiers ->
            stack.push("leaked")
            if (modifiers == "outer") stack.expandFromVm("inner", fixed = false)
            if (modifiers == "outer") throw McvmCommandException("failed") else listOf("x")
        }
        stack.push("root")

        assertFailsWith<McvmCommandException> { stack.expandFromVm("outer", fixed = false) }

        assertEquals(1, stack.size)
        assertEquals("root", stack.pop())
    }

    /** 展開の途中で文脈が積まれても、最初の切り替えまでの文脈は展開の起点である（要件 1.5）。 */
    @Test
    fun `the origin is the source that was current when the expansion started`() {
        lateinit var stack: ExpandingStack
        stack = ExpandingStack { _, _ ->
            stack.push("pushed")
            listOf("a")
        }
        stack.push("root")

        stack.expandFromVm("m", fixed = false)

        assertEquals("root", stack.peek())
        assertTrue(stack.advance())
        assertEquals("a", stack.peek())
    }

    /** 展開の例外は、コマンドの実行と同じ規則で分類する。 */
    @Test
    fun `expansion failures are classified like command failures`() {
        var failure: Throwable = IOException("disk error")
        val stack = ExpandingStack { _, _ -> throw failure }
        stack.push("root")

        val wrapped = assertFailsWith<McvmCommandException> { stack.expandFromVm("m", fixed = false) }
        assertEquals("command failed: disk error: m", wrapped.message)
        assertSame(failure, wrapped.cause)

        for (passing in listOf(McvmInstructionLimitException(10), StackOverflowError("deep"))) {
            failure = passing
            assertSame(passing, assertFailsWith<Throwable> { stack.expandFromVm("m", fixed = false) })
        }
        assertEquals(1, stack.size)
    }

    // --- 取り除きと巻き戻し ---

    /** 反復要素は、残りの文脈の有無によらず取り除ける（要件 3.5）。 */
    @Test
    fun `popIteration removes the iteration even with sources left`() {
        val stack = splittingStack()
        stack.expandFromVm("a b", fixed = false)
        assertTrue(stack.advance())

        stack.popIteration()

        assertEquals(1, stack.size)
        assertEquals("root", stack.peek())
    }

    /** 一番上が反復でないときの切り替えと取り除きは、状態を変えずに失敗する。 */
    @Test
    fun `advance and popIteration reject a plain source without changing state`() {
        val stack = splittingStack()

        assertFailsWith<IllegalStateException> { stack.advance() }
        assertFailsWith<IllegalStateException> { stack.popIteration() }

        assertEquals(1, stack.size)
        assertEquals("root", stack.peek())
    }

    /** 反復要素の判定は、基準の深さより上にある一番上の要素だけを見る。 */
    @Test
    fun `hasIterationAbove looks only at the top element above the base`() {
        val empty = McvmSourceStack<String>({ _, _ -> 1 })
        assertFalse(empty.hasIterationAbove(0))

        val stack = splittingStack()
        assertFalse(stack.hasIterationAbove(0))
        stack.expandFromVm("a", fixed = false)
        assertTrue(stack.hasIterationAbove(0))
        assertTrue(stack.hasIterationAbove(1))
        assertFalse(stack.hasIterationAbove(2))
        stack.push("plain")
        assertFalse(stack.hasIterationAbove(0))
    }

    /** 巻き戻しは積んだ方法によらず取り除き、既に浅ければ何もしない。残った反復は続けられる。 */
    @Test
    fun `rewind removes every element above the depth`() {
        val stack = splittingStack()
        stack.expandFromVm("a b", fixed = false)
        assertTrue(stack.advance())
        stack.push("plain")
        stack.expandFromVm("c", fixed = false)
        stack.push("top")

        stack.rewind(10)
        stack.rewind(5)
        assertEquals(5, stack.size)
        assertEquals("top", stack.peek())

        stack.rewind(2)
        assertEquals(2, stack.size)
        assertEquals("a", stack.peek())
        assertTrue(stack.advance())
        assertEquals("b", stack.peek())

        stack.rewind(0)
        stack.rewind(0)
        assertEquals(0, stack.size)
        assertNull(stack.peek())
    }

    /** 反復要素だけの取り除きは、間にある通常の要素と、基準以下の反復要素を残す。 */
    @Test
    fun `dropIterations keeps plain sources and iterations below the base`() {
        val stack = splittingStack()
        stack.expandFromVm("outer1 outer2", fixed = false)
        assertTrue(stack.advance())
        stack.expandFromVm("x", fixed = false)
        stack.push("p1")
        stack.expandFromVm("y", fixed = false)
        stack.expandFromVm("z", fixed = false)
        stack.push("p2")

        stack.dropIterations(10)
        assertEquals(7, stack.size)
        stack.dropIterations(2)

        assertEquals(4, stack.size)
        assertEquals("p2", stack.pop())
        assertEquals("p1", stack.pop())
        assertTrue(stack.hasIterationAbove(1))
        assertTrue(stack.advance())
        assertEquals("outer2", stack.peek())
    }

    /** 取り除いた反復要素の文脈は、文脈スタックから参照されない。 */
    @Test
    fun `removed iterations are not retained`() {
        val removals = listOf<(McvmSourceStack<*>) -> Unit>(
            { it.popIteration() },
            { do { val switched = it.advance() } while (switched) },
            { it.rewind(1) },
            { it.dropIterations(1) },
        )
        for ((index, remove) in removals.withIndex()) {
            val stack = TrackedStack()
            stack.push(Any())
            stack.expandFromVm("m", fixed = false)
            assertTrue(stack.advance())
            remove(stack)

            assertEquals(1, stack.size)
            assertTrue(stack.expanded.all { it.isCollected() }, "取り除き方 $index の後も参照が残っている")
        }
    }

    /** 展開のたびに新しい文脈を作り、弱い参照だけを残す文脈スタック。 */
    private class TrackedStack : McvmSourceStack<Any>({ _, _ -> 1 }) {
        val expanded = mutableListOf<WeakReference<Any>>()

        override fun expandSource(source: Any, modifiers: String, fixed: Boolean): List<Any> =
            List(3) { Any().also { created -> expanded += WeakReference(created) } }
    }

    /** GC をうながし、参照先が回収されたら true を返す（最長で約 2 秒待つ）。 */
    private fun WeakReference<Any>.isCollected(): Boolean {
        repeat(100) {
            if (get() == null) return true
            System.gc()
            Thread.sleep(20)
        }
        return get() == null
    }

    // --- 既存の操作との関係 ---

    /** 一番上が反復要素なら pop は状態を変えずに拒否し、上に積まれた通常の要素は取り除ける（要件 6.4）。 */
    @Test
    fun `pop rejects an iteration on top without changing state`() {
        val stack = splittingStack()
        stack.expandFromVm("a b", fixed = false)
        assertTrue(stack.advance())

        val error = assertFailsWith<IllegalStateException> { stack.pop() }

        assertEquals("popSource called on a source iteration (use src_pop)", error.message)
        assertEquals(2, stack.size)
        assertEquals("a", stack.peek())
        stack.push("plain")
        assertEquals("plain", stack.pop())
        assertTrue(stack.advance())
        assertEquals("b", stack.peek())
    }

    /** 反復の途中の withSource は処理の間だけ文脈を変え、例外で終わっても反復の文脈に戻す（要件 6.5）。 */
    @Test
    fun `withSource during an iteration restores the iteration source`() {
        val stack = splittingStack()
        stack.expandFromVm("a b", fixed = false)
        assertTrue(stack.advance())

        stack.withSource("native") { stack.execute("inside") }
        stack.execute("outside")
        assertFailsWith<IllegalArgumentException> {
            stack.withSource("native") { throw IllegalArgumentException("boom") }
        }

        assertEquals(listOf("native:inside", "a:outside"), stack.commands)
        assertEquals("a", stack.peek())
        assertTrue(stack.advance())
        assertEquals("b", stack.peek())
    }

    /** withSource の処理が反復要素を残しても、処理の結果や例外を保ったまま、外側の反復の文脈に戻す（要件 6.5）。 */
    @Test
    fun `withSource removes iterations left by its block`() {
        val stack = splittingStack()
        stack.expandFromVm("a b", fixed = false)
        assertTrue(stack.advance())

        val result = stack.withSource("native") {
            stack.expandFromVm("x", fixed = false)
            stack.expandFromVm("y", fixed = false)
            "done"
        }
        assertEquals("done", result)
        assertEquals(2, stack.size)

        val boom = IllegalArgumentException("boom")
        val thrown = assertFailsWith<IllegalArgumentException> {
            stack.withSource("native") {
                stack.expandFromVm("x", fixed = false)
                throw boom
            }
        }
        assertSame(boom, thrown)
        assertEquals(2, stack.size)
        assertEquals("a", stack.peek())
        assertTrue(stack.advance())
        assertEquals("b", stack.peek())
    }

    /** 反復要素が無い間、withSource は今までどおり一番上の要素を 1 つだけ取り除く（要件 6.1）。 */
    @Test
    fun `withSource without iterations still pops exactly one source`() {
        val stack = splittingStack()

        stack.withSource("inner") { stack.push("unbalanced") }

        assertEquals(2, stack.size)
        assertEquals("inner", stack.peek())
    }
}
