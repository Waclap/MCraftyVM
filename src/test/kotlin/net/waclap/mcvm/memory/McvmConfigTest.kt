// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class McvmConfigTest {
    @Test
    fun `omitted values use the documented defaults`() {
        val config = McvmConfig()
        assertEquals(65_536, config.maxInstruction)
        assertEquals(1_024, config.intStackSize)
        assertEquals(1_024, config.longStackSize)
        assertEquals(1_024, config.stringStackSize)
        assertEquals(1_024, config.objectStackSize)
        assertEquals(1_024, config.intArrayStackSize)
        assertEquals(1_024, config.longArrayStackSize)
        assertEquals(1_024, config.stringArrayStackSize)
        assertEquals(1_024, config.objectArrayStackSize)
        assertEquals(65_536, config.varListSize)
        assertEquals(8_192, config.longHolderSize)
        assertEquals(4_096, config.stringHolderSize)
        assertEquals(4_096, config.objectHolderSize)
        assertEquals(4_096, config.intArrayHolderSize)
        assertEquals(4_096, config.longArrayHolderSize)
        assertEquals(4_096, config.stringArrayHolderSize)
        assertEquals(4_096, config.objectArrayHolderSize)
        assertEquals(1_024, config.maxFrameDepth)
        assertEquals(1_024, config.maxStackMarks)
    }

    @Test
    fun `named arguments are applied and others keep defaults`() {
        val config = McvmConfig(maxInstruction = 8_192, intStackSize = 1_000, maxStackMarks = 3)
        assertEquals(8_192, config.maxInstruction)
        assertEquals(1_000, config.intStackSize)
        assertEquals(3, config.maxStackMarks)
        assertEquals(1_024, config.longStackSize)
        assertEquals(1_024, config.maxFrameDepth)
    }

    @Test
    fun `zero sizes are accepted`() {
        val config = McvmConfig(
            intStackSize = 0, longStackSize = 0, stringStackSize = 0, objectStackSize = 0,
            intArrayStackSize = 0, longArrayStackSize = 0, stringArrayStackSize = 0, objectArrayStackSize = 0,
            varListSize = 0, longHolderSize = 0, stringHolderSize = 0, objectHolderSize = 0,
            intArrayHolderSize = 0, longArrayHolderSize = 0, stringArrayHolderSize = 0, objectArrayHolderSize = 0,
            maxStackMarks = 0, maxInstruction = 1, maxFrameDepth = 1,
        )
        assertEquals(0, config.intStackSize)
        assertEquals(1, config.maxInstruction)
        assertEquals(1, config.maxFrameDepth)
    }

    private val invalidCases: List<Pair<String, () -> McvmConfig>> = listOf(
        "maxInstruction" to { McvmConfig(maxInstruction = 0) },
        "intStackSize" to { McvmConfig(intStackSize = -1) },
        "longStackSize" to { McvmConfig(longStackSize = -1) },
        "stringStackSize" to { McvmConfig(stringStackSize = -1) },
        "objectStackSize" to { McvmConfig(objectStackSize = -1) },
        "intArrayStackSize" to { McvmConfig(intArrayStackSize = -1) },
        "longArrayStackSize" to { McvmConfig(longArrayStackSize = -1) },
        "stringArrayStackSize" to { McvmConfig(stringArrayStackSize = -1) },
        "objectArrayStackSize" to { McvmConfig(objectArrayStackSize = -1) },
        "varListSize" to { McvmConfig(varListSize = -1) },
        "longHolderSize" to { McvmConfig(longHolderSize = -1) },
        "stringHolderSize" to { McvmConfig(stringHolderSize = -1) },
        "objectHolderSize" to { McvmConfig(objectHolderSize = -1) },
        "intArrayHolderSize" to { McvmConfig(intArrayHolderSize = -1) },
        "longArrayHolderSize" to { McvmConfig(longArrayHolderSize = -1) },
        "stringArrayHolderSize" to { McvmConfig(stringArrayHolderSize = -1) },
        "objectArrayHolderSize" to { McvmConfig(objectArrayHolderSize = -1) },
        "maxFrameDepth" to { McvmConfig(maxFrameDepth = 0) },
        "maxStackMarks" to { McvmConfig(maxStackMarks = -1) },
    )

    @Test
    fun `each invalid value is rejected with the item name and value`() {
        assertEquals(19, invalidCases.size)
        invalidCases.forEach { (name, create) ->
            val error = assertFailsWith<IllegalArgumentException>(name) { create() }
            val message = error.message.orEmpty()
            assertTrue(message.contains(name), "message should contain '$name' but was: $message")
            val badValue = if (name == "maxInstruction" || name == "maxFrameDepth") "0" else "-1"
            assertTrue(message.contains(badValue), "message should contain '$badValue' but was: $message")
        }
    }

    @Test
    fun `negative maxInstruction and maxFrameDepth are rejected`() {
        assertFailsWith<IllegalArgumentException> { McvmConfig(maxInstruction = -5) }
        assertFailsWith<IllegalArgumentException> { McvmConfig(maxFrameDepth = -5) }
    }

    private val distinct = McvmConfig(
        intStackSize = 11, longStackSize = 12, stringStackSize = 13, objectStackSize = 14,
        intArrayStackSize = 15, longArrayStackSize = 16, stringArrayStackSize = 17, objectArrayStackSize = 18,
        varListSize = 21, longHolderSize = 22, stringHolderSize = 23, objectHolderSize = 24,
        intArrayHolderSize = 25, longArrayHolderSize = 26, stringArrayHolderSize = 27, objectArrayHolderSize = 28,
    )

    @Test
    fun `stackSize returns the size of each stack type`() {
        val expected = mapOf(
            StackType.INT to 11, StackType.LONG to 12, StackType.STRING to 13, StackType.OBJECT to 14,
            StackType.INT_ARRAY to 15, StackType.LONG_ARRAY to 16, StackType.STRING_ARRAY to 17,
            StackType.OBJECT_ARRAY to 18,
        )
        assertEquals(expected, StackType.entries.associateWith { distinct.stackSize(it) })
    }

    @Test
    fun `localSize returns the var list for INT and the matching holder otherwise`() {
        val expected = mapOf(
            StackType.INT to 21, StackType.LONG to 22, StackType.STRING to 23, StackType.OBJECT to 24,
            StackType.INT_ARRAY to 25, StackType.LONG_ARRAY to 26, StackType.STRING_ARRAY to 27,
            StackType.OBJECT_ARRAY to 28,
        )
        assertEquals(expected, StackType.entries.associateWith { distinct.localSize(it) })
    }
}
