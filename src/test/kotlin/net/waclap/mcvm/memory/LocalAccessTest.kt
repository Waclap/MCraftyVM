// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LocalAccessTest {
    /** テスト用の関数定義。 */
    private data class Layout(
        override val varListSize: Int = 0,
        override val longHolderSize: Int = 0,
        override val stringHolderSize: Int = 0,
        override val objectHolderSize: Int = 0,
        override val intArrayHolderSize: Int = 0,
        override val longArrayHolderSize: Int = 0,
        override val stringArrayHolderSize: Int = 0,
        override val objectArrayHolderSize: Int = 0,
    ) : FrameLayout

    private class Obj : McvmObject()

    /** 各領域で異なるサイズを持つ関数定義（[k] で値をずらす）。 */
    private fun layoutOf(k: Int) = Layout(1 + k, 2 + k, 3 + k, 4 + k, 5 + k, 6 + k, 7 + k, 8 + k)

    private val noFrameAccesses: List<Pair<String, (McvmMemory) -> Unit>> = listOf(
        "vars get" to { m -> m.vars[0] },
        "vars set" to { m -> m.vars[0] = 1 },
        "longHolder get" to { m -> m.longHolder[0] },
        "longHolder set" to { m -> m.longHolder[0] = 1L },
        "stringHolder get" to { m -> m.stringHolder[0] },
        "stringHolder set" to { m -> m.stringHolder[0] = "a" },
        "objectHolder get" to { m -> m.objectHolder[0] },
        "objectHolder set" to { m -> m.objectHolder[0] = Obj() },
        "intArrayHolder get" to { m -> m.intArrayHolder[0] },
        "intArrayHolder set" to { m -> m.intArrayHolder[0] = IntArray(1) },
        "longArrayHolder get" to { m -> m.longArrayHolder[0] },
        "longArrayHolder set" to { m -> m.longArrayHolder[0] = LongArray(1) },
        "stringArrayHolder get" to { m -> m.stringArrayHolder[0] },
        "stringArrayHolder set" to { m -> m.stringArrayHolder[0] = arrayOfNulls(1) },
        "objectArrayHolder get" to { m -> m.objectArrayHolder[0] },
        "objectArrayHolder set" to { m -> m.objectArrayHolder[0] = arrayOfNulls(1) },
    )

    // ---- ベース + n への読み書き（5.1, 5.2, 6.2） ----

    @Test
    fun `accessors read and write base plus index of every area in the first frame`() {
        val memory = McvmMemory()
        memory.createFrame(layoutOf(0))
        val obj = Obj()
        val ia = IntArray(1)
        val la = LongArray(1)
        val sa: StringArray = arrayOfNulls(1)
        val oa: McvmObjectArray = arrayOfNulls(1)

        memory.vars[0] = 42
        memory.longHolder[1] = 1L shl 40
        memory.stringHolder[2] = "s"
        memory.objectHolder[3] = obj
        memory.intArrayHolder[4] = ia
        memory.longArrayHolder[5] = la
        memory.stringArrayHolder[6] = sa
        memory.objectArrayHolder[7] = oa

        assertEquals(42, memory.vars[0])
        assertEquals(1L shl 40, memory.longHolder[1])
        assertEquals("s", memory.stringHolder[2])
        assertSame(obj, memory.objectHolder[3])
        assertSame(ia, memory.intArrayHolder[4])
        assertSame(la, memory.longArrayHolder[5])
        assertSame(sa, memory.stringArrayHolder[6])
        assertSame(oa, memory.objectArrayHolder[7])

        // 最初のフレームのベースは 0 なので実体の同じ位置に入る
        assertEquals(42, memory.varList[0])
        assertEquals(1L shl 40, memory.longHolders[1])
        assertEquals("s", memory.stringHolders[2])
        assertSame(obj, memory.objectHolders[3])
        assertSame(ia, memory.intArrayHolders[4])
        assertSame(la, memory.longArrayHolders[5])
        assertSame(sa, memory.stringArrayHolders[6])
        assertSame(oa, memory.objectArrayHolders[7])
    }

    @Test
    fun `accessors in a nested frame address base plus index`() {
        val memory = McvmMemory()
        val first = memory.createFrame(layoutOf(0))
        memory.createFrame(layoutOf(10))
        val obj = Obj()
        val ia = IntArray(1)
        val la = LongArray(1)
        val sa: StringArray = arrayOfNulls(1)
        val oa: McvmObjectArray = arrayOfNulls(1)

        memory.vars[0] = 7
        memory.longHolder[0] = 8L
        memory.stringHolder[0] = "nested"
        memory.objectHolder[0] = obj
        memory.intArrayHolder[0] = ia
        memory.longArrayHolder[0] = la
        memory.stringArrayHolder[0] = sa
        memory.objectArrayHolder[0] = oa

        // 2 番目のフレームのベース = 最初のフレームのサイズ
        assertEquals(7, memory.varList[first.varListSize])
        assertEquals(8L, memory.longHolders[first.longHolderSize])
        assertEquals("nested", memory.stringHolders[first.stringHolderSize])
        assertSame(obj, memory.objectHolders[first.objectHolderSize])
        assertSame(ia, memory.intArrayHolders[first.intArrayHolderSize])
        assertSame(la, memory.longArrayHolders[first.longArrayHolderSize])
        assertSame(sa, memory.stringArrayHolders[first.stringArrayHolderSize])
        assertSame(oa, memory.objectArrayHolders[first.objectArrayHolderSize])
    }

    @Test
    fun `nested frames keep their values separate and caller values survive the callee`() {
        val memory = McvmMemory()
        memory.createFrame(layoutOf(0))
        val callerObj = Obj()
        memory.vars[0] = 1
        memory.longHolder[0] = 2L
        memory.stringHolder[0] = "caller"
        memory.objectHolder[0] = callerObj

        memory.createFrame(layoutOf(0))
        // 呼び出し先の 0 番は呼び出し元とは別の位置
        assertNull(memory.stringHolder[0])
        assertNull(memory.objectHolder[0])
        memory.vars[0] = 100
        memory.longHolder[0] = 200L
        memory.stringHolder[0] = "callee"
        memory.objectHolder[0] = Obj()
        assertEquals(100, memory.vars[0])
        assertEquals(200L, memory.longHolder[0])
        assertEquals("callee", memory.stringHolder[0])

        memory.destroyFrame()

        assertEquals(1, memory.vars[0])
        assertEquals(2L, memory.longHolder[0])
        assertEquals("caller", memory.stringHolder[0])
        assertSame(callerObj, memory.objectHolder[0])
    }

    @Test
    fun `reference holders of a destroyed frame read as null in the next frame`() {
        val memory = McvmMemory()
        memory.createFrame(layoutOf(0))
        val layout = layoutOf(2)
        memory.createFrame(layout)
        memory.stringHolder[1] = "x"
        memory.objectHolder[1] = Obj()
        memory.intArrayHolder[1] = IntArray(1)
        memory.longArrayHolder[1] = LongArray(1)
        memory.stringArrayHolder[1] = arrayOfNulls(1)
        memory.objectArrayHolder[1] = arrayOfNulls(1)
        memory.destroyFrame()

        memory.createFrame(layout)

        assertNull(memory.stringHolder[1])
        assertNull(memory.objectHolder[1])
        assertNull(memory.intArrayHolder[1])
        assertNull(memory.longArrayHolder[1])
        assertNull(memory.stringArrayHolder[1])
        assertNull(memory.objectArrayHolder[1])
    }

    // ---- 参照型ホルダーの null（5.5） ----

    @Test
    fun `reference holders store and read null`() {
        val memory = McvmMemory()
        memory.createFrame(layoutOf(0))
        memory.stringHolder[0] = "a"
        memory.objectHolder[0] = Obj()
        memory.intArrayHolder[0] = IntArray(1)
        memory.longArrayHolder[0] = LongArray(1)
        memory.stringArrayHolder[0] = arrayOfNulls(1)
        memory.objectArrayHolder[0] = arrayOfNulls(1)

        memory.stringHolder[0] = null
        memory.objectHolder[0] = null
        memory.intArrayHolder[0] = null
        memory.longArrayHolder[0] = null
        memory.stringArrayHolder[0] = null
        memory.objectArrayHolder[0] = null

        assertNull(memory.stringHolder[0])
        assertNull(memory.objectHolder[0])
        assertNull(memory.intArrayHolder[0])
        assertNull(memory.longArrayHolder[0])
        assertNull(memory.stringArrayHolder[0])
        assertNull(memory.objectArrayHolder[0])
    }

    // ---- 範囲外（5.3） ----

    /** 各領域について (種別, 現在フレームのサイズ, index で読む, index に書く) を返す。 */
    private fun areas(memory: McvmMemory): List<Area> {
        val frame = memory.currentFrame ?: error("frame required")
        return listOf(
            Area(StackType.INT, frame.varListSize, { memory.vars[it] }, { memory.vars[it] = 9 }),
            Area(StackType.LONG, frame.longHolderSize, { memory.longHolder[it] }, { memory.longHolder[it] = 9L }),
            Area(StackType.STRING, frame.stringHolderSize, { memory.stringHolder[it] }, { memory.stringHolder[it] = "z" }),
            Area(StackType.OBJECT, frame.objectHolderSize, { memory.objectHolder[it] }, { memory.objectHolder[it] = Obj() }),
            Area(StackType.INT_ARRAY, frame.intArrayHolderSize, { memory.intArrayHolder[it] }, { memory.intArrayHolder[it] = IntArray(1) }),
            Area(StackType.LONG_ARRAY, frame.longArrayHolderSize, { memory.longArrayHolder[it] }, { memory.longArrayHolder[it] = LongArray(1) }),
            Area(StackType.STRING_ARRAY, frame.stringArrayHolderSize, { memory.stringArrayHolder[it] }, { memory.stringArrayHolder[it] = arrayOfNulls(1) }),
            Area(StackType.OBJECT_ARRAY, frame.objectArrayHolderSize, { memory.objectArrayHolder[it] }, { memory.objectArrayHolder[it] = arrayOfNulls(1) }),
        )
    }

    private class Area(
        val type: StackType,
        val size: Int,
        val read: (Int) -> Any?,
        val write: (Int) -> Unit,
    )

    /** 共有領域の実体すべての内容の写し。 */
    private fun McvmMemory.snapshot(): List<List<Any?>> = listOf(
        varList.toList(), longHolders.toList(), stringHolders.toList(), objectHolders.toList(),
        intArrayHolders.toList(), longArrayHolders.toList(), stringArrayHolders.toList(), objectArrayHolders.toList(),
    )

    @Test
    fun `negative and too large indexes fail with LOCAL_INDEX_OUT_OF_RANGE without changing the areas`() {
        val memory = McvmMemory()
        memory.createFrame(layoutOf(0))
        memory.createFrame(layoutOf(3))

        for (area in areas(memory)) {
            for (index in intArrayOf(-1, Int.MIN_VALUE, area.size, area.size + 1, Int.MAX_VALUE)) {
                val before = memory.snapshot()
                val onRead = assertFailsWith<McvmMemoryException>("${area.type} read $index") { area.read(index) }
                val onWrite = assertFailsWith<McvmMemoryException>("${area.type} write $index") { area.write(index) }
                for (e in listOf(onRead, onWrite)) {
                    assertEquals(MemoryFault.LOCAL_INDEX_OUT_OF_RANGE, e.fault)
                    assertEquals(area.type, e.type)
                    assertEquals(index, e.index)
                    assertEquals(area.size, e.limit)
                }
                assertEquals(before, memory.snapshot(), "${area.type} $index changed the areas")
            }
            // 境界の内側は読み書きできる
            area.write(0)
            area.write(area.size - 1)
            area.read(area.size - 1)
        }
    }

    @Test
    fun `out of range is judged by the current frame size not the shared area capacity`() {
        val memory = McvmMemory()
        memory.createFrame(Layout())
        memory.createFrame(layoutOf(0))
        memory.destroyFrame()

        // 現在フレームのサイズは 0 なので 0 番も範囲外（呼び出し先の位置は使えない）
        for (area in areas(memory)) {
            val e = assertFailsWith<McvmMemoryException> { area.read(0) }
            assertEquals(MemoryFault.LOCAL_INDEX_OUT_OF_RANGE, e.fault)
            assertEquals(area.type, e.type)
            assertEquals(0, e.index)
            assertEquals(0, e.limit)
        }
    }

    // ---- フレーム無し（5.4） ----

    @Test
    fun `accessors fail with NO_FRAME when no frame exists`() {
        val memory = McvmMemory()
        for ((name, access) in noFrameAccesses) {
            val before = memory.snapshot()
            val e = assertFailsWith<McvmMemoryException>(name) { access(memory) }
            assertEquals(MemoryFault.NO_FRAME, e.fault, name)
            assertNull(e.type, name)
            assertEquals(-1, e.index, name)
            assertEquals(-1, e.limit, name)
            assertEquals(before, memory.snapshot(), name)
        }
    }

    @Test
    fun `accessors fail with NO_FRAME after the last frame is destroyed`() {
        val memory = McvmMemory()
        memory.createFrame(layoutOf(0))
        memory.vars[0] = 5
        memory.destroyFrame()

        for ((name, access) in noFrameAccesses) {
            val e = assertFailsWith<McvmMemoryException>(name) { access(memory) }
            assertEquals(MemoryFault.NO_FRAME, e.fault, name)
        }
        assertContentEquals(intArrayOf(5), memory.varList.copyOfRange(0, 1))
    }

    // ---- 確保なし（7.3） ----

    private var sinkInt = 0
    private var sinkLong = 0L
    private var sinkRef: Any? = null

    @Test
    fun `reading and writing variables and holders does not allocate`() {
        val memory = McvmMemory()
        memory.createFrame(layoutOf(0))
        memory.createFrame(layoutOf(4))
        val s = "s"
        val o = Obj()
        val ia = IntArray(1)
        val la = LongArray(1)
        val sa: StringArray = arrayOfNulls(1)
        val oa: McvmObjectArray = arrayOfNulls(1)
        var i = 0

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            // Integer キャッシュ外の値を使い、ボックス化があれば確保量に現れるようにする
            val n = i and 3
            memory.vars[n] = i + 100_000
            memory.longHolder[n] = i + 100_000L
            sinkInt += memory.vars[n]
            sinkLong += memory.longHolder[n]
            memory.stringHolder[n] = s
            memory.objectHolder[n] = o
            memory.intArrayHolder[n] = ia
            memory.longArrayHolder[n] = la
            memory.stringArrayHolder[n] = sa
            memory.objectArrayHolder[n] = oa
            sinkRef = memory.stringHolder[n]
            sinkRef = memory.objectHolder[n]
            sinkRef = memory.intArrayHolder[n]
            sinkRef = memory.longArrayHolder[n]
            sinkRef = memory.stringArrayHolder[n]
            sinkRef = memory.objectArrayHolder[n]
            memory.stringHolder[n] = null
            i++
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "allocated $bytes bytes in $ITERATIONS iterations")
    }

    private companion object {
        const val ITERATIONS = 100_000
        const val TOLERANCE_BYTES = 4_096L
    }
}
