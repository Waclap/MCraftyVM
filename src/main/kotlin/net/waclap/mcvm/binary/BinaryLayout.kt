// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

/**
 * バイナリ形式（版 1）の定数（要件 3.1, 3.4, 3.5, 9.1）。
 *
 * 版番号は完全一致だけを受け付け、版を上げる場合の移行処理は持たない。
 */
internal object BinaryLayout {
    private val magicBytes = byteArrayOf(0x4D, 0x43, 0x56, 0x42)

    /** 識別子 "MCVB"。呼び出し側が変更しても定数に影響しないよう、毎回複製を返す。 */
    val MAGIC: ByteArray get() = magicBytes.copyOf()

    /** 版番号。 */
    const val VERSION: Int = 1

    /** クラス区画の種類。 */
    const val SECTION_CLASS: Int = 0x01

    /** 通常関数の区画の種類。 */
    const val SECTION_NORMAL_FUNCTION: Int = 0x10

    /** ネイティブ関数の区画の種類。 */
    const val SECTION_NATIVE_FUNCTION: Int = 0x11

    /** 通常関数のクラス初期化子の区画の種類。 */
    const val SECTION_NORMAL_INITIALIZER: Int = 0x12

    /** ネイティブ関数のクラス初期化子の区画の種類。 */
    const val SECTION_NATIVE_INITIALIZER: Int = 0x13
}
