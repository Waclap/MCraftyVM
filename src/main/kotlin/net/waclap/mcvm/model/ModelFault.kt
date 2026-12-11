// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * 実行時の操作で起きる異常の種類（要件 13.1, 13.3）。
 */
enum class ModelFault {
    /** フィールド番号が範囲外（要件 4.5）。 */
    FIELD_INDEX_OUT_OF_RANGE,

    /** クラスメンバー番号が範囲外（要件 5.4）。 */
    MEMBER_INDEX_OUT_OF_RANGE,

    /** フィールドの型が読み書きの型と合わない（要件 4.6）。 */
    FIELD_TYPE_MISMATCH,

    /** クラスメンバーの型が読み書きの型と合わない（要件 5.5）。 */
    MEMBER_TYPE_MISMATCH,

    /** キャスト先のクラスの子でない（要件 3.3）。 */
    CLASS_CAST,

    /** 呼び出し先の関数が見つからない（要件 11.4, 12.4）。 */
    METHOD_NOT_FOUND,

    /** クラスモデルのインスタンスではないオブジェクトに対するモデル操作。 */
    FOREIGN_OBJECT,
}
