// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class ContractTypesTest {
    private class SampleObject : McvmObject()

    private class SampleLayout : FrameLayout {
        override val varListSize = 1
        override val longHolderSize = 2
        override val stringHolderSize = 3
        override val objectHolderSize = 4
        override val intArrayHolderSize = 5
        override val longArrayHolderSize = 6
        override val stringArrayHolderSize = 7
        override val objectArrayHolderSize = 8
    }

    @Test
    fun `array aliases hold nullable elements`() {
        val strings: StringArray = arrayOfNulls(2)
        strings[0] = "a"
        assertEquals("a", strings[0])
        assertNull(strings[1])

        val obj = SampleObject()
        val objects: McvmObjectArray = arrayOfNulls(2)
        objects[1] = obj
        assertNull(objects[0])
        assertSame(obj, objects[1])
    }

    @Test
    fun `frame layout exposes 8 area sizes`() {
        val layout: FrameLayout = SampleLayout()
        assertEquals(
            listOf(1, 2, 3, 4, 5, 6, 7, 8),
            listOf(
                layout.varListSize, layout.longHolderSize, layout.stringHolderSize, layout.objectHolderSize,
                layout.intArrayHolderSize, layout.longArrayHolderSize, layout.stringArrayHolderSize,
                layout.objectArrayHolderSize,
            ),
        )
    }
}
