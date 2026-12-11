// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

/**
 * クラス定義の中間レコード（要件 1.3, 1.7, 9.1, 9.4）。
 *
 * 実行状態（メンバーの値・オブジェクト・スタック）と初期化状態を持たない。
 * 等価は区画位置 [offset] を除く全項目（[initializer] を含む）の内容で比較する。
 *
 * @property parentName 親クラスの名前。親なしは null（バイト列では空文字列）。
 * @property functions 関数の一覧（定義順）。初期化子を含まない。
 * @property initializer クラス初期化子。無ければ null。signature は [NativeBinder.CLASS_INITIALIZER]。
 * @property offset 復号時のクラス区画の先頭位置。収集・手組みのレコードは -1。
 */
internal data class ClassRecord(
    val name: String,
    val parentName: String?,
    val memberSize: Int,
    val fieldSize: Int,
    val functions: List<FunctionRecord>,
    val initializer: FunctionRecord? = null,
    val offset: Int = -1,
) {
    override fun equals(other: Any?): Boolean =
        this === other || other is ClassRecord &&
            name == other.name &&
            parentName == other.parentName &&
            memberSize == other.memberSize &&
            fieldSize == other.fieldSize &&
            functions == other.functions &&
            initializer == other.initializer

    override fun hashCode(): Int = listOf(name, parentName, memberSize, fieldSize, functions, initializer).hashCode()
}

/** 関数・クラス初期化子の中間レコード。 */
internal sealed interface FunctionRecord {
    /** メソッドシグネチャの正規化文字列。初期化子では [NativeBinder.CLASS_INITIALIZER]。 */
    val signature: String

    /** 復号時の関数区画・初期化子区画の先頭位置。収集・手組みのレコードは -1。 */
    val offset: Int
}

/**
 * 通常関数（または通常関数のクラス初期化子）のレコード（要件 2.1, 9.2）。
 *
 * 番号（プール番号・アンカー番号）はリスト・配列内の位置そのもの。
 * 等価は [offset] を除く全項目の内容比較（配列は内容で比較）。
 *
 * @property sizes 変数リストと 7 種のホルダーのサイズ（長さ 8、FrameLayout の宣言順）。
 * @property classPool クラスシグネチャプールのクラス名（`^` なし）。
 * @property anchors アンカー番号 → pc。
 * @property exceptionTable 開始・終了・ハンドラーのアンカー番号の 3 個組 × 項目数。
 */
internal class NormalFunctionRecord(
    override val signature: String,
    val sizes: IntArray,
    val code: ByteArray,
    val signaturePool: List<String>,
    val classPool: List<String>,
    val stringPool: List<String>,
    val longPool: LongArray,
    val anchors: IntArray,
    val commandArrays: List<List<String>>,
    val exceptionTable: IntArray,
    override val offset: Int = -1,
) : FunctionRecord {
    override fun equals(other: Any?): Boolean =
        this === other || other is NormalFunctionRecord &&
            signature == other.signature &&
            sizes contentEquals other.sizes &&
            code contentEquals other.code &&
            signaturePool == other.signaturePool &&
            classPool == other.classPool &&
            stringPool == other.stringPool &&
            longPool contentEquals other.longPool &&
            anchors contentEquals other.anchors &&
            commandArrays == other.commandArrays &&
            exceptionTable contentEquals other.exceptionTable

    override fun hashCode(): Int = listOf(
        signature,
        sizes.contentHashCode(),
        code.contentHashCode(),
        signaturePool,
        classPool,
        stringPool,
        longPool.contentHashCode(),
        anchors.contentHashCode(),
        commandArrays,
        exceptionTable.contentHashCode(),
    ).hashCode()

    override fun toString(): String =
        "NormalFunctionRecord(signature=$signature, sizes=${sizes.contentToString()}, code=${code.contentToString()}, " +
            "signaturePool=$signaturePool, classPool=$classPool, stringPool=$stringPool, longPool=${longPool.contentToString()}, " +
            "anchors=${anchors.contentToString()}, commandArrays=$commandArrays, exceptionTable=${exceptionTable.contentToString()}, " +
            "offset=$offset)"
}

/** ネイティブ関数（またはネイティブのクラス初期化子）のレコード。シグネチャだけを持ち、等価は [signature] で比較する（要件 2.2, 9.3）。 */
internal data class NativeFunctionRecord(
    override val signature: String,
    override val offset: Int = -1,
) : FunctionRecord {
    override fun equals(other: Any?): Boolean = this === other || other is NativeFunctionRecord && signature == other.signature

    override fun hashCode(): Int = signature.hashCode()
}
