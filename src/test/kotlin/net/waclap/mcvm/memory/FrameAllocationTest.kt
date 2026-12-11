// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import java.lang.reflect.Field
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * フレーム生成と呼び出しまわりの操作のメモリ量の検証（要件 7.1, 7.2, 7.3）。
 *
 * 「確保 0」は [AllocationMeter] の計測誤差を見込み、[ITERATIONS] 回のループ全体で [TOLERANCE_BYTES] 以下とする
 * （1 回でもオブジェクトを確保すれば [ITERATIONS] × 16 バイト以上になるため区別できる）。
 */
class FrameAllocationTest {
    /** 各領域を 1 つずつ使う関数定義。 */
    private object UnitLayout : FrameLayout {
        override val varListSize = 1
        override val longHolderSize = 1
        override val stringHolderSize = 1
        override val objectHolderSize = 1
        override val intArrayHolderSize = 1
        override val longArrayHolderSize = 1
        override val stringArrayHolderSize = 1
        override val objectArrayHolderSize = 1
    }

    /** 領域を使わない関数定義。 */
    private object EmptyLayout : FrameLayout {
        override val varListSize = 0
        override val longHolderSize = 0
        override val stringHolderSize = 0
        override val objectHolderSize = 0
        override val intArrayHolderSize = 0
        override val longArrayHolderSize = 0
        override val stringArrayHolderSize = 0
        override val objectArrayHolderSize = 0
    }

    private class Obj : McvmObject()

    /** 計測ループの結果を捨てずに残し、JIT に呼び出しを消されないようにする。 */
    private var sinkRef: Any? = null

    /** 作成時に確保される全領域（スタック 8 種・変数リスト・ホルダー 7 種・記録領域・タグ領域）。 */
    private fun McvmMemory.regions(): List<Any> = listOf(
        varList, longHolders, stringHolders, objectHolders,
        intArrayHolders, longArrayHolders, stringArrayHolders, objectArrayHolders,
        intStack, longStack, stringStack, objectStack,
        intArrayStack, longArrayStack, stringArrayStack, objectArrayStack,
        markTops, markTags,
    )

    // ---- 生成 1 回あたりの確保量（7.1） ----

    @Test
    fun `nested frame creation allocates at most 100 bytes per frame`() {
        // ウォームアップ分も含めてすべて入れ子で保持するので、その深さと領域が収まる設定にする
        val depth = WARMUP + ITERATIONS
        val memory = McvmMemory(
            McvmConfig(
                varListSize = depth,
                longHolderSize = depth,
                stringHolderSize = depth,
                objectHolderSize = depth,
                intArrayHolderSize = depth,
                longArrayHolderSize = depth,
                stringArrayHolderSize = depth,
                objectArrayHolderSize = depth,
                maxFrameDepth = depth,
            ),
        )

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS, WARMUP) {
            sinkRef = memory.createFrame(UnitLayout)
        }

        // 破棄せずに積み重なっている（入れ子で保持した生成を測った）こと
        assertEquals(depth, memory.frameDepth)
        val perFrame = bytes.toDouble() / ITERATIONS
        assertTrue(
            bytes <= ITERATIONS.toLong() * MAX_FRAME_BYTES,
            "allocated $bytes bytes for $ITERATIONS nested frames ($perFrame bytes per frame)",
        )
    }

    // ---- 生成・破棄の往復で領域を再確保しない（7.2） ----

    @Test
    fun `create and destroy round trips never reallocate regions`() {
        val memory = McvmMemory()
        val before = memory.regions()
        memory.createFrame(UnitLayout)

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            // 3 段の入れ子を作って戻る（フレーム 3 個分の確保だけが許される）
            memory.createFrame(UnitLayout)
            memory.createFrame(UnitLayout)
            memory.createFrame(EmptyLayout)
            memory.destroyFrame()
            memory.destroyFrame()
            memory.destroyFrame()
        }

        assertTrue(
            bytes <= ITERATIONS.toLong() * 3 * MAX_FRAME_BYTES,
            "allocated $bytes bytes for $ITERATIONS round trips of 3 frames",
        )
        memory.destroyFrame()
        assertEquals(0, memory.frameDepth)
        before.zip(memory.regions()).forEachIndexed { i, (old, now) -> assertSame(old, now, "region #$i") }
    }

    // ---- フレームの構造（7.1 の構造的保証） ----

    @Test
    fun `frame has at most ten int fields and two reference fields and no array fields`() {
        val fields: List<Field> = Frame::class.java.declaredFields
            .filterNot { Modifier.isStatic(it.modifiers) || it.isSynthetic }
        val description = fields.joinToString { "${it.type.simpleName} ${it.name}" }

        val arrays = fields.filter { it.type.isArray }
        assertTrue(arrays.isEmpty(), "Frame must not have array fields: $arrays")

        val ints = fields.filter { it.type == Int::class.javaPrimitiveType }
        val references = fields.filterNot { it.type.isPrimitive }
        val otherPrimitives = fields.filter { it.type.isPrimitive && it.type != Int::class.javaPrimitiveType }

        assertTrue(otherPrimitives.isEmpty(), "Frame must not have non-Int primitive fields: $description")
        assertTrue(ints.size <= MAX_INT_FIELDS, "Frame has ${ints.size} Int fields: $description")
        assertTrue(references.size <= MAX_REFERENCE_FIELDS, "Frame has ${references.size} reference fields: $description")
        // タグは McvmMemory の共有タグ領域に置かれ、フレームの形を変えない（8.8 の追加後も 7.1 を保つ）
        assertTrue(
            references.none { Collection::class.java.isAssignableFrom(it.type) || Map::class.java.isAssignableFrom(it.type) },
            "Frame must not have collection fields: $description",
        )
    }

    // ---- 呼び出しまわりの操作は確保しない（7.3） ----

    @Test
    fun `peek and insert at depth do not allocate`() {
        val memory = McvmMemory()
        val a = Obj()
        val b = Obj()
        val c = Obj()
        memory.pushObject(a)
        memory.pushObject(b)

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            // 呼び出し時に戻り先を引数の下へ差し込み、深い位置を参照してから元に戻す
            memory.insertObject(2, c)
            memory.insertObject(1, null)
            sinkRef = memory.peekObject(3)
            sinkRef = memory.peekObject(1)
            sinkRef = memory.peekObject(0)
            memory.popObject()
            memory.popObject()
            memory.popObject()
            memory.popObject()
            memory.pushObject(a)
            memory.pushObject(b)
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "peekObject(depth)/insertObject should not allocate, but measured $bytes bytes")
        assertEquals(2, memory.stackDepth(StackType.OBJECT))
        assertSame(b, memory.peekObject(0))
        assertSame(a, memory.peekObject(1))
    }

    @Test
    fun `try style mark find restore release round trips do not allocate`() {
        val memory = McvmMemory()
        val thrown = Obj()
        memory.createFrame(UnitLayout)
        memory.pushInt(10)

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            // try の入口: タグ付きで記録する
            memory.markStacks(TRY_TAG)
            memory.pushInt(1)
            memory.pushLong(2L)
            memory.pushString("partial")
            memory.pushObject(thrown)
            // 例外発生: タグで記録を引き、記録時のスタックに戻して例外オブジェクトを積む
            val mark = memory.findStackMark(TRY_TAG)
            memory.restoreStacks(mark)
            memory.pushObject(thrown)
            // catch の入口で記録を解放し、例外オブジェクトを受け取る
            memory.releaseStacks(mark)
            sinkRef = memory.popObject()
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "try-style mark round trips should not allocate, but measured $bytes bytes")
        assertEquals(0, memory.markCount)
        assertEquals(1, memory.stackDepth(StackType.INT))
        assertEquals(10, memory.peekInt())
        assertEquals(0, memory.stackDepth(StackType.LONG))
        assertEquals(0, memory.stackDepth(StackType.STRING))
        assertEquals(0, memory.stackDepth(StackType.OBJECT))
    }

    private companion object {
        const val ITERATIONS = 100_000
        const val WARMUP = 20_000
        const val MAX_FRAME_BYTES = 100L
        const val TOLERANCE_BYTES = 4_096L
        const val MAX_INT_FIELDS = 10
        const val MAX_REFERENCE_FIELDS = 2
        const val TRY_TAG = 3
    }
}
