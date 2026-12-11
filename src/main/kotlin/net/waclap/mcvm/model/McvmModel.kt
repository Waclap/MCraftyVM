// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import java.util.Collections
import net.waclap.mcvm.memory.McvmConfig
import net.waclap.mcvm.memory.McvmMemory
import net.waclap.mcvm.memory.McvmObject

/**
 * クラスモデル VM（要件 1.11, 2.1–2.7, 2.9, 10.1–10.5, 10.7, 10.10, 11.2, 11.4, 13.6）。
 *
 * VM メモリを継承し、VM 単位のシグネチャ intern 表とクラスの登録を持つ。
 * 関数の実行は上位層（vm-interpreter）が [execute] を実装して行う。
 *
 * VM は登録フェーズで始まり、[confirm] が成功すると確定フェーズへ移る。定義の変更は登録フェーズだけ、
 * 確定後専用の読み取りと実行は確定フェーズだけで行える。フェーズに合わない操作は、定義エラー
 * （[McvmDefinitionException]）とも実行時の異常（[McvmModelException]）とも別の [IllegalStateException] で、
 * 拒否した操作の名前を含めて通知する（要件 13.6）。
 */
abstract class McvmModel(config: McvmConfig = McvmConfig()) : McvmMemory(config) {
    internal val signatureTable = SignatureTable()

    private val classesByName = HashMap<String, McvmClass>()
    private val registeredClasses = ArrayList<McvmClass>()

    /** 登録済みのクラス（登録順、読み取り専用ビュー）（要件 2.7）。 */
    val classes: List<McvmClass> = Collections.unmodifiableList(registeredClasses)

    private val registeredFunctions = ArrayList<McvmFunction>()

    /** この VM に登録された全関数（作成順、読み取り専用ビュー）。確定の対象となる。 */
    internal val allFunctions: List<McvmFunction> = Collections.unmodifiableList(registeredFunctions)

    /**
     * 確定フェーズなら true、登録フェーズなら false（要件 10.7）。作成直後は登録フェーズ。
     *
     * [McvmMemory.reset] はフェーズに影響しない。
     */
    var isConfirmed: Boolean = false
        private set

    /**
     * 登録済みの全関数（クラス初期化子を含む）を作成順に検証し、問題が無ければ一括で確定して確定フェーズへ移す（要件 10.1–10.4, 15.8）。
     *
     * 検証では、クラスシグネチャプールの名前の解決、アンカーの位置が定められておりコードの長さ以下であること、
     * 例外テーブルの項目が存在するアンカーを指し始点が終点以下であること、ネイティブ関数に処理があることを確かめる。
     * 最初に見つかった問題を関数と対象つきの定義エラーで通知し、そのときは何も変更せず登録フェーズのまま残す（要件 9.4, 10.3, 13.4）。
     * 問題を直してから再度確定できる。
     *
     * 成功時は、解決したクラスと各プールを長さちょうどの配列に変換し、未詰めのコードを詰めてから確定フェーズへ移す（要件 10.4）。
     *
     * @throws IllegalStateException 既に確定フェーズにあるとき。何も変更しない（要件 10.10）。
     * @throws McvmDefinitionException 確定の対象に問題があるとき（[DefinitionError.UNRESOLVED_CLASS]・[DefinitionError.UNSET_ANCHOR]・
     *   [DefinitionError.ANCHOR_OUT_OF_RANGE]・[DefinitionError.INVALID_HANDLER]・[DefinitionError.MISSING_PROCESS]）（要件 10.3）。
     */
    fun confirm() {
        if (isConfirmed) throw IllegalStateException("MCrafty VM is already confirmed: confirm() can be called only once")
        Confirmer.confirm(this, allFunctions)
        isConfirmed = true
    }

    /**
     * 登録フェーズでなければ、[operation] を含むフェーズ違反を [IllegalStateException] で通知する（要件 10.5, 13.6）。
     *
     * 定義を変更する操作の先頭で、引数の検査より先に呼ぶ。
     * 登録フェーズの正常な経路で操作名の文字列を作らないよう、インライン化し、[operation] は違反時にだけ評価する。
     */
    internal inline fun requireRegistration(operation: () -> String) {
        if (isConfirmed) throw IllegalStateException("MCrafty VM is already confirmed: ${operation()} is not allowed")
    }

    /**
     * 確定フェーズでなければ、[operation] を含むフェーズ違反を [IllegalStateException] で通知する（要件 10.9, 13.6）。
     *
     * 確定後専用の読み取りの先頭で呼ぶ。確定済みなら確保を行わない（要件 14.1）。
     */
    internal fun requireConfirmed(operation: String) {
        if (!isConfirmed) throw IllegalStateException("MCrafty VM is not confirmed yet: $operation")
    }

    /** 検査を通過した関数を、確定の対象として作成順に記録する。 */
    internal fun registerFunction(function: McvmFunction) {
        registeredFunctions += function
    }

    /**
     * [text] を解析し、この VM の intern 表に登録したメソッドシグネチャを返す（要件 1.11）。
     *
     * @throws McvmDefinitionException [text] が文法に合わないとき（[DefinitionError.INVALID_SIGNATURE]）。
     */
    fun signature(text: String): MethodSignature = signatureTable.intern(text)

    /**
     * クラスを作成して登録し、返す（要件 2.1）。
     *
     * フェーズ → 名前の文法 → サイズ → 重複 → 親の順で検査し、すべて通過したときだけ登録する（要件 2.9, 10.5）。
     *
     * @param parent 親クラス。別の VM のクラスは未登録の親として拒否する。
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     * @throws McvmDefinitionException 名前が不正（[DefinitionError.INVALID_CLASS_NAME]）、サイズが負（[DefinitionError.NEGATIVE_SIZE]）、
     *   名前が重複（[DefinitionError.DUPLICATE_CLASS]）、親がこの VM に登録されていない（[DefinitionError.UNKNOWN_PARENT]）とき（要件 2.3–2.5）。
     */
    fun createClass(name: String, parent: McvmClass? = null, memberSize: Int = 0, fieldSize: Int = 0): McvmClass {
        requireRegistration { "createClass($name)" }
        checkNewClass(name, memberSize, fieldSize)
        if (parent != null && parent.vm !== this) {
            throw McvmDefinitionException(DefinitionError.UNKNOWN_PARENT, "parent class '${parent.name}' is not registered in this VM")
        }
        return register(McvmClass(this, name, parent, memberSize, fieldSize))
    }

    /**
     * 親をクラス名で指定してクラスを作成して登録し、返す（要件 2.1, 2.2）。
     *
     * 検査の順序と拒否時の扱いは [createClass] と同じ（確定フェーズなら [IllegalStateException]）。
     *
     * @throws McvmDefinitionException [parent] の名前のクラスが未登録のとき、その名前を含めて通知する（要件 2.3）。
     */
    fun createClass(name: String, parent: String, memberSize: Int = 0, fieldSize: Int = 0): McvmClass {
        requireRegistration { "createClass($name)" }
        checkNewClass(name, memberSize, fieldSize)
        val resolved = classesByName[parent]
            ?: throw McvmDefinitionException(DefinitionError.UNKNOWN_PARENT, "parent class '$parent' is not registered")
        return register(McvmClass(this, name, resolved, memberSize, fieldSize))
    }

    /** 登録済みであればその名前のクラスを、未登録であれば null を返す（要件 2.6）。 */
    fun findClass(name: String): McvmClass? = classesByName[name]

    /**
     * 仮想呼び出し（`method`）の呼び出し先を返す（要件 11.2）。
     *
     * [receiver] の実行時クラスから [McvmClass.resolveStatic] と同じ規則で親クラスへさかのぼり、最初に見つかった関数を返す。
     * 子クラスの上書きが優先される。文字列の解析・比較やオブジェクトの新規確保は行わない（要件 11.5）。
     *
     * @throws McvmModelException [receiver] がクラスモデルのインスタンスでないとき [ModelFault.FOREIGN_OBJECT]、
     *   見つからないとき実行時クラスと [signature] を含む [ModelFault.METHOD_NOT_FOUND]（要件 11.4）。
     */
    fun resolveVirtual(receiver: McvmObject, signature: MethodSignature): McvmFunction =
        receiver.mcvmClass.resolveStatic(signature)

    /**
     * 解決済みの [function] の実行を依頼する、Kotlin からの低水準の呼び出しの入口（要件 9.5, 12.3, 12.5, 12.6）。
     *
     * レシーバー数は 0、ただし [function] がコンストラクターなら 1 とする（要件 12.6）。コンストラクターを呼ぶときは、
     * 呼び出し側が対象のインスタンスを Object 型の引数の直下に事前に積む。メソッドとして呼ぶ場合は `McvmObject.invoke` を使う。
     * 引数・戻り値・レシーバーは積み下ろししない（要件 12.5）。初期化状態は読み書きせず、初期化の判定は [execute] に委ねる（要件 15.12）。
     *
     * @throws IllegalStateException 確定フェーズでないとき。[execute] を呼ばず、自動で確定もしない（要件 12.3）。
     */
    fun invoke(function: McvmFunction) = invoke(function, if (function.signature.isConstructor) 1 else 0)

    /**
     * 確定フェーズであることを検査してから、[function] と [receiverCount] を [execute] に渡す（要件 12.3, 12.6）。
     *
     * `McvmClass.invoke` と `McvmObject.invoke` の共通の委譲先。初期化状態は読み書きしない（要件 15.12）。
     *
     * @throws IllegalStateException 確定フェーズでないとき。[execute] を呼ばない（要件 12.3）。
     */
    internal fun invoke(function: McvmFunction, receiverCount: Int) {
        requireConfirmed("invoke")
        execute(function, receiverCount)
    }

    /**
     * 関数を実行する。上位層（vm-interpreter）が実装し、クラス初期化の判定と実行もここで行う。
     *
     * @param receiverCount Object スタック上で Object 型の引数の直下にあるレシーバーの個数（0 または 1）。
     */
    protected abstract fun execute(function: McvmFunction, receiverCount: Int)

    private fun checkNewClass(name: String, memberSize: Int, fieldSize: Int) {
        if (!SignatureParser.isValidClassName(name)) {
            throw McvmDefinitionException(DefinitionError.INVALID_CLASS_NAME, "invalid class name '$name'")
        }
        if (memberSize < 0 || fieldSize < 0) {
            throw McvmDefinitionException(
                DefinitionError.NEGATIVE_SIZE,
                "class '$name': memberSize=$memberSize, fieldSize=$fieldSize",
            )
        }
        if (name in classesByName) {
            throw McvmDefinitionException(DefinitionError.DUPLICATE_CLASS, "class '$name' is already registered")
        }
    }

    private fun register(clazz: McvmClass): McvmClass {
        classesByName[clazz.name] = clazz
        registeredClasses += clazz
        return clazz
    }
}
