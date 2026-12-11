// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Minecraft を起動せずに単体テストが実行できることを確かめる最小のテスト。
 */
class TestPlatformTest {
    @Test
    fun `runs without launching Minecraft`() {
        assertEquals(4, 2 + 2)
    }
}
