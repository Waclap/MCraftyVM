// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmInstance
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.McvmModelException

/**
 * [exception] をこの VM の例外として送出する（vm-native-throw 要件 1.1–1.3）。
 *
 * オブジェクトは作り直さずにそのまま送出する。クラスは問わない（組み込み例外の基底の子孫でなくてよい。`throw` 命令と同じ）。
 * ネイティブ関数の処理の中で呼ぶと、そのネイティブ関数を呼んだ命令の位置で発生した例外として、呼び出し元の例外テーブルで
 * 捕捉される。VM が実行中でなければ、発生位置が不明な [McvmRuntimeException] を直接投げる（要件 5.4）。
 *
 * 戻り値の型は `Nothing` なので、`vm.popObject() ?: vm.throwException(...)` のように式の中で使える。
 *
 * @throws IllegalArgumentException この VM が MCrafty VM でない（クラスモデルだけの VM）とき（要件 6.1）、
 *   または [exception] が別の VM に登録されたクラスのオブジェクトのとき（要件 6.2）。拒否するときはスタックを変えない。
 */
fun McvmModel.throwException(exception: McvmObject): Nothing {
    val vm = requireMcvm()
    vm.requireOwnObject(exception)
    vm.raise(exception)
}

/**
 * [kind] の組み込み例外を新しく作り、[message]（null ならメッセージなし）をメッセージフィールドに設定して送出する
 * （vm-native-throw 要件 2.1–2.3）。基底クラス（[BuiltinExceptionKind.BASE]）を含む、すべての種類を指定できる。
 *
 * 発生位置・捕捉の規則・実行中でないときの扱いは、例外オブジェクトを指定する形と同じ。
 *
 * @throws IllegalArgumentException この VM が MCrafty VM でない（クラスモデルだけの VM）とき（要件 6.1）。
 */
fun McvmModel.throwException(kind: BuiltinExceptionKind, message: String? = null): Nothing {
    val vm = requireMcvm()
    vm.raise(vm.builtins.create(kind, message))
}

/**
 * [clazz] の例外を、[message] が null でなければメッセージ指定 `(T)`、null ならメッセージなし `()` のコンストラクターで作って送出する
 * （vm-native-throw 要件 3.1, 3.2）。コンストラクターは親から継承しない（`init` 命令と同じく、[clazz] 自身のものだけを使う）。
 *
 * 発生位置・捕捉の規則・実行中でないときの扱いは、例外オブジェクトを指定する形と同じ。
 * コンストラクターの実行から出た例外（VM の例外・命令数上限の例外・JVM の [Error] など）は捕まえずにそのまま通す
 * （要件 3.5, 6.4）。VM の例外なら、指定したクラスの例外の代わりにその例外が、その発生位置のまま送出される。
 *
 * @throws IllegalArgumentException この VM が MCrafty VM でないとき（要件 6.1）、[clazz] が別の VM のクラスのとき（要件 3.6）、
 *   [clazz] が組み込み例外の基底クラスの子孫でないとき（要件 3.3）、または使う形のコンストラクターが [clazz] に無いとき（要件 3.4）。
 * @throws IllegalStateException VM がまだ確定していないとき（要件 5.5）。
 *   拒否するときはオブジェクトを作らず、スタックを変えない。
 */
fun McvmModel.throwException(clazz: McvmClass, message: String? = null): Nothing {
    val vm = requireMcvm()
    require(clazz.vm === vm) { "throwException cannot throw a class of another VM: ${clazz.name}" }
    vm.requireConfirmed("throwException")
    require(clazz isChildOf vm.builtins.base) {
        "throwException requires a descendant of ${vm.builtins.base.name}: ${clazz.name}"
    }
    val signature = if (message != null) vm.builtins.messageConstructor else vm.builtins.noMessageConstructor
    try {
        clazz.resolveConstructor(signature)
    } catch (e: McvmModelException) {
        throw IllegalArgumentException(
            "throwException requires the constructor '$signature' declared in ${clazz.name}",
            e,
        )
    }
    if (message != null) vm.pushString(message)
    vm.raise(clazz.init(signature))
}

/**
 * この VM を [Mcvm] として返す。実行機能を持たない（クラスモデルだけの）VM なら拒否する（vm-native-throw 要件 6.1）。
 */
private fun McvmModel.requireMcvm(): Mcvm =
    this as? Mcvm ?: throw IllegalArgumentException(
        "throwException requires an MCrafty VM: ${this.javaClass.name} has no interpreter",
    )

/**
 * [exception] が別の VM に登録されたクラスのオブジェクトなら拒否する（vm-native-throw 要件 6.2）。
 * [McvmInstance] でないオブジェクトは検査しない（要件 1.2）。
 */
private fun Mcvm.requireOwnObject(exception: McvmObject) {
    val owner = (exception as? McvmInstance)?.mcvmClass ?: return
    require(owner.vm === this) {
        "throwException cannot throw an exception object of another VM: ${owner.name}"
    }
}

/**
 * 送出の共通処理（vm-native-throw 要件 5.2, 5.4, 7.1, 7.2）。スタックには触れない。
 *
 * 実行中なら、発生位置を記録していない [NativeThrow] を投げ、呼び出し境界で呼び出し命令の位置の例外オブジェクトに戻させる。
 * 実行中でなければ、前回の発生位置を使わないよう発生位置を不明に戻し、スタックトレースを持つ [McvmRuntimeException] を直接投げる。
 */
private fun Mcvm.raise(exception: McvmObject): Nothing {
    if (isExecuting) throw NativeThrow(this, exception)
    originFunction = null
    originPc = -1
    throw toRuntimeException(exception)
}
