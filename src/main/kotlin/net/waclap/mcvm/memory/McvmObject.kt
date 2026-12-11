// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * Object 系スタック・ホルダー・配列の要素型となる抽象型アンカー。
 *
 * 状態・メンバーを持たない。具象サブクラスと利用者向けメンバーは vm-class-model が提供する。
 * メモリ層は同一性（参照）以外の性質に依存しない。
 */
abstract class McvmObject
