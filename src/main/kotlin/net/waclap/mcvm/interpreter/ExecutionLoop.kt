// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.Frame
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 主ループ: 現在フレームの命令を順に実行し、入口フレームの `ret` で Kotlin へ戻る（要件 2.1, 2.2, 2.3, 11.10, 11.13）。
 *
 * 呼び出し前に活性化が入口フレームを作り、[entryDepth] にそのネスト数を渡す。
 * 1 命令の手順は、命令の先頭位置 `instrStart` の記録 → 命令数の計数（要件 16.1, 16.2）→ コード末尾の検査（要件 11.13）→
 * opcode の取り出し → 251 個の定数と未定義（要件 2.3）を持つ第 1 段の `when`。
 * 分岐・呼び出し・復帰・例外が無ければ、オペランドの直後の命令へ進む（要件 2.2）。
 *
 * フレームの関数定義・コード・Long / 文字列プール・アンカーテーブルは、確定後のみの読み出しのたびにフェーズの確認が入るため、
 * フレームの切り替え時（通常関数の呼び出し・`ret`・例外の捕捉）にだけ局所変数へ読み直す。定数・プール・ホルダー・変数リスト・null・複製と破棄・フラグと分岐・`throw` の命令は
 * このループの中で処理し、`try` / `tryend` は `$0` を読んで ExceptionUnwinder へ委ねる（要件 3.1–3.9, 7.5–7.8, 9.1, 9.2, 14.1, 14.2, 14.5, 14.13）。命令群（数値・配列・オブジェクト・文字列・コマンド）は各ファイルの関数へ委ね、
 * このメソッドのバイトコード長を JIT の対象（8000 バイト未満）に保つ。
 *
 * 命令の中で起きた例外は、打ち切り（[McvmInstructionLimitException]）と [Error] を除いて例外オブジェクトにし、
 * ExceptionUnwinder の [unwind] で例外テーブルにより捕捉する（要件 14.3, 14.4, 14.7, 14.8, 15.3）。捕捉されれば
 * ハンドラーのあるフレームの局所状態を読み直して続行し、入口フレームまでに捕捉されなければ [VmThrow] として活性化へ投げる（要件 17.1）。
 *
 * @param entryDepth 入口フレームのネスト数。これより浅くなる `ret` で Kotlin へ戻る。
 * @throws VmThrow 捕捉されない例外が起きたとき。
 * @throws McvmInstructionLimitException 最大命令数に達した後の命令を実行しようとしたとき（要件 16.3）。
 */
internal fun Mcvm.runLoop(entryDepth: Int) {
    val limit = config.maxInstruction
    val entry = requireCurrentFrame()
    var image = entry.image
    var code = image.code
    var longPool = image.longPool
    var stringPool = image.stringPool
    var anchors = image.anchors
    var pc = entry.pc
    var instrStart = pc
    while (true) {
        try {
            while (true) {
                instrStart = pc
                if (instructionCount >= limit) throw McvmInstructionLimitException(limit, this)
                instructionCount++
                if (pc >= code.size) throw endOfCode(code, image, instrStart)
                when (val op = code[pc++].toInt() and 0xFF) {
                    // 定数（要件 3.1）
                    I.PUSH_1 -> {
                        pushInt(readConst1(code, pc, image, instrStart))
                        pc += 1
                    }
                    I.PUSH_2 -> {
                        pushInt(readConst2(code, pc, image, instrStart))
                        pc += 2
                    }
                    I.PUSH_4 -> {
                        pushInt(readConst4(code, pc, image, instrStart))
                        pc += 4
                    }

                    // Long / 文字列プール（要件 3.2, 3.3）。番号はプールのサイズと比べ、範囲外は不正コード（要件 2.4）
                    I.LONG, I.LONG_EX, I.STRING, I.STR_EX -> {
                        val index = if (op == I.LONG || op == I.STRING) {
                            readIndex(code, pc, image, instrStart) { pc += it }
                        } else {
                            readConst4(code, pc, image, instrStart).also { pc += 4 }
                        }
                        if (op == I.LONG || op == I.LONG_EX) {
                            pushLong(longPool[poolIndex(index, longPool.size, LONG_POOL, image, instrStart)])
                        } else {
                            pushString(stringPool[poolIndex(index, stringPool.size, STRING_POOL, image, instrStart)])
                        }
                    }

                    // ホルダー・変数リストの読み書き（要件 3.4–3.7, 3.9）
                    I.POP_L, I.POP_T, I.POP_O, I.POP_IA, I.POP_LA, I.POP_TA, I.POP_OA, I.PUSH_L, I.PUSH_T, I.PUSH_O,
                    I.PUSH_IA, I.PUSH_LA, I.PUSH_TA, I.PUSH_OA, I.STORE, I.LOAD,
                    -> accessLocal(op, readIndex(code, pc, image, instrStart) { pc += it })

                    // null（要件 3.8）
                    I.NULL_T -> pushString(null)
                    I.NULL_O -> pushObject(null)
                    I.NULL_IA -> pushIntArray(null)
                    I.NULL_LA -> pushLongArray(null)
                    I.NULL_TA -> pushStringArray(null)
                    I.NULL_OA -> pushObjectArray(null)

                    // 複製と破棄（要件 9.1, 9.2）。空は STACK_UNDERFLOW → 不正コード、満杯は STACK_OVERFLOW（要件 2.6, 2.7）
                    I.DUP_I -> duplicate(StackType.INT)
                    I.DUP_L -> duplicate(StackType.LONG)
                    I.DUP_T -> duplicate(StackType.STRING)
                    I.DUP_O -> duplicate(StackType.OBJECT)
                    I.DUP_IA -> duplicate(StackType.INT_ARRAY)
                    I.DUP_LA -> duplicate(StackType.LONG_ARRAY)
                    I.DUP_TA -> duplicate(StackType.STRING_ARRAY)
                    I.DUP_OA -> duplicate(StackType.OBJECT_ARRAY)
                    I.DROP_I -> drop(StackType.INT)
                    I.DROP_L -> drop(StackType.LONG)
                    I.DROP_T -> drop(StackType.STRING)
                    I.DROP_O -> drop(StackType.OBJECT)
                    I.DROP_IA -> drop(StackType.INT_ARRAY)
                    I.DROP_LA -> drop(StackType.LONG_ARRAY)
                    I.DROP_TA -> drop(StackType.STRING_ARRAY)
                    I.DROP_OA -> drop(StackType.OBJECT_ARRAY)

                    // フラグ（要件 7.5, 7.8）。フラグは VM 全体で 1 つで、分岐・呼び出し・復帰・捕捉では変えない
                    I.SETF -> flag = popInt() != 0

                    // 分岐（要件 7.6, 7.7）。アンカー番号は分岐するかどうかにかかわらず検査し、範囲外は不正コード（要件 2.4）
                    I.JMP, I.JIF, I.JEL -> {
                        val index = readIndex(code, pc, image, instrStart) { pc += it }
                        val target = anchors[poolIndex(index, anchors.size, ANCHOR_TABLE, image, instrStart)]
                        if (op == I.JMP || flag == (op == I.JIF)) pc = target
                    }

                    // 型付きの比較分岐（`#0` 型インデックス、`$1` アンカー）。フラグは使わない。
                    // アンカー番号は値の取り出しの前に、分岐するかどうかにかかわらず検査する
                    I.JEQ, I.JNE, I.JLT, I.JGE, I.JGT, I.JLE -> {
                        val type = readConst1(code, pc, image, instrStart)
                        pc += 1
                        val index = readIndex(code, pc, image, instrStart) { pc += it }
                        val target = anchors[poolIndex(index, anchors.size, ANCHOR_TABLE, image, instrStart)]
                        if (typedBranchTaken(op, type, image, instrStart)) pc = target
                    }

                    // 型付きの変数の増減（`#0` 型インデックス、`$1` 変数）
                    I.INC, I.DEC -> {
                        val type = readConst1(code, pc, image, instrStart)
                        pc += 1
                        stepVariable(op, type, readIndex(code, pc, image, instrStart) { pc += it }, image, instrStart)
                    }

                    // 例外の送出（要件 14.1, 14.2）
                    I.THROW -> throw throwObject(popObject(), image, instrStart)

                    // 呼び出し（要件 11.1–11.8, 11.11, 11.12, 11.14）。`method` は `$0`、`fun` / `init` は `$0 $1`
                    I.INIT, I.METHOD, I.FUN -> {
                        val index0 = readIndex(code, pc, image, instrStart) { pc += it }
                        val index1 = if (op == I.METHOD) 0 else readIndex(code, pc, image, instrStart) { pc += it }
                        // 通常関数ならフレームが切り替わるので、呼び出し先の局所状態を読み直して先頭から実行する（要件 11.7）。
                        // ネイティブ関数は実行済みで、オペランドの直後から続行する（要件 11.8）
                        val callee = invokeCallee(op, index0, index1, pc, image, instrStart)
                        if (callee != null) {
                            image = callee
                            code = image.code
                            longPool = image.longPool
                            stringPool = image.stringPool
                            anchors = image.anchors
                            pc = 0
                        }
                    }

                    // try / tryend（要件 14.5, 14.13）。記録はフレームの破棄で vm-memory が破棄する（要件 14.15）
                    I.TRY, I.TRYEND -> {
                        val entry = readIndex(code, pc, image, instrStart) { pc += it }
                        if (op == I.TRY) beginTry(image, entry, instrStart) else endTry(image, entry, instrStart)
                    }

                    I.Z2I, I.C2I, I.B2I, I.S2I, I.L2I, I.I2Z, I.I2C, I.I2B, I.I2S, I.I2L, I.I2F, I.I2D, I.L2F, I.L2D,
                    I.F2I, I.F2L, I.F2D, I.D2I, I.D2L, I.D2F, I.IADD, I.ISUB, I.IMUL, I.IDIV, I.IPOW, I.IMIN, I.IMAX,
                    I.IABS, I.INEG, I.ICMP, I.IREM, I.IAND, I.IOR, I.IXOR, I.ISHL, I.ISHR, I.IINV, I.LADD, I.LSUB,
                    I.LMUL, I.LDIV, I.LPOW, I.LMIN, I.LMAX, I.LABS, I.LNEG, I.LCMP, I.LREM, I.LAND, I.LOR, I.LXOR,
                    I.LSHL, I.LSHR, I.LINV, I.FADD, I.FSUB, I.FMUL, I.FDIV, I.FPOW, I.FMIN, I.FMAX, I.FABS, I.FNEG,
                    I.FCMP, I.FISNAN, I.FISPINF, I.FISNINF, I.DADD, I.DSUB, I.DMUL, I.DDIV, I.DPOW, I.DMIN, I.DMAX,
                    I.DABS, I.DNEG, I.DCMP, I.DISNAN, I.DISPINF, I.DISNINF, I.FG, I.FGE, I.FE, I.FNE, I.FL, I.FLE,
                    I.FPOWI, I.DPOWI,
                    -> execNumeric(op, image, instrStart)

                    I.ANEW_Z, I.AGET_Z, I.ASET_Z, I.ASIZE_Z, I.ANEW_C, I.AGET_C, I.ASET_C, I.ASIZE_C, I.ANEW_B, I.AGET_B,
                    I.ASET_B, I.ASIZE_B, I.ANEW_S, I.AGET_S, I.ASET_S, I.ASIZE_S, I.ANEW_I, I.AGET_I, I.ASET_I,
                    I.ASIZE_I, I.ANEW_L, I.AGET_L, I.ASET_L, I.ASIZE_L, I.ANEW_T, I.AGET_T, I.ASET_T, I.ASIZE_T,
                    I.ANEW_O, I.AGET_O, I.ASET_O, I.ASIZE_O,
                    -> execArray(op, image, instrStart)

                    // オブジェクト命令: `$0` を 1 つ取る形式
                    I.OGET_I, I.OGET_L, I.OGET_T, I.OGET_O, I.OGET_IA, I.OGET_LA, I.OGET_TA, I.OGET_OA, I.OSET_I,
                    I.OSET_L, I.OSET_T, I.OSET_O, I.OSET_IA, I.OSET_LA, I.OSET_TA, I.OSET_OA, I.ISINST, I.CHECKCHILD,
                    -> {
                        val index0 = readIndex(code, pc, image, instrStart) { pc += it }
                        execObject(op, index0, 0, image, instrStart)
                    }

                    // オブジェクト命令: `$0 $1` を取る形式（クラスメンバー）
                    I.MGET_I, I.MGET_L, I.MGET_T, I.MGET_O, I.MGET_IA, I.MGET_LA, I.MGET_TA, I.MGET_OA, I.MSET_I,
                    I.MSET_L, I.MSET_T, I.MSET_O, I.MSET_IA, I.MSET_LA, I.MSET_TA, I.MSET_OA,
                    -> {
                        val index0 = readIndex(code, pc, image, instrStart) { pc += it }
                        val index1 = readIndex(code, pc, image, instrStart) { pc += it }
                        execObject(op, index0, index1, image, instrStart)
                    }

                    // オブジェクト命令: オペランドなし
                    I.ISNULL, I.OEQ, I.ISNULL_T, I.ISNULL_IA, I.ISNULL_LA, I.ISNULL_TA, I.ISNULL_OA,
                    -> execObject(op, 0, 0, image, instrStart)

                    I.TADD, I.C2T, I.I2T, I.L2T, I.F2T, I.D2T, I.GETC, I.SUBSTR, I.STRLEN, I.STR2ARRAY, I.ARRAY2STR,
                    I.TCMP,
                    -> execString(op, image, instrStart)

                    I.RUN, I.EVAL, I.SRUN, I.SEVAL -> execCommand(op, 0, image, instrStart)

                    I.RUND, I.EVALD, I.RUNALL, I.SRUND, I.SEVALD, I.SRUNALL -> {
                        val index = readIndex(code, pc, image, instrStart) { pc += it }
                        execCommand(op, index, image, instrStart)
                    }

                    // source の反復（vm-source-instructions 要件 1.1, 1.2, 3.1, 3.2, 4.1）。
                    // src_next のアンカー番号は、分岐するかどうかにかかわらず、source スタックを変える前に検査する
                    I.SRC_WITH -> execSourceWith(op, 0, image, instrStart)

                    I.SRC_WITHD -> {
                        val index = readIndex(code, pc, image, instrStart) { pc += it }
                        execSourceWith(op, index, image, instrStart)
                    }

                    I.SRC_NEXT -> {
                        val index = readIndex(code, pc, image, instrStart) { pc += it }
                        val target = anchors[poolIndex(index, anchors.size, ANCHOR_TABLE, image, instrStart)]
                        if (!advanceSource(image, instrStart)) pc = target
                    }

                    I.SRC_POP -> popSourceIteration(image, instrStart)

                    I.RET -> {
                        // フレームの破棄でそのフレームの try の記録も破棄される（要件 14.15）
                        destroyFrame()
                        if (frameDepth < entryDepth) return // 入口フレームの ret で Kotlin へ戻る（要件 11.10）
                        val caller = requireCurrentFrame()
                        image = caller.image
                        code = image.code
                        longPool = image.longPool
                        stringPool = image.stringPool
                        anchors = image.anchors
                        pc = caller.pc // 呼び出し元の戻り先から続行する（要件 11.9）
                    }

                    else -> throw unknownOpcode(op, image, instrStart)
                }
            }
        } catch (e: Throwable) {
            // 捕捉したら、ハンドラーのあるフレームの局所状態を読み直して続行する（要件 14.4, 14.7）
            catchFault(e, image, instrStart, entryDepth)
            val frame = requireCurrentFrame()
            image = frame.image
            code = image.code
            longPool = image.longPool
            stringPool = image.stringPool
            anchors = image.anchors
            pc = frame.pc
        }
    }
}

/**
 * 主ループで起きた例外 [e] を例外オブジェクトにして [unwind] へ渡す（要件 14.8, 15.3, 17.1）。
 *
 * 打ち切り（[McvmInstructionLimitException]）と [Error] は変換も捕捉もせずに投げ直す（要件 14.9, 16.3）。
 * 捕捉されれば戻り、現在のフレームの `pc` がハンドラーの位置になっている。捕捉されずに入口フレームに達したら、
 * 伝播させる例外オブジェクトを [VmThrow] で活性化へ投げる。
 *
 * @param image 例外が起きたフレームの関数定義。
 * @param instrStart 例外を起こした命令の先頭位置。
 */
private fun Mcvm.catchFault(e: Throwable, image: FrameImage, instrStart: Int, entryDepth: Int) {
    if (e is McvmInstructionLimitException || e is Error) throw e
    val uncaught = unwind(toVmException(e, image, instrStart), instrStart, entryDepth) ?: return
    throw if (e is VmThrow && e.exception === uncaught) e else VmThrow(uncaught)
}

/** 番号の範囲外の不正コード例外のメッセージに使うアンカーテーブルの名前。 */
private const val ANCHOR_TABLE = "anchor table"

/** プール番号の範囲外の不正コード例外のメッセージに使う Long プールの名前。 */
private const val LONG_POOL = "long pool"

/** プール番号の範囲外の不正コード例外のメッセージに使う文字列プールの名前。 */
private const val STRING_POOL = "string pool"

/**
 * `throw` で取り出した [obj] を例外として送出するための [VmThrow] を返す（要件 14.1, 14.2, 17.2）。
 *
 * 任意のクラスのオブジェクトをそのまま送出し、最初の発生位置をこの `throw`（[function] の [instrStart]）として記録する。
 * 同じオブジェクトを再び `throw` した場合も新たな送出として位置を更新する（`VmThrow` が新たに作られたときだけ更新する規則）。
 * [obj] が null なら代わりに null 参照の組み込み例外を作る（位置の記録は [newException] が行う）。
 */
private fun Mcvm.throwObject(obj: McvmObject?, function: McvmFunction, instrStart: Int): VmThrow {
    if (obj == null) {
        return VmThrow(newException(BuiltinExceptionKind.NULL_POINTER, "null object at throw", function, instrStart))
    }
    originFunction = function
    originPc = instrStart
    return VmThrow(obj)
}

/**
 * [index] がサイズ [size] のプール・アンカーテーブルの範囲内ならそのまま返し、範囲外（負の値を含む）なら不正コード例外を投げる（要件 2.4）。
 *
 * @param pool メッセージに含めるプール・テーブルの名前。
 */
private fun Mcvm.poolIndex(index: Int, size: Int, pool: String, function: McvmFunction, instrStart: Int): Int {
    if (index in 0 until size) return index
    throw VmThrow(
        newException(
            BuiltinExceptionKind.INVALID_CODE,
            "$pool index $index out of range for size $size",
            function,
            instrStart,
        ),
    )
}

/**
 * ホルダー・変数リストを読み書きする命令 [op] を、解読済みの番号 [index] で実行する（要件 3.4–3.7）。
 *
 * 主ループのバイトコード長を抑えるため、`$0` の解読をまとめてからここへ委ねる。
 * 範囲外の番号は vm-memory のアクセサが `LOCAL_INDEX_OUT_OF_RANGE` を通知し、変換表で不正コードになる（要件 3.9）。
 * `pop_*` は書き込みの後に [index] を Int スタックに積む（要件 3.4）。
 * `push_*` は変数リストの [index] 番の値をホルダーの番号として読む（`lH[Var[$0]]`。要件 3.5）。
 */
private fun Mcvm.accessLocal(op: Int, index: Int) {
    when (op) {
        I.POP_L -> longHolder[index] = popLong()
        I.POP_T -> stringHolder[index] = popString()
        I.POP_O -> objectHolder[index] = popObject()
        I.POP_IA -> intArrayHolder[index] = popIntArray()
        I.POP_LA -> longArrayHolder[index] = popLongArray()
        I.POP_TA -> stringArrayHolder[index] = popStringArray()
        I.POP_OA -> objectArrayHolder[index] = popObjectArray()
        I.PUSH_L -> pushLong(longHolder[vars[index]])
        I.PUSH_T -> pushString(stringHolder[vars[index]])
        I.PUSH_O -> pushObject(objectHolder[vars[index]])
        I.PUSH_IA -> pushIntArray(intArrayHolder[vars[index]])
        I.PUSH_LA -> pushLongArray(longArrayHolder[vars[index]])
        I.PUSH_TA -> pushStringArray(stringArrayHolder[vars[index]])
        I.PUSH_OA -> pushObjectArray(objectArrayHolder[vars[index]])
        I.STORE -> vars[index] = popInt()
        I.LOAD -> pushInt(vars[index])
        else -> error("not a holder instruction: $op")
    }
    if (op in I.POP_L..I.POP_OA) pushInt(index) // pop_l〜pop_oa は書き込んだ番号を積む
}

/** 現在のフレーム。活性化がフレームを作ってから呼ぶため、無ければ内部の不整合として [IllegalStateException]。 */
private fun Mcvm.requireCurrentFrame(): Frame = checkNotNull(currentFrame) { "no current frame in the execution loop" }

/** フレームの関数定義。フレームを作るのは通常関数だけのため、それ以外は内部の不整合として [IllegalStateException]。 */
private val Frame.image: FrameImage
    get() = checkNotNull(layout as? FrameImage) { "frame layout is not a normal function: $layout" }

/** `ret` を実行せずにコードの末尾に達した場合の不正コード例外（要件 11.13）。 */
private fun Mcvm.endOfCode(code: ByteArray, function: McvmFunction, instrStart: Int): VmThrow = VmThrow(
    newException(
        BuiltinExceptionKind.INVALID_CODE,
        "reached end of code without ret: pc $instrStart, code size ${code.size}",
        function,
        instrStart,
    ),
)

/** 未定義の opcode の不正コード例外（要件 2.3）。 */
private fun Mcvm.unknownOpcode(op: Int, function: McvmFunction, instrStart: Int): VmThrow = VmThrow(
    newException(BuiltinExceptionKind.INVALID_CODE, "unknown opcode 0x%02X".format(op), function, instrStart),
)
