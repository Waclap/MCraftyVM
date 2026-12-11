// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * 8 種類の型別スタックを 1 対 1 で識別するスタック種別（要件 4.1）。
 *
 * 対応する領域の識別にも使う: [INT] = 変数リスト、[LONG] = Long ホルダー、[STRING] = String ホルダー、以下同様。
 *
 * @property isReference 参照を格納するスタックなら true（[INT] と [LONG] 以外）。
 */
enum class StackType(val isReference: Boolean) {
    INT(false),
    LONG(false),
    STRING(true),
    OBJECT(true),
    INT_ARRAY(true),
    LONG_ARRAY(true),
    STRING_ARRAY(true),
    OBJECT_ARRAY(true),
}
