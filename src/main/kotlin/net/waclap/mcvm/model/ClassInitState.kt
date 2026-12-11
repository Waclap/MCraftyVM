// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * クラスの初期化状態（要件 15.10）。
 *
 * 遷移（[NOT_INITIALIZED] → [IN_PROGRESS] → [INITIALIZED] または [FAILED]）は vm-interpreter が行い、
 * クラスモデルは値を保持するだけとする（要件 15.12）。
 */
enum class ClassInitState {
    /** 作成時。初期化子をまだ実行していない。 */
    NOT_INITIALIZED,

    /** 初期化子を実行中。 */
    IN_PROGRESS,

    /** 初期化済み。初期化子が無いクラスは初回使用時にこの状態にしてよい。 */
    INITIALIZED,

    /** 初期化子が異常終了した。 */
    FAILED,
}
