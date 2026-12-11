// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

// Kotlin の型のまま値を積み下ろしし、配列を作成する McvmMemory の拡張関数（要件 3.1–3.9, 11.1–11.5）。
// Int スタック・Long スタックの push / pop に変換を挟むだけで、スタック異常の通知は元の操作に従う。

// ---- Boolean（要件 3.1, 3.2） ----

/** [flag] を true なら 1、false なら 0 として Int スタックに積む。 */
fun McvmMemory.pushBoolean(flag: Boolean) {
    pushInt(if (flag) 1 else 0)
}

/** Int スタックから取り出し、0 なら false、それ以外なら true を返す。 */
fun McvmMemory.popBoolean(): Boolean = popInt() != 0

// ---- Char・Byte・Short（要件 3.3, 3.4） ----

/** [value] の文字コード（0–0xFFFF）を Int スタックに積む。 */
fun McvmMemory.pushChar(value: Char) {
    pushInt(value.code)
}

/** Int スタックから取り出した値の下位 16 ビットを Char として返す。 */
fun McvmMemory.popChar(): Char = popInt().toChar()

/** [value] を符号拡張して Int スタックに積む。 */
fun McvmMemory.pushByte(value: Byte) {
    pushInt(value.toInt())
}

/** Int スタックから取り出した値の下位 8 ビットを Byte として返す。 */
fun McvmMemory.popByte(): Byte = popInt().toByte()

/** [value] を符号拡張して Int スタックに積む。 */
fun McvmMemory.pushShort(value: Short) {
    pushInt(value.toInt())
}

/** Int スタックから取り出した値の下位 16 ビットを Short として返す。 */
fun McvmMemory.popShort(): Short = popInt().toShort()

// ---- Float・Double（要件 3.5, 3.6） ----

/** [value] のビット列（`toBits()`、Virtual 配列と同じく NaN は正規化される）を Int スタックに積む。 */
fun McvmMemory.pushFloat(value: Float) {
    pushInt(value.toBits())
}

/** Int スタックから取り出した値をビット列として Float に戻す。 */
fun McvmMemory.popFloat(): Float = Float.fromBits(popInt())

/** [value] のビット列（`toBits()`）を Long スタックに積む。 */
fun McvmMemory.pushDouble(value: Double) {
    pushLong(value.toBits())
}

/** Long スタックから取り出した値をビット列として Double に戻す。 */
fun McvmMemory.popDouble(): Double = Double.fromBits(popLong())

// ---- 配列ラッパー（要件 3.8, 3.9） ----
// 実体（raw）をそのまま IntArray / LongArray スタックに積み下ろしする。null は null のまま。
// value class の nullable 型は実体の nullable 参照として表現されるため、包み直しで確保は起きない（要件 7.4）。

/** [value] の実体を IntArray スタックに積む。 */
fun McvmMemory.pushBooleanArray(value: PackedBooleanArray?) {
    pushIntArray(value?.raw)
}

/** IntArray スタックから取り出した実体を Boolean のパック形式配列として返す。 */
fun McvmMemory.popBooleanArray(): PackedBooleanArray? = popIntArray()?.let { PackedBooleanArray(it) }

/** [value] の実体を IntArray スタックに積む。 */
fun McvmMemory.pushCharArray(value: PackedCharArray?) {
    pushIntArray(value?.raw)
}

/** IntArray スタックから取り出した実体を Char のパック形式配列として返す。 */
fun McvmMemory.popCharArray(): PackedCharArray? = popIntArray()?.let { PackedCharArray(it) }

/** [value] の実体を IntArray スタックに積む。 */
fun McvmMemory.pushByteArray(value: PackedByteArray?) {
    pushIntArray(value?.raw)
}

/** IntArray スタックから取り出した実体を Byte のパック形式配列として返す。 */
fun McvmMemory.popByteArray(): PackedByteArray? = popIntArray()?.let { PackedByteArray(it) }

/** [value] の実体を IntArray スタックに積む。 */
fun McvmMemory.pushShortArray(value: PackedShortArray?) {
    pushIntArray(value?.raw)
}

/** IntArray スタックから取り出した実体を Short のパック形式配列として返す。 */
fun McvmMemory.popShortArray(): PackedShortArray? = popIntArray()?.let { PackedShortArray(it) }

/** [value] の実体を IntArray スタックに積む。 */
fun McvmMemory.pushFloatArray(value: VirtualFloatArray?) {
    pushIntArray(value?.raw)
}

/** IntArray スタックから取り出した実体を Float の Virtual 配列として返す。 */
fun McvmMemory.popFloatArray(): VirtualFloatArray? = popIntArray()?.let { VirtualFloatArray(it) }

/** [value] の実体を LongArray スタックに積む。 */
fun McvmMemory.pushDoubleArray(value: VirtualDoubleArray?) {
    pushLongArray(value?.raw)
}

/** LongArray スタックから取り出した実体を Double の Virtual 配列として返す。 */
fun McvmMemory.popDoubleArray(): VirtualDoubleArray? = popLongArray()?.let { VirtualDoubleArray(it) }

// ---- 配列の作成（要件 11.1, 11.2, 11.4, 11.5） ----
// 作成して返すだけで、どのスタックにも積まない。引数として渡すときは利用者が pushStringArray などで積む。
// 負の要素数は NEGATIVE_ARRAY_SIZE で、スタックは変わらない。

/** 要素数 [size] の Boolean 配列を作り、積まずに返す。 */
fun McvmMemory.createBooleanArray(size: Int): PackedBooleanArray =
    PackedBooleanArray.create(size)

/** 要素数 [size] の Char 配列を作り、積まずに返す。 */
fun McvmMemory.createCharArray(size: Int): PackedCharArray =
    PackedCharArray.create(size)

/** 要素数 [size] の Byte 配列を作り、積まずに返す。 */
fun McvmMemory.createByteArray(size: Int): PackedByteArray =
    PackedByteArray.create(size)

/** 要素数 [size] の Short 配列を作り、積まずに返す。 */
fun McvmMemory.createShortArray(size: Int): PackedShortArray =
    PackedShortArray.create(size)

/** 要素数 [size] の Int 配列を作り、積まずに返す。 */
fun McvmMemory.createIntArray(size: Int): IntArray =
    IntArray(size.requireNonNegativeArraySize())

/** 要素数 [size] の Float 配列を作り、積まずに返す。 */
fun McvmMemory.createFloatArray(size: Int): VirtualFloatArray =
    VirtualFloatArray.create(size)

/** 要素数 [size] の Long 配列を作り、積まずに返す。 */
fun McvmMemory.createLongArray(size: Int): LongArray =
    LongArray(size.requireNonNegativeArraySize())

/** 要素数 [size] の Double 配列を作り、積まずに返す。 */
fun McvmMemory.createDoubleArray(size: Int): VirtualDoubleArray =
    VirtualDoubleArray.create(size)

/** 全要素 null で要素数 [size] の String 配列を作り、積まずに返す。 */
fun McvmMemory.createStringArray(size: Int): StringArray =
    arrayOfNulls<String>(size.requireNonNegativeArraySize())

/** 全要素 null で要素数 [size] の Object 配列を作り、積まずに返す。 */
fun McvmMemory.createObjectArray(size: Int): McvmObjectArray =
    arrayOfNulls<McvmObject>(size.requireNonNegativeArraySize())

/** 負なら Packed / Virtual 配列の `create` と同じ形（index = 要素数、limit = -1）で [MemoryFault.NEGATIVE_ARRAY_SIZE]。 */
private fun Int.requireNonNegativeArraySize(): Int {
    if (this < 0) throw McvmMemoryException(MemoryFault.NEGATIVE_ARRAY_SIZE, null, this, -1)
    return this
}
