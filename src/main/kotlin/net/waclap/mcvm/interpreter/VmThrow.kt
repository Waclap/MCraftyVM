// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.McvmObject

/**
 * 実行ループの中で例外オブジェクトを運ぶ内部の Throwable（要件 14.1, 15.3）。
 *
 * 制御の移動にだけ使うため、スタックトレースを生成せず抑制も行わない。
 * VM の外へは出さず、活性化の後始末で [McvmRuntimeException] に変換する（要件 17.1）。
 *
 * @property exception 送出された例外オブジェクト。
 */
internal class VmThrow(val exception: McvmObject) : RuntimeException(null, null, false, false)
