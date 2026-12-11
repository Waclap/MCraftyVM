// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.McvmObject

/**
 * 送出 API が投げる、発生位置をまだ記録していない例外（vm-native-throw 要件 1.1, 4.1, 7.1）。
 *
 * 呼び出し境界の [toVmException] が発生位置を記録して例外オブジェクトに戻す。VM の外へは出さない。
 * 制御の移動にだけ使うため、スタックトレースを生成せず抑制も行わない（要件 7.1）。
 *
 * @property vm 送出した VM。別の VM の境界で自分の例外として扱わないための同一性の判定に使う。
 * @property exception 送出された例外オブジェクト。
 */
internal class NativeThrow(val vm: Mcvm, val exception: McvmObject) : RuntimeException(null, null, false, false)
