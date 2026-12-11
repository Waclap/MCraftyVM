// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.StackType

/**
 * 解析済みの型シグネチャ（要件 1.8, 1.9）。
 *
 * 等価性は種類・配列か・クラス名による値の等価。
 *
 * @property kind 型の種類。
 * @property isArray 1 次元配列なら true。
 * @property className [kind] が [TypeKind.OBJECT] のときのみ非 null のクラス名。
 */
class TypeSignature internal constructor(
    val kind: TypeKind,
    val isArray: Boolean,
    val className: String?,
) {
    init {
        require((kind == TypeKind.OBJECT) == (className != null)) {
            "className must be given only for OBJECT: kind=$kind, className=$className"
        }
    }

    /** この型の値を受け渡す型別スタックの種類（要件 1.9）。 */
    val stackType: StackType = stackTypeOf(kind, isArray)

    /** 正規化文字列（例: `"[^net.waclap.List"`）。シグネチャ文字列と同じ書式（要件 1.8）。 */
    val text: String = buildString {
        if (isArray) append('[')
        append(kind.code)
        className?.let { append(it) }
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is TypeSignature && kind == other.kind && isArray == other.isArray && className == other.className)

    override fun hashCode(): Int = (kind.hashCode() * 31 + isArray.hashCode()) * 31 + (className?.hashCode() ?: 0)

    override fun toString(): String = text

    private companion object {
        fun stackTypeOf(kind: TypeKind, isArray: Boolean): StackType = when (kind) {
            TypeKind.BOOLEAN, TypeKind.CHAR, TypeKind.BYTE, TypeKind.SHORT, TypeKind.INT, TypeKind.FLOAT ->
                if (isArray) StackType.INT_ARRAY else StackType.INT
            TypeKind.LONG, TypeKind.DOUBLE -> if (isArray) StackType.LONG_ARRAY else StackType.LONG
            TypeKind.STRING -> if (isArray) StackType.STRING_ARRAY else StackType.STRING
            TypeKind.OBJECT -> if (isArray) StackType.OBJECT_ARRAY else StackType.OBJECT
        }
    }
}
