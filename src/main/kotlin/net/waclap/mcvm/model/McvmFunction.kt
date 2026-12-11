// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.FrameLayout

/**
 * 関数の共通基底（要件 9.5）。
 *
 * 呼び出し側（バイトコードの解決結果・Kotlin の入口）は常にこの型で扱い、種類を指定しない。
 * 種類による分岐は [McvmModel.execute] を実装する上位層の内部だけで行う。
 * フレームの各領域サイズ（[FrameLayout]）は具象の関数が提供する。
 *
 * 関数ごとの確定状態は持たない。確定しているかどうかは VM 単位で `owner.vm` から読む。
 *
 * @property owner 所属するクラス。
 * @property signature この関数のメソッドシグネチャ。
 */
sealed class McvmFunction(
    val owner: McvmClass,
    val signature: MethodSignature,
) : FrameLayout
