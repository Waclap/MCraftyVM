// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.model.McvmFunction

/*
 * オペランド `$n` と `#n$k` をコード配列から読む（要件 1.1–1.7）。
 *
 * pc の受け渡しは呼び出し側の局所変数で行う。`$n` は幅が 1 か 2 で変わるため、読んだ幅を [readIndex] の
 * `advance` に渡して呼び出し側に進めさせ、定数は幅が固定のため呼び出し側が幅を足す。
 * どの関数も `inline` で展開し、確保もボクシングもしない。
 *
 * 読み出しがコードの末尾を越えるときは不正コードの組み込み例外（[BuiltinExceptionKind.INVALID_CODE]）を
 * [VmThrow] で送出する（要件 1.7）。発生位置として、呼び出し側は現在の関数 `function` と命令の先頭位置
 * `instrStart` を渡す（省くと発生位置は null / -1 になる）。
 */

/** `$n` の 2 バイト形式を示す 1 バイト目の最上位ビット（要件 1.2）。 */
private const val LONG_INDEX_FLAG = 0x80

/**
 * [pc] から可変長インデックス `$n` を読み、読んだバイト数（1 または 2）を [advance] に渡す。
 *
 * 1 バイト目の最上位ビットが 0 ならその値（0〜0x7F、1 バイト。要件 1.1）、1 なら最上位ビットを除いた値を上位、
 * 続く 1 バイトを下位とするビッグエンディアンの値（0〜0x7FFF、2 バイト。要件 1.2）を返す。
 *
 * @throws VmThrow 読み出しがコードの末尾を越えるとき（不正コード。要件 1.7）。
 */
internal inline fun Mcvm.readIndex(
    code: ByteArray,
    pc: Int,
    function: McvmFunction? = null,
    instrStart: Int = -1,
    advance: (Int) -> Unit,
): Int {
    if (pc >= code.size) throw operandPastEnd(code, pc, function, instrStart)
    val b0 = code[pc].toInt() and 0xFF
    if (b0 and LONG_INDEX_FLAG == 0) {
        advance(1)
        return b0
    }
    if (pc + 1 >= code.size) throw operandPastEnd(code, pc + 1, function, instrStart)
    advance(2)
    return ((b0 and 0x7F) shl 8) or (code[pc + 1].toInt() and 0xFF)
}

/**
 * [pc] から 1 バイト定数 `#n`（`#n$1`）を符号なし（0〜255）で読む（要件 1.3）。呼び出し側は 1 進める。
 *
 * @throws VmThrow 読み出しがコードの末尾を越えるとき（不正コード。要件 1.7）。
 */
internal inline fun Mcvm.readConst1(code: ByteArray, pc: Int, function: McvmFunction? = null, instrStart: Int = -1): Int {
    if (pc >= code.size) throw operandPastEnd(code, pc, function, instrStart)
    return code[pc].toInt() and 0xFF
}

/**
 * [pc] から 2 バイト定数 `#n$2` をビッグエンディアンの符号なし（0〜65535）で読む（要件 1.4）。呼び出し側は 2 進める。
 *
 * @throws VmThrow 読み出しがコードの末尾を越えるとき（不正コード。要件 1.7）。
 */
internal inline fun Mcvm.readConst2(code: ByteArray, pc: Int, function: McvmFunction? = null, instrStart: Int = -1): Int {
    if (pc + 1 >= code.size) throw operandPastEnd(code, pc + 1, function, instrStart)
    return ((code[pc].toInt() and 0xFF) shl 8) or (code[pc + 1].toInt() and 0xFF)
}

/**
 * [pc] から 4 バイト定数 `#n$4` をビッグエンディアンの符号付き 32 ビット整数で読む（要件 1.5）。呼び出し側は 4 進める。
 *
 * @throws VmThrow 読み出しがコードの末尾を越えるとき（不正コード。要件 1.7）。
 */
internal inline fun Mcvm.readConst4(code: ByteArray, pc: Int, function: McvmFunction? = null, instrStart: Int = -1): Int {
    if (pc + 3 >= code.size) throw operandPastEnd(code, pc + 3, function, instrStart)
    return ((code[pc].toInt() and 0xFF) shl 24) or
        ((code[pc + 1].toInt() and 0xFF) shl 16) or
        ((code[pc + 2].toInt() and 0xFF) shl 8) or
        (code[pc + 3].toInt() and 0xFF)
}

/**
 * コード末尾を越えた読み出し（位置 [position]）の不正コード例外を作る（要件 1.7）。
 *
 * 例外経路の処理を展開先に持ち込まないよう、inline にしない。
 */
@PublishedApi
internal fun Mcvm.operandPastEnd(code: ByteArray, position: Int, function: McvmFunction?, instrStart: Int): VmThrow =
    VmThrow(
        newException(
            BuiltinExceptionKind.INVALID_CODE,
            "operand read past end of code: position $position, code size ${code.size}",
            function,
            instrStart,
        ),
    )
