// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.AllocationMeter

/** [VmSourceStack] の VM への設置（要件 6.7）と、以後のテストが使う [FakeVmSourceStack] の規則のテスト。 */
class VmSourceStackTest {

    private val vm = Mcvm.create()
    private val executor = RecordingCommandExecutor(1)
    private val route = VmCommandRoute { _, _ -> 2 }
    private val sources = FakeVmSourceStack()

    // --- 設置・省略・解除 ---

    @Test
    fun `no source stack is set on a new vm or by a public executor`() {
        assertNull(vm.sourceStack)
        vm.commandExecutor = executor
        assertNull(vm.sourceStack)
    }

    @Test
    fun `installing with a source stack sets the executor the route and the source stack`() {
        vm.installCommandExecutor(executor, route, sources)
        assertSame(executor, vm.commandExecutor)
        assertSame(route, vm.commandFromVm)
        assertSame(sources, vm.sourceStack)
        assertTrue(sources.calls.isEmpty(), "設置だけでは source スタックを操作しない")
    }

    @Test
    fun `the source stack can be omitted and omitting it releases the previous one`() {
        vm.installCommandExecutor(executor, route, sources)
        vm.installCommandExecutor(executor, route)
        assertSame(route, vm.commandFromVm)
        assertNull(vm.sourceStack)
    }

    @Test
    fun `setting the public executor again releases the source stack`() {
        vm.installCommandExecutor(executor, route, sources)
        vm.commandExecutor = executor
        assertSame(executor, vm.commandExecutor)
        assertNull(vm.commandFromVm)
        assertNull(vm.sourceStack)

        vm.installCommandExecutor(executor, route, sources)
        vm.commandExecutor = null
        assertNull(vm.sourceStack)
    }

    // --- 偽の実装の規則 ---

    @Test
    fun `fake iterates the expansion from the origin source and then removes the element`() {
        sources.push("server")
        sources.expansions["as @a"] = listOf("alice", "bob")
        sources.expand("as @a", fixed = true)
        assertEquals(2, sources.depth)
        assertEquals("server", sources.currentSource)
        assertTrue(sources.advance())
        assertEquals("alice", sources.currentSource)
        assertTrue(sources.advance())
        assertEquals("bob", sources.currentSource)
        assertFalse(sources.advance())
        assertEquals(1, sources.depth)
        assertEquals("server", sources.currentSource)
        assertEquals(listOf("expand(as @a, fixed=true)", "advance", "advance", "advance"), sources.calls)
    }

    @Test
    fun `fake keeps the outer position while an inner iteration runs`() {
        sources.push("server")
        sources.expansions["outer"] = listOf("a", "b")
        sources.expansions["empty"] = emptyList()
        sources.expand("outer", fixed = false)
        sources.advance()
        sources.expand("empty", fixed = false)
        assertEquals("a", sources.currentSource)
        assertFalse(sources.advance())
        assertEquals("a", sources.currentSource)
        assertTrue(sources.advance())
        assertEquals("b", sources.currentSource)
    }

    @Test
    fun `fake expansion failures push nothing`() {
        assertFailsWith<McvmCommandException> { sources.expand("as @a", fixed = false) }
        assertEquals(0, sources.depth)

        sources.push("server")
        assertFailsWith<McvmCommandException> { sources.expand("unknown", fixed = false) }
        sources.expansions["as @a"] = listOf("alice")
        val failure = McvmCommandException("bad modifiers")
        sources.expandFailure = failure
        assertSame(failure, assertFailsWith<McvmCommandException> { sources.expand("as @a", fixed = false) })
        assertEquals(1, sources.depth)
        assertFalse(sources.hasIterationAbove(0))
    }

    @Test
    fun `fake finds only a top iteration above the base`() {
        assertFalse(sources.hasIterationAbove(0))
        sources.push("server")
        assertFalse(sources.hasIterationAbove(0))
        pushIteration()
        assertTrue(sources.hasIterationAbove(0))
        assertTrue(sources.hasIterationAbove(1))
        assertFalse(sources.hasIterationAbove(2))
        sources.push("plain")
        assertFalse(sources.hasIterationAbove(0))
    }

    @Test
    fun `fake rejects advance and popIteration on a plain element without changing it`() {
        sources.push("server")
        assertFailsWith<IllegalStateException> { sources.advance() }
        assertFailsWith<IllegalStateException> { sources.popIteration() }
        assertEquals(1, sources.depth)
        pushIteration()
        sources.popIteration()
        assertEquals(1, sources.depth)
    }

    @Test
    fun `fake rewind removes every element above the depth and ignores a deeper depth`() {
        sources.push("server")
        pushIteration()
        sources.push("plain")
        sources.rewind(4)
        assertEquals(3, sources.depth)
        sources.rewind(1)
        assertEquals(1, sources.depth)
        assertEquals("server", sources.currentSource)
    }

    @Test
    fun `fake dropIterations keeps plain elements and everything up to the base`() {
        sources.push("server")
        pushIteration()
        pushIteration()
        sources.push("plain")
        pushIteration()
        sources.dropIterations(2)
        assertEquals(3, sources.depth)
        assertEquals("plain", sources.currentSource)
        sources.rewind(2)
        assertTrue(sources.hasIterationAbove(1), "基準以下の反復要素は残る")
        sources.dropIterations(5)
        assertEquals(2, sources.depth)
    }

    @Test
    fun `fake advance does not allocate or record while recording is stopped`() {
        sources.push("server")
        sources.expansions["many"] = List(WARMUP + ITERATIONS) { "s" }
        sources.expand("many", fixed = true)
        sources.calls.clear()
        sources.recording = false
        val bytes = AllocationMeter.allocatedBytes(ITERATIONS, WARMUP) { sources.advance() }
        assertTrue(bytes <= ZERO_TOLERANCE, "allocated $bytes bytes")
        assertTrue(sources.calls.isEmpty())
        assertEquals(2, sources.depth)
        assertFalse(sources.advance())
    }

    /** source が 1 つの反復要素を積む。 */
    private fun pushIteration() {
        sources.expansions["one"] = listOf("x")
        sources.expand("one", fixed = false)
    }

    private companion object {
        const val WARMUP = 20_000
        const val ITERATIONS = 100_000

        /** 計測そのもののぶれの許容値（バイト）。 */
        const val ZERO_TOLERANCE = 1_024L
    }
}
