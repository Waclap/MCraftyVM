// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.AllocationMeter
import net.waclap.mcvm.memory.FrameLayout
import net.waclap.mcvm.memory.McvmConfig
import net.waclap.mcvm.memory.McvmMemory
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.McvmObjectArray
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.memory.StringArray

/**
 * クラスモデルの前提確認。
 *
 * vm-memory の公開型と確保量計測ヘルパーがクラスモデルのテストから使え、
 * Minecraft を起動せずに単体テストが実行できることを確かめる（要件 14.3）。
 */
class ModelPrerequisiteTest {
    private object EmptyLayout : FrameLayout {
        override val varListSize: Int = 0
        override val longHolderSize: Int = 0
        override val stringHolderSize: Int = 0
        override val objectHolderSize: Int = 0
        override val intArrayHolderSize: Int = 0
        override val longArrayHolderSize: Int = 0
        override val stringArrayHolderSize: Int = 0
        override val objectArrayHolderSize: Int = 0
    }

    @Test
    fun `vm-memory public types are reachable from the model tests`() {
        val memory = McvmMemory(McvmConfig())
        val instance = object : McvmObject() {}
        val strings: StringArray = arrayOfNulls(2)
        val objects: McvmObjectArray = arrayOf(instance, null)
        val layout: FrameLayout = EmptyLayout

        memory.pushObject(instance)
        assertEquals(1, memory.stackDepth(StackType.OBJECT))
        assertSame(instance, memory.popObject())
        assertNull(strings[0])
        assertSame(instance, objects[0])
        assertEquals(0, layout.varListSize)
    }

    @Test
    fun `allocation meter owned by vm-memory is usable from the model tests`() {
        val memory = McvmMemory()
        val bytes = AllocationMeter.allocatedBytes(iterations = 1_000, warmup = 1_000) {
            memory.pushInt(1)
            memory.popInt()
        }
        assertTrue(bytes >= 0, "allocated bytes must be non-negative: $bytes")
    }
}
