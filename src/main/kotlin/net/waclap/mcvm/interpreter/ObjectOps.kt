// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.model.ClassInitState
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.checkCast
import net.waclap.mcvm.model.getInt
import net.waclap.mcvm.model.getIntArray
import net.waclap.mcvm.model.getLong
import net.waclap.mcvm.model.getLongArray
import net.waclap.mcvm.model.getObject
import net.waclap.mcvm.model.getObjectArray
import net.waclap.mcvm.model.getString
import net.waclap.mcvm.model.getStringArray
import net.waclap.mcvm.model.isinst
import net.waclap.mcvm.model.set
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * オブジェクト・クラスメンバー命令（フィールド・メンバーの読み書き、null・同一性・型の判定）を実行する（要件 10.1–10.12, 21.1）。
 *
 * 主ループの第 1 段の `when` から委ねられる第 2 段。オペランドは主ループが形式どおりに解読して渡す
 * （`oget_*` / `oset_*` / `isinst` / `checkchild` は [index0] のみ、`mget_*` / `mset_*` は [index0] と [index1]、
 * `isnull` 系・`oeq` はどちらも 0）。クラスシグネチャプールは命令ごとに [function] から読む（確定後のみの読み出しのフェーズ確認 1 回。
 * 主ループを大きくしないため）。どの命令も値を作らず、確保しない（要件 2.8）。
 *
 * フィールド・メンバーの番号の範囲外と、参照型の読み出しでの型の不一致は vm-class-model が異常を通知し、
 * 主ループの変換表で不正コードになる（要件 10.6）。どちらも値を変更しない。
 *
 * @param op 実行する命令の opcode。
 * @param index0 1 つ目のオペランド `$0`（無ければ 0）。
 * @param index1 2 つ目のオペランド `$1`（無ければ 0）。
 * @param function 実行中の関数（プールの参照と発生位置の記録に使う）。
 * @param instrStart 命令の先頭位置（発生位置の記録に使う）。
 * @throws VmThrow 命令が例外で終了したとき（null 参照・不正コード・キャスト失敗・クラス初期化失敗）。
 * @throws McvmInstructionLimitException クラス初期化子の実行中に打ち切られたとき（要件 21.9）。
 */
internal fun Mcvm.execObject(op: Int, index0: Int, index1: Int, function: FrameImage, instrStart: Int) {
    when (op) {
        in I.OGET_I..I.OSET_OA -> accessField(op, index0, function, instrStart)
        in I.MGET_I..I.MSET_OA -> accessMember(op, initializedClassAt(function, index0, instrStart), index1)
        // null 判定（要件 10.7, 10.12）
        I.ISNULL -> pushInt((popObject() == null).toInt())
        I.ISNULL_T -> pushInt((popString() == null).toInt())
        I.ISNULL_IA -> pushInt((popIntArray() == null).toInt())
        I.ISNULL_LA -> pushInt((popLongArray() == null).toInt())
        I.ISNULL_TA -> pushInt((popStringArray() == null).toInt())
        I.ISNULL_OA -> pushInt((popObjectArray() == null).toInt())
        // 同一性判定（要件 10.11）。どちらも null の場合も同一とする
        I.OEQ -> {
            val a = popObject()
            val b = popObject()
            pushInt((a === b).toInt())
        }
        // インスタンス判定（要件 10.8）。null は 0
        I.ISINST -> {
            val cls = classAt(function, index0, instrStart)
            val obj = popObject()
            pushInt((obj != null && obj isinst cls).toInt())
        }
        // キャスト検査（要件 10.9, 10.10）。null は通し、失敗は vm-class-model の CLASS_CAST → キャスト失敗
        I.CHECKCHILD -> {
            val cls = classAt(function, index0, instrStart)
            popObject()?.checkCast(cls)
        }
        else -> error("not an object instruction: $op")
    }
}

/**
 * `oget_*` / `oset_*` を実行する（要件 10.1, 10.2, 10.5）。
 *
 * どちらも最初に Object スタックからオブジェクトを取り出し、null ならフィールドに触れずに null 参照にする。
 * `oset_*` は null の検査の後で値を取り出す（オブジェクト → 値の順。null では値は取り出されずに残る）。
 */
private fun Mcvm.accessField(op: Int, index: Int, function: McvmFunction, instrStart: Int) {
    val obj = popObject() ?: throw nullObject(op, function, instrStart)
    when (op) {
        I.OGET_I -> pushInt(obj.getInt(index))
        I.OGET_L -> pushLong(obj.getLong(index))
        I.OGET_T -> pushString(obj.getString(index))
        I.OGET_O -> pushObject(obj.getObject(index))
        I.OGET_IA -> pushIntArray(obj.getIntArray(index))
        I.OGET_LA -> pushLongArray(obj.getLongArray(index))
        I.OGET_TA -> pushStringArray(obj.getStringArray(index))
        I.OGET_OA -> pushObjectArray(obj.getObjectArray(index))
        I.OSET_I -> obj[index] = popInt()
        I.OSET_L -> obj[index] = popLong()
        I.OSET_T -> obj[index] = popString()
        I.OSET_O -> obj[index] = popObject()
        I.OSET_IA -> obj[index] = popIntArray()
        I.OSET_LA -> obj[index] = popLongArray()
        I.OSET_TA -> obj[index] = popStringArray()
        I.OSET_OA -> obj[index] = popObjectArray()
        else -> error("not a field instruction: $op")
    }
}

/** 初期化済みのクラス [cls] に対して `mget_*` / `mset_*` を実行する（要件 10.3, 10.4）。 */
private fun Mcvm.accessMember(op: Int, cls: McvmClass, index: Int) {
    when (op) {
        I.MGET_I -> pushInt(cls.getInt(index))
        I.MGET_L -> pushLong(cls.getLong(index))
        I.MGET_T -> pushString(cls.getString(index))
        I.MGET_O -> pushObject(cls.getObject(index))
        I.MGET_IA -> pushIntArray(cls.getIntArray(index))
        I.MGET_LA -> pushLongArray(cls.getLongArray(index))
        I.MGET_TA -> pushStringArray(cls.getStringArray(index))
        I.MGET_OA -> pushObjectArray(cls.getObjectArray(index))
        I.MSET_I -> cls[index] = popInt()
        I.MSET_L -> cls[index] = popLong()
        I.MSET_T -> cls[index] = popString()
        I.MSET_O -> cls[index] = popObject()
        I.MSET_IA -> cls[index] = popIntArray()
        I.MSET_LA -> cls[index] = popLongArray()
        I.MSET_TA -> cls[index] = popStringArray()
        I.MSET_OA -> cls[index] = popObjectArray()
        else -> error("not a member instruction: $op")
    }
}

/**
 * クラスシグネチャプールの [index] 番のクラスを、初期化を確認してから返す（要件 21.1, 21.5）。
 *
 * メンバーの読み書き（と値の取り出し）より前に初期化子を実行する。確認は参照比較 1 回で、
 * 初期化済みでないときだけ [ensureInitialized] を呼ぶ。失敗はこの命令の位置のクラス初期化失敗になる（要件 21.7, 21.8）。
 */
private fun Mcvm.initializedClassAt(function: FrameImage, index: Int, instrStart: Int): McvmClass {
    val cls = classAt(function, index, instrStart)
    if (cls.initState !== ClassInitState.INITIALIZED) ensureInitialized(cls, function, instrStart)
    return cls
}

/** クラスシグネチャプールの [index] 番のクラス。範囲外は不正コード（ExecutionLoop の範囲検査と同じ文言。要件 2.4）。 */
private fun Mcvm.classAt(function: FrameImage, index: Int, instrStart: Int): McvmClass {
    val pool = function.classPool
    if (index !in pool.indices) {
        throw VmThrow(
            newException(
                BuiltinExceptionKind.INVALID_CODE,
                "$CLASS_POOL index $index out of range for size ${pool.size}",
                function,
                instrStart,
            ),
        )
    }
    return pool[index]
}

/** `oget_*` / `oset_*` のオブジェクトが null のときの null 参照の例外（要件 10.5）。 */
private fun Mcvm.nullObject(op: Int, function: McvmFunction, instrStart: Int): VmThrow = VmThrow(
    newException(
        BuiltinExceptionKind.NULL_POINTER,
        "null object at ${McvmInstructionSet.nameOf(op)}",
        function,
        instrStart,
    ),
)

/** 判定の結果を Int スタックに積む値（真なら 1、偽なら 0）にする。 */
private fun Boolean.toInt(): Int = if (this) 1 else 0

/** 範囲外の不正コード例外のメッセージに使うクラスシグネチャプールの名前。 */
private const val CLASS_POOL = "class pool"
