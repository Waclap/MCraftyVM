// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.AllocationMeter
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.McvmObjectArray
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.memory.StringArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 確定後の実行時操作が確保を行わず、シグネチャの文字列を扱わないことの検証（要件 14.1, 14.2, 15.11）。
 *
 * 「確保 0」は vm-memory の確保量テストと同じく [AllocationMeter] の計測誤差を見込み、
 * [ITERATIONS] 回のループ全体で [TOLERANCE_BYTES] 以下とする
 * （1 回でもオブジェクトを確保すれば [ITERATIONS] × 16 バイト以上になるため区別できる）。
 *
 * 計測ループ内ではテスト自身が確保しないよう、結果は事前に作ったプリミティブ配列 [sink] と参照 [sinkRef] に書き、
 * 書き込む参照値はすべてループの外で作っておく。
 */
class ModelAllocationTest {
    private val vm = TestModel()

    /** 深さ 5 の継承の連鎖（`chain[0]` が最上位、`chain[5]` が最下位）。 */
    private val chain: Array<McvmClass> = buildChain()

    private val root = chain[0]
    private val leaf = chain[DEPTH]

    /** メンバー 8 個・インスタンスフィールド 8 個を持つクラス。 */
    private val holder = vm.createClass("Holder", memberSize = SLOTS, fieldSize = SLOTS)

    /** 最上位クラスにだけ宣言し、最下位から深さ 5 さかのぼって解決される関数。 */
    private val rootF = root.createNormalFun("f(I;L;T;^Level0;[I;[L;[T;[^Level0)I;L", varSize = 2)

    /** 最下位クラスで上書きする関数。 */
    private val leafG = leaf.createNormalFun("g()")
    private val rootG = root.createNormalFun("g()")

    /** 例外テーブルを持つ関数（項目 2 つ）。 */
    private val guarded = holder.createNormalFun("h()")

    /** 確定後の読み取りに使う解決済みの値。 */
    private val signatureF = vm.signature("f(I;L;T;^Level0;[I;[L;[T;[^Level0)I;L")
    private val signatureG = vm.signature("g()")

    private val sink = LongArray(1)
    private var sinkRef: Any? = null

    private fun buildChain(): Array<McvmClass> {
        val classes = ArrayList<McvmClass>()
        var parent: McvmClass? = null
        for (level in 0..DEPTH) {
            val created = vm.createClass("Level$level", parent)
            classes += created
            parent = created
        }
        return classes.toTypedArray()
    }

    /** 例外テーブルとプールを組み立ててから確定する。 */
    private fun confirmModel() {
        guarded.append(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        val outerStart = guarded.addAnchor(0)
        val outerEnd = guarded.addAnchor(12)
        val innerStart = guarded.addAnchor(4)
        val innerEnd = guarded.addAnchor(8)
        val handler = guarded.addAnchor(14)
        guarded.addExceptionHandler(innerStart, innerEnd, handler)
        guarded.addExceptionHandler(outerStart, outerEnd, handler)
        guarded.addSignaturePool("g()")
        guarded.addClassPool("^Level0")
        guarded.addStringPool("text")
        guarded.addLongPool(7L)
        vm.confirm()
    }

    // ---- フィールド・メンバーの 8 型の読み書き（要件 14.1） ----

    @Test
    fun `member reads and writes of all eight types do not allocate`() {
        confirmModel()
        val text = "text"
        val obj: McvmObject = root.newInstance()
        val ints = IntArray(1)
        val longs = LongArray(1)
        val strings: StringArray = arrayOfNulls(1)
        val objects: McvmObjectArray = arrayOfNulls(1)
        val clazz = holder
        val out = sink

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            val n = out[0]
            clazz[0] = n.toInt()
            clazz[1] = n
            clazz[2] = text
            clazz[3] = obj
            clazz[4] = ints
            clazz[5] = longs
            clazz[6] = strings
            clazz[7] = objects
            var acc = clazz.getInt(0).toLong() + clazz.getLong(1)
            acc += refBits(clazz.getString(2), clazz.getObject(3), clazz.getIntArray(4), clazz.getLongArray(5))
            acc += refBits(clazz.getStringArray(6), clazz.getObjectArray(7), null, null)
            out[0] = acc - n - 2
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "member read/write should not allocate, but measured $bytes bytes")
        assertSame(text, holder.getString(2))
        assertSame(objects, holder.getObjectArray(7))
    }

    @Test
    fun `instance field reads and writes of all eight types do not allocate`() {
        confirmModel()
        val text = "text"
        val target: McvmObject = holder.newInstance()
        val obj: McvmObject = root.newInstance()
        val ints = IntArray(1)
        val longs = LongArray(1)
        val strings: StringArray = arrayOfNulls(1)
        val objects: McvmObjectArray = arrayOfNulls(1)
        val out = sink

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            val n = out[0]
            target[0] = n.toInt()
            target[1] = n
            target[2] = text
            target[3] = obj
            target[4] = ints
            target[5] = longs
            target[6] = strings
            target[7] = objects
            var acc = target.getInt(0).toLong() + target.getLong(1)
            acc += refBits(target.getString(2), target.getObject(3), target.getIntArray(4), target.getLongArray(5))
            acc += refBits(target.getStringArray(6), target.getObjectArray(7), null, null)
            out[0] = acc - n - 2
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "field read/write should not allocate, but measured $bytes bytes")
        assertSame(text, target.getString(2))
        assertSame(objects, target.getObjectArray(7))
    }

    // ---- 継承判定・呼び出し先の解決（要件 14.1, 14.2） ----

    @Test
    fun `inheritance checks do not allocate`() {
        confirmModel()
        val top = root
        val bottom = leaf
        val other = holder
        val instance: McvmObject = leaf.newInstance()
        val out = sink

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            var acc = 0L
            if (bottom isChildOf top) acc++
            if (top isChildOf bottom) acc += 2
            if (other isChildOf top) acc += 4
            if (instance isinst top) acc += 8
            instance.checkCast(top)
            out[0] += acc
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "isChildOf/isinst/checkCast should not allocate, but measured $bytes bytes")
        assertTrue(leaf isChildOf root)
    }

    @Test
    fun `static and virtual resolution at depth five do not allocate`() {
        confirmModel()
        val model = vm
        val bottom = leaf
        val receiver: McvmObject = leaf.newInstance()
        val f = signatureF
        val g = signatureG

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            sinkRef = bottom.resolveStatic(f)
            sinkRef = model.resolveVirtual(receiver, f)
            sinkRef = bottom.resolveStatic(g)
            sinkRef = model.resolveVirtual(receiver, g)
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "resolveStatic/resolveVirtual should not allocate, but measured $bytes bytes")
        assertEquals(DEPTH, leaf.depth)
        assertSame(rootF, leaf.resolveStatic(signatureF))
        assertSame(rootF, vm.resolveVirtual(leaf.newInstance(), signatureF))
        assertSame(leafG, vm.resolveVirtual(leaf.newInstance(), signatureG))
        assertSame(rootG, root.resolveStatic(signatureG))
    }

    // ---- 例外テーブル・プール・型別個数・初期化状態（要件 14.1, 15.11） ----

    @Test
    fun `handler lookup and pool reads do not allocate`() {
        confirmModel()
        val image = guarded
        val out = sink

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            var acc = image.findHandler(0).toLong()
            acc += image.findHandler(5)
            acc += image.findHandler(12)
            acc += image.longPool[0]
            acc += image.signaturePool[0].id
            acc += image.classPool[0].depth
            acc += image.stringPool[0].length
            acc += image.anchors.size + image.exceptionTable.size + image.code.size
            out[0] += acc
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "findHandler and pool reads should not allocate, but measured $bytes bytes")
        assertEquals(14, guarded.findHandler(5))
        assertEquals(14, guarded.findHandler(0))
        assertEquals(-1, guarded.findHandler(12))
    }

    @Test
    fun `typed argument and return counts do not allocate`() {
        confirmModel()
        val f = signatureF
        val types = StackType.entries.toTypedArray()
        val out = sink

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            var acc = 0L
            var i = 0
            while (i < types.size) {
                acc += f.argCount(types[i]) * 31 + f.returnCount(types[i])
                i++
            }
            acc += f.objectArgCount
            out[0] += acc
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "argCount/returnCount should not allocate, but measured $bytes bytes")
        assertEquals(1, signatureF.argCount(StackType.OBJECT_ARRAY))
        assertEquals(1, signatureF.returnCount(StackType.LONG))
    }

    @Test
    fun `reading the initialization state does not allocate`() {
        confirmModel()
        val classes = arrayOf(root, leaf, holder)
        val out = sink

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            var acc = 0L
            var i = 0
            while (i < classes.size) {
                acc += classes[i].initState.ordinal
                i++
            }
            out[0] += acc
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "initState reads should not allocate, but measured $bytes bytes")
        assertEquals(ClassInitState.NOT_INITIALIZED, holder.initState)
    }

    // ---- 文字列操作なし（要件 14.2） ----

    @Test
    fun `runtime operations never grow the signature intern table`() {
        confirmModel()
        val before = vm.signatureTable.size
        val target = holder.newInstance()
        val receiver = leaf.newInstance()

        repeat(1_000) {
            target[0] = it
            holder[1] = it.toLong()
            sink[0] += target.getInt(0) + holder.getLong(1)
            sinkRef = leaf.resolveStatic(signatureF)
            sinkRef = vm.resolveVirtual(receiver, signatureG)
            sink[0] += guarded.findHandler(it % 16).toLong()
            sink[0] += signatureF.argCount(StackType.INT).toLong()
            sink[0] += if (receiver isinst root) 1 else 0
            sinkRef = leaf.initState
            sinkRef = guarded.signaturePool[0]
        }

        assertEquals(before, vm.signatureTable.size)
    }

    /** 参照の読み出し結果を、確保なしで計測ループの結果に混ぜる（JIT に読み出しを消されないようにする）。 */
    private fun refBits(a: Any?, b: Any?, c: Any?, d: Any?): Long =
        (if (a != null) 1L else 0L) + (if (b != null) 1L else 0L) + (if (c != null) 1L else 0L) + (if (d != null) 1L else 0L)

    private companion object {
        const val ITERATIONS = 100_000
        const val TOLERANCE_BYTES = 4_096L
        const val DEPTH = 5
        const val SLOTS = 8
    }
}
