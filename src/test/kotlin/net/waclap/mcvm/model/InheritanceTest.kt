// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 祖先表による継承判定・インスタンス判定・キャスト検査と実行時の異常の例外を確かめる（要件 3.1–3.5, 13.3）。
 */
class InheritanceTest {
    private val vm = TestModel()
    private val root = vm.createClass("Root")
    private val parent = vm.createClass("Parent", root)
    private val child = vm.createClass("Child", parent)
    private val sibling = vm.createClass("Sibling", parent)
    private val unrelated = vm.createClass("Unrelated")

    @Test
    fun `a class is a child of itself`() {
        assertTrue(root isChildOf root)
        assertTrue(child isChildOf child)
    }

    @Test
    fun `a class is a child of its parent and grandparent`() {
        assertTrue(child isChildOf parent)
        assertTrue(child isChildOf root)
        assertTrue(parent isChildOf root)
    }

    @Test
    fun `ancestors are not children of their descendants`() {
        assertFalse(parent isChildOf child)
        assertFalse(root isChildOf child)
        assertFalse(root isChildOf parent)
    }

    @Test
    fun `siblings are not children of each other`() {
        assertFalse(child isChildOf sibling)
        assertFalse(sibling isChildOf child)
        assertTrue(sibling isChildOf parent)
    }

    @Test
    fun `unrelated classes are not children of each other`() {
        assertFalse(child isChildOf unrelated)
        assertFalse(unrelated isChildOf root)
        assertFalse(root isChildOf unrelated)
    }

    @Test
    fun `same name in another vm is not an ancestor`() {
        val otherRoot = TestModel().createClass("Root")
        assertFalse(child isChildOf otherRoot)
        assertFalse(otherRoot isChildOf root)
    }

    @Test
    fun `depth 1 and depth 50 are judged by the same ancestor table lookup`() {
        for (depth in listOf(1, 50)) {
            val model = TestModel()
            val chain = buildChain(model, "A", depth)
            val other = buildChain(model, "B", depth)
            val deepest = chain.last()
            assertEquals(depth, deepest.depth)
            for ((level, ancestor) in chain.withIndex()) {
                assertEquals(level, ancestor.depth)
                assertTrue(deepest isChildOf ancestor, "depth=$depth level=$level")
                assertEquals(level == depth, ancestor isChildOf deepest, "depth=$depth level=$level")
            }
            // 同じ深さの別の系統: 祖先表の該当位置が別のクラスなので偽
            for (level in 0..depth) {
                assertFalse(deepest isChildOf other[level], "depth=$depth level=$level")
                assertFalse(other.last() isChildOf chain[level], "depth=$depth level=$level")
            }
        }
    }

    @Test
    fun `isinst is true for the runtime class and its ancestors`() {
        val instance = child.newInstance()
        assertTrue(instance isinst child)
        assertTrue(instance isinst parent)
        assertTrue(instance isinst root)
    }

    @Test
    fun `isinst is false for descendants, siblings and unrelated classes`() {
        val instance = parent.newInstance()
        assertFalse(instance isinst child)
        assertFalse(instance isinst sibling)
        assertFalse(instance isinst unrelated)
        assertFalse(child.newInstance() isinst sibling)
    }

    @Test
    fun `checkCast succeeds for the runtime class and its ancestors without changing the object`() {
        val instance = child.newInstance()
        instance.checkCast(child)
        instance.checkCast(parent)
        instance.checkCast(root)
        assertSame(child, instance.mcvmClass)
    }

    @Test
    fun `checkCast failure reports the runtime class and the target`() {
        val instance = parent.newInstance()
        for (target in listOf(child, sibling, unrelated)) {
            val e = assertFailsWith<McvmModelException> { instance.checkCast(target) }
            assertEquals(ModelFault.CLASS_CAST, e.fault)
            assertSame(parent, e.mcvmClass)
            assertSame(target, e.target)
            assertNull(e.signature)
            assertEquals(-1, e.index)
        }
        assertSame(parent, instance.mcvmClass)
    }

    @Test
    fun `model exception holds class, signature, index and target without a stack trace`() {
        val signature = vm.signature("run()")
        val error = McvmModelException(ModelFault.CLASS_CAST, child, signature, 3, target = sibling)
        assertEquals(ModelFault.CLASS_CAST, error.fault)
        assertSame(child, error.mcvmClass)
        assertSame(signature, error.signature)
        assertEquals(3, error.index)
        assertSame(sibling, error.target)
        assertEquals(0, error.stackTrace.size)
        val message = error.message ?: ""
        assertTrue("CLASS_CAST" in message)
        assertTrue("Child" in message)
        assertTrue("Sibling" in message)
        assertTrue("run()" in message)
        assertTrue("3" in message)
    }

    @Test
    fun `model exception without related values defaults target to null`() {
        val error = McvmModelException(ModelFault.FOREIGN_OBJECT, null, null, -1)
        assertNull(error.mcvmClass)
        assertNull(error.signature)
        assertNull(error.target)
        assertEquals(-1, error.index)
        assertEquals(0, error.stackTrace.size)
        assertFalse((error as Throwable) is McvmDefinitionException)
        assertTrue((error as Throwable) is RuntimeException)
    }

    private fun buildChain(model: TestModel, prefix: String, depth: Int): List<McvmClass> {
        val chain = ArrayList<McvmClass>()
        var current = model.createClass("${prefix}0")
        chain += current
        for (level in 1..depth) {
            current = model.createClass("$prefix$level", current)
            chain += current
        }
        return chain
    }
}
