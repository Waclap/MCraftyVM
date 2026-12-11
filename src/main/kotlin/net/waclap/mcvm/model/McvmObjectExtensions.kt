// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.McvmObjectArray
import net.waclap.mcvm.memory.StringArray

/*
 * McvmObject への利用者向け操作（要件 3.2–3.4, 4.3–4.8）。
 *
 * 対象は McvmInstance に限り、それ以外の McvmObject には FOREIGN_OBJECT を通知する。
 * どの操作も結果を型別スタックに積まず、戻り値（または異常）としてだけ返す（要件 4.8）。
 * フィールドの範囲外は FIELD_INDEX_OUT_OF_RANGE で何も変更せず（要件 4.5, 13.4）、
 * 参照型の読み出しで別の参照型の値があれば FIELD_TYPE_MISMATCH を通知する（要件 4.6）。
 * null を書くときはオーバーロードを型で選ぶ（`obj[0] = null as String?`）。
 */

/** このオブジェクトを [McvmInstance] として返す。そうでなければ FOREIGN_OBJECT を通知する。 */
private fun McvmObject.asInstance(): McvmInstance =
    this as? McvmInstance ?: throw McvmModelException(ModelFault.FOREIGN_OBJECT, null, null, -1)

/** オブジェクトの実行時クラス（要件 4.7）。 */
val McvmObject.mcvmClass: McvmClass
    get() = asInstance().mcvmClass

/** オブジェクトの実行時クラスが [clazz] 自身またはその子孫なら true（要件 3.2）。 */
infix fun McvmObject.isinst(clazz: McvmClass): Boolean = asInstance().mcvmClass isChildOf clazz

/**
 * オブジェクトが [clazz] にキャストできるか検査する（要件 3.3, 3.4）。
 *
 * 成功時は何も変更せずに戻る。失敗時は実行時クラスとキャスト先を持つ CLASS_CAST を通知する。
 */
fun McvmObject.checkCast(clazz: McvmClass) {
    val runtimeClass = asInstance().mcvmClass
    if (!(runtimeClass isChildOf clazz)) {
        throw McvmModelException(ModelFault.CLASS_CAST, runtimeClass, null, -1, target = clazz)
    }
}

/**
 * このオブジェクトに対する呼び出しの入口（要件 9.5, 12.2–12.7, 15.12）。
 *
 * フェーズを検査してから、実行時クラスから [McvmModel.resolveVirtual] で解決した関数の実行を、レシーバー数 1 で VM に依頼する（要件 12.6）。
 * 呼び出し側がこのオブジェクトをレシーバーとして Object 型の引数の直下に事前に積んでいることを前提とし、
 * レシーバー・引数・戻り値を積み下ろししない（要件 12.5, 12.7）。初期化状態は読み書きしない（要件 15.12）。
 *
 * @throws IllegalStateException 確定フェーズでないとき。解決も実行の依頼もしない（要件 12.3）。
 * @throws McvmModelException クラスモデルのインスタンスでないとき [ModelFault.FOREIGN_OBJECT]、
 *   呼び出し先が無いとき [ModelFault.METHOD_NOT_FOUND]。実行を依頼しない（要件 12.4）。
 */
operator fun McvmObject.invoke(signature: MethodSignature) {
    val vm = mcvmClass.vm
    vm.requireConfirmed("invoke")
    vm.invoke(vm.resolveVirtual(this, signature), 1)
}

/**
 * 文字列の [signature] を解析・intern してから、[invoke] と同じ規則で呼び出す（要件 12.2–12.4）。
 *
 * フェーズの検査を解析より先に行う。
 *
 * @throws IllegalStateException 確定フェーズでないとき。解析も解決も実行の依頼もしない（要件 12.3）。
 * @throws McvmDefinitionException [signature] が不正なとき（予約シグネチャを含む）[DefinitionError.INVALID_SIGNATURE]。実行を依頼しない（要件 12.4, 15.7）。
 * @throws McvmModelException [McvmObject.invoke] と同じ。
 */
operator fun McvmObject.invoke(signature: String) {
    val vm = mcvmClass.vm
    vm.requireConfirmed("invoke")
    invoke(vm.signature(signature))
}

/** フィールド [index] に Int を書く（要件 4.3）。 */
operator fun McvmObject.set(index: Int, value: Int) =
    asInstance().run { fieldLongs.writeInt(index, value, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] に Long を書く（要件 4.3）。 */
operator fun McvmObject.set(index: Int, value: Long) =
    asInstance().run { fieldLongs.writeLong(index, value, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] に String を書く（要件 4.3）。 */
operator fun McvmObject.set(index: Int, value: String?) =
    asInstance().run { fieldRefs.writeRef(index, value, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] に Object を書く（要件 4.3）。 */
operator fun McvmObject.set(index: Int, value: McvmObject?) =
    asInstance().run { fieldRefs.writeRef(index, value, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] に IntArray を書く（要件 4.3）。 */
operator fun McvmObject.set(index: Int, value: IntArray?) =
    asInstance().run { fieldRefs.writeRef(index, value, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] に LongArray を書く（要件 4.3）。 */
operator fun McvmObject.set(index: Int, value: LongArray?) =
    asInstance().run { fieldRefs.writeRef(index, value, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] に StringArray を書く（要件 4.3）。 */
operator fun McvmObject.set(index: Int, value: StringArray?) =
    asInstance().run { fieldRefs.writeRef(index, value, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] に ObjectArray を書く（要件 4.3）。 */
operator fun McvmObject.set(index: Int, value: McvmObjectArray?) =
    asInstance().run { fieldRefs.writeRef(index, value, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] を Int として読む（Long セルの下位 32 ビット。要件 4.3, 4.4）。 */
fun McvmObject.getInt(index: Int): Int =
    asInstance().run { fieldLongs.readInt(index, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] を Long として読む（要件 4.3, 4.4）。 */
fun McvmObject.getLong(index: Int): Long =
    asInstance().run { fieldLongs.readLong(index, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] を String として読む（要件 4.3, 4.4, 4.6）。 */
fun McvmObject.getString(index: Int): String? =
    asInstance().run { fieldRefs.readString(index, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] を Object として読む（要件 4.3, 4.4, 4.6）。 */
fun McvmObject.getObject(index: Int): McvmObject? =
    asInstance().run { fieldRefs.readObject(index, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] を IntArray として読む（要件 4.3, 4.4, 4.6）。 */
fun McvmObject.getIntArray(index: Int): IntArray? =
    asInstance().run { fieldRefs.readIntArray(index, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] を LongArray として読む（要件 4.3, 4.4, 4.6）。 */
fun McvmObject.getLongArray(index: Int): LongArray? =
    asInstance().run { fieldRefs.readLongArray(index, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] を StringArray として読む（ObjectArray とは区別する。要件 4.3, 4.4, 4.6）。 */
fun McvmObject.getStringArray(index: Int): StringArray? =
    asInstance().run { fieldRefs.readStringArray(index, SlotKind.FIELD, mcvmClass) }

/** フィールド [index] を ObjectArray として読む（StringArray とは区別する。要件 4.3, 4.4, 4.6）。 */
fun McvmObject.getObjectArray(index: Int): McvmObjectArray? =
    asInstance().run { fieldRefs.readObjectArray(index, SlotKind.FIELD, mcvmClass) }
