// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * VM 作成時の設定値（要件 1.1–1.4, 1.6）。不変で、生成時に全項目を検証する。
 *
 * 省略した項目には次の既定値を用いる（要件 1.3）:
 * - [maxInstruction] = 65,536（1tick あたりの最大命令数）
 * - 8 種のスタックサイズ（[intStackSize] 〜 [objectArrayStackSize]）= 各 1,024
 * - [varListSize] = 65,536
 * - [longHolderSize] = 8,192
 * - その他 6 種のホルダーサイズ（[stringHolderSize] 〜 [objectArrayHolderSize]）= 各 4,096
 * - [maxFrameDepth] = 1,024（フレームの最大ネスト数）
 * - [maxStackMarks] = 1,024（スタック位置の記録を同時に保持できる最大数）
 *
 * スタック・変数リスト・ホルダーのサイズと [maxStackMarks] は 0 以上、[maxInstruction] と [maxFrameDepth] は 1 以上でなければならない。
 *
 * @throws IllegalArgumentException 不正な値が指定されたとき（メッセージに項目名と値を含む）。
 */
class McvmConfig(
    val maxInstruction: Int = 65_536,
    val intStackSize: Int = 1_024,
    val longStackSize: Int = 1_024,
    val stringStackSize: Int = 1_024,
    val objectStackSize: Int = 1_024,
    val intArrayStackSize: Int = 1_024,
    val longArrayStackSize: Int = 1_024,
    val stringArrayStackSize: Int = 1_024,
    val objectArrayStackSize: Int = 1_024,
    val varListSize: Int = 65_536,
    val longHolderSize: Int = 8_192,
    val stringHolderSize: Int = 4_096,
    val objectHolderSize: Int = 4_096,
    val intArrayHolderSize: Int = 4_096,
    val longArrayHolderSize: Int = 4_096,
    val stringArrayHolderSize: Int = 4_096,
    val objectArrayHolderSize: Int = 4_096,
    val maxFrameDepth: Int = 1_024,
    val maxStackMarks: Int = 1_024,
) {
    init {
        "maxInstruction" mustBeAtLeast 1 given maxInstruction
        "intStackSize" mustBeAtLeast 0 given intStackSize
        "longStackSize" mustBeAtLeast 0 given longStackSize
        "stringStackSize" mustBeAtLeast 0 given stringStackSize
        "objectStackSize" mustBeAtLeast 0 given objectStackSize
        "intArrayStackSize" mustBeAtLeast 0 given intArrayStackSize
        "longArrayStackSize" mustBeAtLeast 0 given longArrayStackSize
        "stringArrayStackSize" mustBeAtLeast 0 given stringArrayStackSize
        "objectArrayStackSize" mustBeAtLeast 0 given objectArrayStackSize
        "varListSize" mustBeAtLeast 0 given varListSize
        "longHolderSize" mustBeAtLeast 0 given longHolderSize
        "stringHolderSize" mustBeAtLeast 0 given stringHolderSize
        "objectHolderSize" mustBeAtLeast 0 given objectHolderSize
        "intArrayHolderSize" mustBeAtLeast 0 given intArrayHolderSize
        "longArrayHolderSize" mustBeAtLeast 0 given longArrayHolderSize
        "stringArrayHolderSize" mustBeAtLeast 0 given stringArrayHolderSize
        "objectArrayHolderSize" mustBeAtLeast 0 given objectArrayHolderSize
        "maxFrameDepth" mustBeAtLeast 1 given maxFrameDepth
        "maxStackMarks" mustBeAtLeast 0 given maxStackMarks
    }

    /** [type] のスタックのサイズ（要件 1.6）。 */
    fun stackSize(type: StackType): Int = when (type) {
        StackType.INT -> intStackSize
        StackType.LONG -> longStackSize
        StackType.STRING -> stringStackSize
        StackType.OBJECT -> objectStackSize
        StackType.INT_ARRAY -> intArrayStackSize
        StackType.LONG_ARRAY -> longArrayStackSize
        StackType.STRING_ARRAY -> stringArrayStackSize
        StackType.OBJECT_ARRAY -> objectArrayStackSize
    }

    /** [type] に対応する領域のサイズ（[StackType.INT] は変数リスト、それ以外は同じ型のホルダー。要件 1.6）。 */
    fun localSize(type: StackType): Int = when (type) {
        StackType.INT -> varListSize
        StackType.LONG -> longHolderSize
        StackType.STRING -> stringHolderSize
        StackType.OBJECT -> objectHolderSize
        StackType.INT_ARRAY -> intArrayHolderSize
        StackType.LONG_ARRAY -> longArrayHolderSize
        StackType.STRING_ARRAY -> stringArrayHolderSize
        StackType.OBJECT_ARRAY -> objectArrayHolderSize
    }

    override fun toString(): String =
        "McvmConfig(maxInstruction=$maxInstruction, " +
            "stackSizes=${StackType.entries.associateWith(::stackSize)}, " +
            "localSizes=${StackType.entries.associateWith(::localSize)}, " +
            "maxFrameDepth=$maxFrameDepth, maxStackMarks=$maxStackMarks)"

    /** 検証中の項目名と下限の組。`"name" mustBeAtLeast min given value` の形で読めるようにする。 */
    private class Lower(val name: String, val min: Int)

    private infix fun String.mustBeAtLeast(min: Int): Lower = Lower(this, min)

    private infix fun Lower.given(value: Int) {
        require(value >= min) { "McvmConfig.$name must be >= $min but was $value" }
    }
}
