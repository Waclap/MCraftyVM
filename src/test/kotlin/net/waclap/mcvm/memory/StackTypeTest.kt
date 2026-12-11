// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertEquals

class StackTypeTest {
    @Test
    fun `there are exactly 8 stack types in the documented order`() {
        assertEquals(
            listOf(
                StackType.INT, StackType.LONG, StackType.STRING, StackType.OBJECT,
                StackType.INT_ARRAY, StackType.LONG_ARRAY, StackType.STRING_ARRAY, StackType.OBJECT_ARRAY,
            ),
            StackType.entries,
        )
    }

    @Test
    fun `only INT and LONG are not reference types`() {
        val primitives = StackType.entries.filterNot { it.isReference }
        assertEquals(listOf(StackType.INT, StackType.LONG), primitives)
        assertEquals(6, StackType.entries.count { it.isReference })
    }
}
