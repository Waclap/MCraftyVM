// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

import java.lang.management.ManagementFactory
import com.sun.management.ThreadMXBean

/**
 * テスト用の確保量計測ヘルパー。
 *
 * JDK 同梱の [ThreadMXBean] で、現在のスレッドが処理ループの間に確保したバイト数を測る。
 * 下流仕様（vm-class-model・vm-interpreter）の確保量テストもこのヘルパーを使う。
 */
object AllocationMeter {
    private val threads: ThreadMXBean by lazy {
        val bean = ManagementFactory.getThreadMXBean() as? ThreadMXBean
            ?: error("com.sun.management.ThreadMXBean is not available on this JVM")
        check(bean.isThreadAllocatedMemorySupported) { "Thread allocated memory measurement is not supported" }
        if (!bean.isThreadAllocatedMemoryEnabled) bean.isThreadAllocatedMemoryEnabled = true
        bean
    }

    /**
     * [action] を [warmup] 回実行して JIT を温めた後、[iterations] 回実行した間に
     * 現在のスレッドが確保したバイト数を返す。
     */
    fun allocatedBytes(iterations: Int, warmup: Int = 20_000, action: () -> Unit): Long {
        require(iterations >= 0) { "iterations must be non-negative: $iterations" }
        require(warmup >= 0) { "warmup must be non-negative: $warmup" }
        val bean = threads

        repeatAction(warmup, action)
        // 計測呼び出し自体のウォームアップ（初回呼び出しの確保を計測から除く）
        bean.currentThreadAllocatedBytes

        val before = bean.currentThreadAllocatedBytes
        repeatAction(iterations, action)
        val after = bean.currentThreadAllocatedBytes
        return after - before
    }

    private fun repeatAction(times: Int, action: () -> Unit) {
        var i = 0
        while (i < times) {
            action()
            i++
        }
    }
}
