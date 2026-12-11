// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.model.McvmModel

/**
 * 命令数上限の超過による打ち切り（要件 16.3）。
 *
 * [McvmRuntimeException] の子で、`e is McvmInstructionLimitException` で判別する。
 * VM 内の例外ハンドラーでは捕捉されず、最も外側の呼び出し元まで伝播する（要件 14.9）。
 *
 * 打ち切られた VM（[vm]）とは別の VM の境界（ネイティブ関数・コマンド実行器）では、その VM の打ち切りとしては扱われず、
 * 捕捉できる失敗に変換される（要件 17.7）。
 *
 * @property limit 超過した最大命令数。
 * @param vm 打ち切られた VM。
 */
class McvmInstructionLimitException(val limit: Int, vm: McvmModel? = null) :
    McvmRuntimeException("instruction limit exceeded: $limit", null, null, null, null, -1, vm = vm)
