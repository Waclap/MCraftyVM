// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

/**
 * 組み込み例外の種類と、そのクラス名（要件 15.1, 15.2）。
 *
 * [BASE] 以外はすべて [BASE] の直接の子として登録される。宣言順は VM への登録順でもある。
 *
 * @property className 組み込み例外クラスの名前。予約され、同名のクラスは登録できない（要件 15.7）。
 */
enum class BuiltinExceptionKind(val className: String) {
    /** すべての組み込み例外の基底。フィールド 0 にメッセージを持つ（要件 15.1）。 */
    BASE("mcvm.lang.Exception"),

    /** 算術例外（0 除算等）。 */
    ARITHMETIC("mcvm.lang.ArithmeticException"),

    /** 範囲外アクセス。 */
    INDEX_OUT_OF_BOUNDS("mcvm.lang.IndexOutOfBoundsException"),

    /** null 参照。 */
    NULL_POINTER("mcvm.lang.NullPointerException"),

    /** キャスト失敗。 */
    CLASS_CAST("mcvm.lang.ClassCastException"),

    /** メソッド未発見。 */
    METHOD_NOT_FOUND("mcvm.lang.MethodNotFoundException"),

    /** 負の配列サイズ。 */
    NEGATIVE_ARRAY_SIZE("mcvm.lang.NegativeArraySizeException"),

    /** スタック溢れ（スタック・フレーム数・共有領域の上限超過）。 */
    STACK_OVERFLOW("mcvm.lang.StackOverflowException"),

    /** 不正コード。 */
    INVALID_CODE("mcvm.lang.InvalidCodeException"),

    /** コマンド失敗。 */
    COMMAND("mcvm.lang.CommandException"),

    /** ネイティブ関数の予期しない失敗。 */
    NATIVE_ERROR("mcvm.lang.NativeException"),

    /** クラス初期化の失敗。フィールド 1 に原因の例外オブジェクトを持つ。 */
    CLASS_INIT("mcvm.lang.ClassInitializationException"),
}
