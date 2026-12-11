// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class KotlinApiTest {
    // ---- Boolean（3.1, 3.2） ----

    @Test
    fun `boolean is pushed as 1 or 0 on the int stack`() {
        val memory = McvmMemory()
        memory.pushBoolean(true)
        memory.pushBoolean(false)

        assertEquals(2, memory.stackDepth(StackType.INT))
        assertEquals(0, memory.popInt())
        assertEquals(1, memory.popInt())
    }

    @Test
    fun `boolean pop treats 0 as false and any other value as true`() {
        val memory = McvmMemory()
        for (value in intArrayOf(1, -1, 2, Int.MIN_VALUE, Int.MAX_VALUE)) {
            memory.pushInt(value)
            assertTrue(memory.popBoolean(), "$value should be true")
        }
        memory.pushInt(0)
        assertFalse(memory.popBoolean())

        memory.pushBoolean(true)
        assertTrue(memory.popBoolean())
        memory.pushBoolean(false)
        assertFalse(memory.popBoolean())
        assertEquals(0, memory.stackDepth(StackType.INT))
    }

    // ---- Char・Byte・Short（3.3, 3.4） ----

    @Test
    fun `char is pushed as its unsigned code and round trips`() {
        val memory = McvmMemory()
        for (value in charArrayOf('\u0000', 'A', 'あ', '翿', '耀', '￿')) {
            memory.pushChar(value)
            assertEquals(value.code, memory.peekInt())
            assertEquals(value, memory.popChar())
        }
        assertEquals(0, memory.stackDepth(StackType.INT))
    }

    @Test
    fun `byte is pushed sign extended and round trips`() {
        val memory = McvmMemory()
        for (value in byteArrayOf(Byte.MIN_VALUE, -1, 0, 1, Byte.MAX_VALUE)) {
            memory.pushByte(value)
            assertEquals(value.toInt(), memory.peekInt())
            assertEquals(value, memory.popByte())
        }
        memory.pushByte(-128)
        assertEquals(-128, memory.popInt())
    }

    @Test
    fun `short is pushed sign extended and round trips`() {
        val memory = McvmMemory()
        for (value in shortArrayOf(Short.MIN_VALUE, -1, 0, 1, Short.MAX_VALUE)) {
            memory.pushShort(value)
            assertEquals(value.toInt(), memory.peekInt())
            assertEquals(value, memory.popShort())
        }
        memory.pushShort(-32768)
        assertEquals(-32768, memory.popInt())
    }

    @Test
    fun `char byte and short pop return the low bits of the int`() {
        val memory = McvmMemory()

        memory.pushInt(0x1_FFFF)
        assertEquals('￿', memory.popChar())
        memory.pushInt(-1)
        assertEquals('￿', memory.popChar())

        memory.pushInt(0x180)
        assertEquals((-128).toByte(), memory.popByte())
        memory.pushInt(0x7F_FF7F)
        assertEquals(127.toByte(), memory.popByte())

        memory.pushInt(0x1_8000)
        assertEquals((-32768).toShort(), memory.popShort())
        memory.pushInt(0xFFFF)
        assertEquals((-1).toShort(), memory.popShort())
    }

    // ---- Float（3.5） ----

    @Test
    fun `float is pushed as its bits on the int stack and round trips`() {
        val memory = McvmMemory()
        val values = floatArrayOf(
            0f, -0f, 1.5f, -3.25f, Float.MIN_VALUE, Float.MAX_VALUE,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
        )
        for (value in values) {
            memory.pushFloat(value)
            assertEquals(1, memory.stackDepth(StackType.INT))
            assertEquals(0, memory.stackDepth(StackType.LONG))
            assertEquals(value.toBits(), memory.peekInt())
            assertEquals(value.toBits(), memory.popFloat().toBits())
        }
    }

    @Test
    fun `float NaN round trips as NaN using toBits`() {
        val memory = McvmMemory()
        memory.pushFloat(Float.NaN)
        assertEquals(Float.NaN.toBits(), memory.peekInt())
        assertTrue(memory.popFloat().isNaN())

        // 非正規の NaN も NaN のまま戻る（toBits で正規化される。Virtual 配列と同じ）
        val otherNaN = Float.fromBits(0x7FC0_0001)
        memory.pushFloat(otherNaN)
        assertEquals(otherNaN.toBits(), memory.peekInt())
        assertTrue(memory.popFloat().isNaN())
    }

    @Test
    fun `float pop interprets the int bits`() {
        val memory = McvmMemory()
        memory.pushInt(0x3FC0_0000)
        assertEquals(1.5f, memory.popFloat())
        memory.pushInt(0x7F80_0000)
        assertEquals(Float.POSITIVE_INFINITY, memory.popFloat())
    }

    // ---- Double（3.6） ----

    @Test
    fun `double is pushed as its bits on the long stack and round trips`() {
        val memory = McvmMemory()
        val values = doubleArrayOf(
            0.0, -0.0, 1.5, -3.25, Double.MIN_VALUE, Double.MAX_VALUE,
            Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
        )
        for (value in values) {
            memory.pushDouble(value)
            assertEquals(1, memory.stackDepth(StackType.LONG))
            assertEquals(0, memory.stackDepth(StackType.INT))
            assertEquals(value.toBits(), memory.peekLong())
            assertEquals(value.toBits(), memory.popDouble().toBits())
        }
    }

    @Test
    fun `double NaN round trips as NaN using toBits`() {
        val memory = McvmMemory()
        memory.pushDouble(Double.NaN)
        assertEquals(Double.NaN.toBits(), memory.peekLong())
        assertTrue(memory.popDouble().isNaN())

        val otherNaN = Double.fromBits(0x7FF8_0000_0000_0001L)
        memory.pushDouble(otherNaN)
        assertEquals(otherNaN.toBits(), memory.peekLong())
        assertTrue(memory.popDouble().isNaN())
    }

    @Test
    fun `double pop interprets the long bits`() {
        val memory = McvmMemory()
        memory.pushLong(0x3FF8_0000_0000_0000L)
        assertEquals(1.5, memory.popDouble())
        memory.pushLong(0xFFF0_0000_0000_0000UL.toLong())
        assertEquals(Double.NEGATIVE_INFINITY, memory.popDouble())
    }

    // ---- スタック異常（12.3 の規約をそのまま引き継ぐ） ----

    @Test
    fun `typed push overflows the int stack without changing state`() {
        val memory = McvmMemory(McvmConfig(intStackSize = 1, longStackSize = 1))
        memory.pushInt(7)
        memory.pushLong(8L)

        assertFault(MemoryFault.STACK_OVERFLOW, StackType.INT, index = 1, limit = 1) { memory.pushBoolean(true) }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.INT, index = 1, limit = 1) { memory.pushChar('a') }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.INT, index = 1, limit = 1) { memory.pushByte(1) }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.INT, index = 1, limit = 1) { memory.pushShort(1) }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.INT, index = 1, limit = 1) { memory.pushFloat(1f) }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.LONG, index = 1, limit = 1) { memory.pushDouble(1.0) }

        assertEquals(7, memory.popInt())
        assertEquals(8L, memory.popLong())
    }

    @Test
    fun `typed pop underflows on an empty stack`() {
        val memory = McvmMemory()
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT, index = 0, limit = 0) { memory.popBoolean() }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT, index = 0, limit = 0) { memory.popChar() }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT, index = 0, limit = 0) { memory.popByte() }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT, index = 0, limit = 0) { memory.popShort() }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT, index = 0, limit = 0) { memory.popFloat() }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.LONG, index = 0, limit = 0) { memory.popDouble() }
    }

    // ---- 確保なし（7.3） ----

    private var sinkInt = 0
    private var sinkLong = 0L

    @Test
    fun `typed push and pop do not allocate`() {
        val memory = McvmMemory(McvmConfig(intStackSize = 8, longStackSize = 4))
        var i = 0

        val bytes = AllocationMeter.allocatedBytes(ITERATIONS) {
            memory.pushBoolean(i and 1 == 0)
            memory.pushChar(i.toChar())
            memory.pushByte(i.toByte())
            memory.pushShort(i.toShort())
            memory.pushFloat(i.toFloat())
            memory.pushDouble(i.toDouble())
            sinkLong += memory.popDouble().toBits()
            sinkInt += memory.popFloat().toBits()
            sinkInt += memory.popShort()
            sinkInt += memory.popByte()
            sinkInt += memory.popChar().code
            if (memory.popBoolean()) sinkInt++
            i++
        }

        assertTrue(bytes <= TOLERANCE_BYTES, "typed push/pop should not allocate, but measured $bytes bytes")
    }

    // ---- 配列ラッパーの push / pop（3.8, 3.9） ----

    @Test
    fun `packed and float arrays are pushed as their raw on the int array stack`() {
        val memory = McvmMemory()
        val booleans = PackedBooleanArray.create(3)
        val chars = PackedCharArray.create(3)
        val bytes = PackedByteArray.create(3)
        val shorts = PackedShortArray.create(3)
        val floats = VirtualFloatArray.create(3)

        memory.pushBooleanArray(booleans)
        assertSame(booleans.raw, memory.peekIntArray())
        memory.pushCharArray(chars)
        assertSame(chars.raw, memory.peekIntArray())
        memory.pushByteArray(bytes)
        assertSame(bytes.raw, memory.peekIntArray())
        memory.pushShortArray(shorts)
        assertSame(shorts.raw, memory.peekIntArray())
        memory.pushFloatArray(floats)
        assertSame(floats.raw, memory.peekIntArray())

        assertEquals(5, memory.stackDepth(StackType.INT_ARRAY))
        assertEquals(0, memory.stackDepth(StackType.LONG_ARRAY))
        assertSame(floats.raw, memory.popFloatArray()?.raw)
        assertSame(shorts.raw, memory.popShortArray()?.raw)
        assertSame(bytes.raw, memory.popByteArray()?.raw)
        assertSame(chars.raw, memory.popCharArray()?.raw)
        assertSame(booleans.raw, memory.popBooleanArray()?.raw)
        assertEquals(0, memory.stackDepth(StackType.INT_ARRAY))
    }

    @Test
    fun `double array is pushed as its raw on the long array stack`() {
        val memory = McvmMemory()
        val doubles = VirtualDoubleArray.create(2)
        doubles[1] = 2.5

        memory.pushDoubleArray(doubles)
        assertEquals(0, memory.stackDepth(StackType.INT_ARRAY))
        assertSame(doubles.raw, memory.peekLongArray())

        val popped = memory.popDoubleArray()
        assertSame(doubles.raw, popped?.raw)
        assertEquals(2.5, popped?.get(1))
        assertEquals(0, memory.stackDepth(StackType.LONG_ARRAY))
    }

    @Test
    fun `popped raw is viewed as the requested array kind`() {
        val memory = McvmMemory()
        val chars = PackedCharArray.create(4)
        chars[2] = 'a'
        memory.pushIntArray(chars.raw)

        val popped = memory.popCharArray()
        assertEquals(4, popped?.size)
        assertEquals('a', popped?.get(2))
    }

    @Test
    fun `null array wrappers stay null`() {
        val memory = McvmMemory()
        memory.pushBooleanArray(null)
        memory.pushCharArray(null)
        memory.pushByteArray(null)
        memory.pushShortArray(null)
        memory.pushFloatArray(null)
        memory.pushDoubleArray(null)
        assertEquals(5, memory.stackDepth(StackType.INT_ARRAY))
        assertEquals(1, memory.stackDepth(StackType.LONG_ARRAY))

        assertNull(memory.popDoubleArray())
        assertNull(memory.popFloatArray())
        assertNull(memory.popShortArray())
        assertNull(memory.popByteArray())
        assertNull(memory.popCharArray())
        assertNull(memory.popBooleanArray())
    }

    @Test
    fun `array wrapper push overflows and pop underflows without changing state`() {
        val memory = McvmMemory(McvmConfig(intArrayStackSize = 1, longArrayStackSize = 1))
        val keepInt = IntArray(1)
        val keepLong = LongArray(1)
        memory.pushIntArray(keepInt)
        memory.pushLongArray(keepLong)

        assertFault(MemoryFault.STACK_OVERFLOW, StackType.INT_ARRAY, 1, 1) { memory.pushBooleanArray(null) }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.INT_ARRAY, 1, 1) { memory.pushCharArray(null) }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.INT_ARRAY, 1, 1) { memory.pushByteArray(null) }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.INT_ARRAY, 1, 1) { memory.pushShortArray(null) }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.INT_ARRAY, 1, 1) { memory.pushFloatArray(null) }
        assertFault(MemoryFault.STACK_OVERFLOW, StackType.LONG_ARRAY, 1, 1) { memory.pushDoubleArray(null) }
        assertSame(keepInt, memory.popIntArray())
        assertSame(keepLong, memory.popLongArray())

        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT_ARRAY, 0, 0) { memory.popBooleanArray() }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT_ARRAY, 0, 0) { memory.popCharArray() }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT_ARRAY, 0, 0) { memory.popByteArray() }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT_ARRAY, 0, 0) { memory.popShortArray() }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.INT_ARRAY, 0, 0) { memory.popFloatArray() }
        assertFault(MemoryFault.STACK_UNDERFLOW, StackType.LONG_ARRAY, 0, 0) { memory.popDoubleArray() }
    }

    private var sinkRef: Any? = null

    @Test
    fun `array wrapper push and pop do not allocate`() {
        val memory = McvmMemory(McvmConfig(intArrayStackSize = 8, longArrayStackSize = 4))
        val booleans = PackedBooleanArray.create(3)
        val chars = PackedCharArray.create(3)
        val bytes = PackedByteArray.create(3)
        val shorts = PackedShortArray.create(3)
        val floats = VirtualFloatArray.create(3)
        val doubles = VirtualDoubleArray.create(3)
        var i = 0

        val allocated = AllocationMeter.allocatedBytes(ITERATIONS) {
            memory.pushBooleanArray(booleans)
            memory.pushCharArray(chars)
            memory.pushByteArray(bytes)
            memory.pushShortArray(shorts)
            memory.pushFloatArray(if (i and 1 == 0) floats else null)
            memory.pushDoubleArray(doubles)
            sinkRef = memory.popDoubleArray()?.raw
            sinkRef = memory.popFloatArray()?.raw
            sinkRef = memory.popShortArray()?.raw
            sinkRef = memory.popByteArray()?.raw
            sinkRef = memory.popCharArray()?.raw
            sinkRef = memory.popBooleanArray()?.raw
            i++
        }

        assertTrue(allocated <= TOLERANCE_BYTES, "array wrapper push/pop should not allocate, but measured $allocated bytes")
    }

    // ---- 配列の作成（11.1–11.5） ----

    /** 10 種の create 系を要素数 [size] で呼び、作った配列のサイズを返す関数の一覧。 */
    private fun McvmMemory.creators(): List<Pair<String, (Int) -> Int>> = listOf(
        "Boolean" to { size -> createBooleanArray(size).size },
        "Char" to { size -> createCharArray(size).size },
        "Byte" to { size -> createByteArray(size).size },
        "Short" to { size -> createShortArray(size).size },
        "Int" to { size -> createIntArray(size).size },
        "Float" to { size -> createFloatArray(size).size },
        "Long" to { size -> createLongArray(size).size },
        "Double" to { size -> createDoubleArray(size).size },
        "String" to { size -> createStringArray(size).size },
        "Object" to { size -> createObjectArray(size).size },
    )

    /** 8 スタックすべてに 1 つずつ積んだメモリと、参照型スタックに積んだ値。 */
    private class Filled(val memory: McvmMemory) {
        val intArray = IntArray(1)
        val longArray = LongArray(1)
        val stringArray = arrayOfNulls<String>(1)
        val objectArray = arrayOfNulls<McvmObject>(1)

        init {
            memory.pushInt(7)
            memory.pushLong(8L)
            memory.pushString("kept")
            memory.pushObject(null)
            memory.pushIntArray(intArray)
            memory.pushLongArray(longArray)
            memory.pushStringArray(stringArray)
            memory.pushObjectArray(objectArray)
        }

        /** 8 スタックの深さと最上位が積んだときのままであることを確かめる。 */
        fun assertUnchanged(message: String) {
            for (type in StackType.entries) {
                assertEquals(1, memory.stackDepth(type), "$type depth: $message")
            }
            assertEquals(7, memory.peekInt(), "INT top: $message")
            assertEquals(8L, memory.peekLong(), "LONG top: $message")
            assertEquals("kept", memory.peekString(), "STRING top: $message")
            assertNull(memory.peekObject(), "OBJECT top: $message")
            assertSame(intArray, memory.peekIntArray(), "INT_ARRAY top: $message")
            assertSame(longArray, memory.peekLongArray(), "LONG_ARRAY top: $message")
            assertSame(stringArray, memory.peekStringArray(), "STRING_ARRAY top: $message")
            assertSame(objectArray, memory.peekObjectArray(), "OBJECT_ARRAY top: $message")
        }
    }

    @Test
    fun `creating arrays pushes onto no stack`() {
        val filled = Filled(McvmMemory())
        for ((name, create) in filled.memory.creators()) {
            assertEquals(3, create(3), "create${name}Array size")
            filled.assertUnchanged("after create${name}Array")
        }
    }

    @Test
    fun `creating arrays needs no room on any stack`() {
        val memory = McvmMemory(
            McvmConfig(
                intStackSize = 0,
                longStackSize = 0,
                stringStackSize = 0,
                objectStackSize = 0,
                intArrayStackSize = 0,
                longArrayStackSize = 0,
                stringArrayStackSize = 0,
                objectArrayStackSize = 0,
            ),
        )
        for ((name, create) in memory.creators()) {
            assertEquals(2, create(2), "create${name}Array size")
            for (type in StackType.entries) {
                assertEquals(0, memory.stackDepth(type), "$type depth after create${name}Array")
            }
        }
    }

    @Test
    fun `created packed and virtual arrays have the requested size`() {
        val memory = McvmMemory()
        assertEquals(5, memory.createBooleanArray(5).size)
        assertEquals(3, memory.createCharArray(3).size)
        assertEquals(6, memory.createByteArray(6).size)
        assertEquals(7, memory.createShortArray(7).size)
        assertEquals(8, memory.createIntArray(8).size)
        assertEquals(9, memory.createFloatArray(9).size)
        assertEquals(10, memory.createLongArray(10).size)
        assertEquals(11, memory.createDoubleArray(11).size)
    }

    @Test
    fun `created string and object arrays are all null`() {
        val memory = McvmMemory()

        val strings = memory.createStringArray(4)
        assertEquals(4, strings.size)
        assertTrue(strings.all { it == null })

        val objects = memory.createObjectArray(3)
        assertEquals(3, objects.size)
        assertTrue(objects.all { it == null })
    }

    @Test
    fun `created arrays can be read and written by index`() {
        val memory = McvmMemory()

        val chars = memory.createCharArray(3)
        chars[2] = 'a'
        assertEquals('a', chars[2])
        val booleans = memory.createBooleanArray(2)
        booleans[1] = true
        assertTrue(booleans[1])
        val bytes = memory.createByteArray(2)
        bytes[0] = -128
        assertEquals((-128).toByte(), bytes[0])
        val shorts = memory.createShortArray(2)
        shorts[1] = -32768
        assertEquals((-32768).toShort(), shorts[1])
        val ints = memory.createIntArray(2)
        ints[1] = Int.MIN_VALUE
        assertEquals(Int.MIN_VALUE, ints[1])
        val floats = memory.createFloatArray(2)
        floats[0] = 1.5f
        assertEquals(1.5f, floats[0])
        val longs = memory.createLongArray(2)
        longs[0] = Long.MAX_VALUE
        assertEquals(Long.MAX_VALUE, longs[0])
        val doubles = memory.createDoubleArray(2)
        doubles[1] = -3.25
        assertEquals(-3.25, doubles[1])
        val strings = memory.createStringArray(2)
        strings[0] = "x"
        assertEquals("x", strings[0])
        val objects = memory.createObjectArray(2)
        val obj = object : McvmObject() {}
        objects[1] = obj
        assertSame(obj, objects[1])
    }

    @Test
    fun `created arrays are passed as arguments by pushing them explicitly`() {
        val memory = McvmMemory()

        val chars = memory.createCharArray(3)
        chars[2] = 'a'
        memory.pushCharArray(chars)
        assertEquals('a', memory.popCharArray()?.get(2))

        val doubles = memory.createDoubleArray(1)
        doubles[0] = 0.5
        memory.pushDoubleArray(doubles)
        assertSame(doubles.raw, memory.popDoubleArray()?.raw)

        val strings = memory.createStringArray(2)
        strings[0] = "x"
        memory.pushStringArray(strings)
        assertSame(strings, memory.popStringArray())
    }

    @Test
    fun `zero sized arrays can be created`() {
        val memory = McvmMemory()
        assertEquals(0, memory.createCharArray(0).size)
        assertEquals(0, memory.createIntArray(0).size)
        assertEquals(0, memory.createDoubleArray(0).size)
        assertEquals(0, memory.createStringArray(0).size)
        assertEquals(0, memory.createObjectArray(0).size)
    }

    @Test
    fun `negative size creation fails without changing any stack`() {
        val filled = Filled(McvmMemory())
        for ((name, create) in filled.memory.creators()) {
            val e = assertFailsWith<McvmMemoryException> { create(-1) }
            assertEquals(MemoryFault.NEGATIVE_ARRAY_SIZE, e.fault, name)
            assertNull(e.type, name)
            assertEquals(-1, e.index, name)
            assertEquals(-1, e.limit, name)
            filled.assertUnchanged("after create${name}Array(-1)")
        }
    }

    private inline fun assertFault(
        fault: MemoryFault,
        type: StackType,
        index: Int,
        limit: Int,
        block: () -> Unit,
    ) {
        val e = assertFailsWith<McvmMemoryException> { block() }
        assertEquals(fault, e.fault)
        assertEquals(type, e.type)
        assertEquals(index, e.index)
        assertEquals(limit, e.limit)
    }

    private companion object {
        const val ITERATIONS = 100_000
        const val TOLERANCE_BYTES = 4_096L
    }
}
