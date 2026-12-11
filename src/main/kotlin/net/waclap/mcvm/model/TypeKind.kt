// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * 型シグネチャの型文字 10 種（要件 1.1, 1.9）。
 *
 * @property code シグネチャ文字列での型文字。
 */
enum class TypeKind(val code: Char) {
    BOOLEAN('Z'),
    CHAR('C'),
    BYTE('B'),
    SHORT('S'),
    INT('I'),
    LONG('L'),
    FLOAT('F'),
    DOUBLE('D'),
    STRING('T'),
    OBJECT('^'),
}
