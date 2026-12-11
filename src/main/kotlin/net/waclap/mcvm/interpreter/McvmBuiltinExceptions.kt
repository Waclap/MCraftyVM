// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmInstance
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.MethodSignature
import net.waclap.mcvm.model.getString
import net.waclap.mcvm.model.set

/**
 * VM に登録された組み込み例外クラスの参照と生成（要件 15.1, 15.2, 15.6–15.8, 18.10）。
 *
 * [Mcvm] の作成時に、登録段階のまま利用者のクラスより先に、[BuiltinExceptionKind] の宣言順で 12 クラスを登録する。
 * 確定は利用者の `confirm()` で利用者のクラスとまとめて行われる（要件 18.10）。
 * 基底クラスはフィールド 0 にメッセージ（String）を、クラス初期化失敗のクラスはフィールド 1 に原因（Object）を持つ（要件 15.1）。
 * 各クラスにはメッセージなし `()` とメッセージ指定 `(T)` のネイティブのコンストラクターを登録する（要件 15.8）。
 */
class McvmBuiltinExceptions internal constructor(vm: Mcvm) {
    private val classes: Array<McvmClass>

    /** メッセージ指定のコンストラクター `(T)` のシグネチャ。作成時に一度だけ intern する（送出のたびに文字列を解析しない）。 */
    internal val messageConstructor: MethodSignature = vm.signature("(T)")

    /** メッセージなしのコンストラクター `()` のシグネチャ。作成時に一度だけ intern する（送出のたびに文字列を解析しない）。 */
    internal val noMessageConstructor: MethodSignature = vm.signature("()")

    init {
        val base = vm.createClass(BuiltinExceptionKind.BASE.className, fieldSize = 1)
        classes = Array(BuiltinExceptionKind.entries.size) { ordinal ->
            when (val kind = BuiltinExceptionKind.entries[ordinal]) {
                BuiltinExceptionKind.BASE -> base
                BuiltinExceptionKind.CLASS_INIT -> vm.createClass(kind.className, parent = base, fieldSize = 1)
                else -> vm.createClass(kind.className, parent = base)
            }
        }
        for (cls in classes) cls.addConstructors()
    }

    /** 組み込み例外の基底クラス。言語実装者は `createClass(name, parent = vm.builtins.base)` で独自の例外を作れる（要件 15.6）。 */
    val base: McvmClass get() = classes[BuiltinExceptionKind.BASE.ordinal]

    /** [kind] の組み込み例外クラス（要件 15.6）。 */
    operator fun get(kind: BuiltinExceptionKind): McvmClass = classes[kind.ordinal]

    /**
     * [obj] のメッセージ（要件 15.1）。基底クラスの子孫のインスタンスならフィールド 0 の値、そうでなければ null。
     */
    fun messageOf(obj: McvmObject): String? {
        val instance = obj as? McvmInstance ?: return null
        if (!(instance.mcvmClass isChildOf base)) return null
        return instance.getString(MESSAGE_FIELD)
    }

    /**
     * [kind] の組み込み例外のオブジェクトを作り、[message] を設定して返す（確保は例外発生時のみ）。
     *
     * [message] が null なら、フィールド 0 は null のままにする（メッセージなし）。
     */
    internal fun create(kind: BuiltinExceptionKind, message: String?): McvmObject {
        val obj = this[kind].newInstance()
        obj[MESSAGE_FIELD] = message
        return obj
    }

    /** [kind] の組み込み例外のオブジェクトを作り、[message] と原因 [cause] を設定して返す（[BuiltinExceptionKind.CLASS_INIT] 用）。 */
    internal fun create(kind: BuiltinExceptionKind, message: String, cause: McvmObject?): McvmObject {
        val obj = create(kind, message)
        obj[CAUSE_FIELD] = cause
        return obj
    }

    /**
     * メッセージなし `()` とメッセージ指定 `(T)` のネイティブのコンストラクターを登録する（要件 15.8）。
     *
     * `()` はレシーバーを取り出すだけ、`(T)` はメッセージ、レシーバーの順に取り出してレシーバーのフィールド 0 に設定する。
     */
    private fun McvmClass.addConstructors() {
        createNativeFun("()").setProcess { vm -> vm.popObject() }
        createNativeFun("(T)").setProcess(::constructWithMessage)
    }

    private fun constructWithMessage(vm: McvmModel) {
        val message = vm.popString()
        val receiver = checkNotNull(vm.popObject()) { "receiver of builtin exception constructor is null" }
        receiver[MESSAGE_FIELD] = message
    }

    private companion object {
        /** 基底クラスのメッセージのフィールド番号。 */
        const val MESSAGE_FIELD = 0

        /** クラス初期化失敗のクラスの原因のフィールド番号。 */
        const val CAUSE_FIELD = 1
    }
}
