// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import java.util.Collections
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.McvmObjectArray
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.memory.StringArray

/**
 * VM に登録されたクラス（要件 2.1, 2.8, 3.1, 3.5, 5.1–5.5, 6.1–6.6, 9.1, 11.1–11.6, 15.1–15.4, 15.6, 15.7, 15.9–15.11）。
 *
 * 生成は [McvmModel.createClass] だけが行う。生成時に深さ・継承分を含むフィールド総数・祖先表を確定する。
 *
 * @property vm 登録先の VM。
 * @property name クラス名。
 * @property parent 親クラス。ルートは null。
 * @property memberSize クラスメンバーの数。
 * @property fieldSize このクラス自身が追加するフィールドの数。
 */
class McvmClass internal constructor(
    val vm: McvmModel,
    val name: String,
    val parent: McvmClass?,
    val memberSize: Int,
    val fieldSize: Int,
) {
    /** 親から継承したものを含むオブジェクトのフィールド総数（要件 2.8）。 */
    val instanceFieldSize: Int = (parent?.instanceFieldSize ?: 0) + fieldSize

    /** 継承の深さ。ルートは 0。 */
    val depth: Int = parent?.let { it.depth + 1 } ?: 0

    /** 深さごとの祖先（長さ [depth] + 1、先頭がルート、末尾が自身）。継承判定を一定の手数で行うための表（要件 3.5）。 */
    private val ancestors: Array<McvmClass> =
        parent?.let { p -> Array(depth + 1) { level -> if (level < depth) p.ancestors[level] else this } } ?: arrayOf(this)

    /**
     * クラスの初期化状態（要件 15.9, 15.10, 15.11）。インタプリタ用。
     *
     * 作成時は [ClassInitState.NOT_INITIALIZED]。遷移は vm-interpreter が行い、クラスモデルは以後書き換えない。
     * 言語実装者は通常これを書き換えない。ゲッターを介さない 1 回のフィールド読み取りで判定できるよう公開フィールドとする。
     */
    @JvmField
    var initState: ClassInitState = ClassInitState.NOT_INITIALIZED

    /**
     * このクラスが [other] 自身またはその子孫なら true（要件 3.1）。
     *
     * 祖先表の [other] の深さの位置を同一性で比べるだけで、継承の深さに依存しない一定の手数で判定する（要件 3.5）。
     */
    infix fun isChildOf(other: McvmClass): Boolean = other.depth <= depth && ancestors[other.depth] === other

    /**
     * このクラスを実行時クラスとし、継承分を含むフィールド総数（[instanceFieldSize]）ぶんのフィールドを持つ
     * オブジェクトを作成する（要件 4.1, 4.2）。フィールドは Int・Long が 0、参照型が null で始まる（要件 4.4）。
     */
    fun newInstance(): McvmObject = McvmInstance(this)

    /** 宣言表。キーは intern 済みのシグネチャで、検索は同一性と id による（要件 11.5）。 */
    private val declared = HashMap<MethodSignature, McvmFunction>()

    private val registeredFunctions = ArrayList<McvmFunction>()

    /** このクラスに登録された関数（登録順、読み取り専用ビュー）（要件 6.6）。クラス初期化子は含まない（要件 15.7）。 */
    val functions: List<McvmFunction> = Collections.unmodifiableList(registeredFunctions)

    /**
     * 通常関数を作成してこのクラスに登録し、組み立て用の関数定義を返す（要件 6.1, 6.2）。
     *
     * [signature] にはメソッドシグネチャとコンストラクターのシグネチャのどちらも指定できる。
     * フェーズ → シグネチャの解析 → サイズ → 重複の順で検査し、すべて通過したときだけ宣言表・[functions]・VM の関数一覧へ登録する（要件 6.4, 10.5）。
     * 親クラスと同じシグネチャの関数も定義できる（要件 6.5）。
     *
     * @param varSize 変数リストのサイズ。
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     * @throws McvmDefinitionException シグネチャが不正（[DefinitionError.INVALID_SIGNATURE]）、
     *   いずれかのサイズが負（[DefinitionError.NEGATIVE_SIZE]）、
     *   このクラスに同じシグネチャの関数が既にある（[DefinitionError.DUPLICATE_FUNCTION]）とき（要件 6.3, 6.4）。
     */
    fun createNormalFun(
        signature: String,
        varSize: Int = 0,
        longHolderSize: Int = 0,
        stringHolderSize: Int = 0,
        objectHolderSize: Int = 0,
        intArrayHolderSize: Int = 0,
        longArrayHolderSize: Int = 0,
        stringArrayHolderSize: Int = 0,
        objectArrayHolderSize: Int = 0,
    ): FrameImage {
        vm.requireRegistration { "createNormalFun($signature) in class '$name'" }
        val parsed = vm.signature(signature)
        requireNonNegativeSizes(
            "function '$parsed'", varSize,
            longHolderSize, stringHolderSize, objectHolderSize,
            intArrayHolderSize, longArrayHolderSize, stringArrayHolderSize, objectArrayHolderSize,
        )
        requireNotDeclared(parsed)
        val function = FrameImage(
            this, parsed, varSize,
            longHolderSize, stringHolderSize, objectHolderSize,
            intArrayHolderSize, longArrayHolderSize, stringArrayHolderSize, objectArrayHolderSize,
        )
        registerFunction(function)
        return function
    }

    /**
     * ネイティブ関数を作成してこのクラスに登録し、処理を設定するための関数定義を返す（要件 9.1）。
     *
     * 領域サイズはすべて 0（要件 9.3）。検査と登録は [createNormalFun] と同じで、
     * フェーズ → シグネチャの解析 → 重複の順で検査し、すべて通過したときだけ宣言表・[functions]・VM の関数一覧へ登録する。
     * 処理は返した関数の [NativeFunction.setProcess] で設定する。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     * @throws McvmDefinitionException シグネチャが不正（[DefinitionError.INVALID_SIGNATURE]）、
     *   このクラスに同じシグネチャの関数が既にある（[DefinitionError.DUPLICATE_FUNCTION]）とき。
     */
    fun createNativeFun(signature: String): NativeFunction {
        vm.requireRegistration { "createNativeFun($signature) in class '$name'" }
        val parsed = vm.signature(signature)
        requireNotDeclared(parsed)
        val function = NativeFunction(this, parsed)
        registerFunction(function)
        return function
    }

    /**
     * クラス初期化子（要件 15.6）。作成されていなければ null。
     *
     * 予約シグネチャ（[MethodSignature.isClassInitializer] が true）を持ち、宣言表と [functions] には含まれない（要件 15.7）。
     */
    var initializer: McvmFunction? = null
        private set

    /**
     * 通常関数のクラス初期化子を作成してこのクラスの [initializer] に設定し、組み立て用の関数定義を返す（要件 15.1）。
     *
     * 予約シグネチャを使い、引数・戻り値を持たない。フェーズ → サイズ → 重複の順で検査し（[initState] は検査しない）、
     * すべて通過したときだけ [initializer] に設定して VM の関数一覧（確定の対象）へ登録する。
     * 宣言表と [functions] には登録しないため、シグネチャによる検索・解決の対象にならない（要件 15.7）。
     *
     * @param varSize 変数リストのサイズ。
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     * @throws McvmDefinitionException いずれかのサイズが負（[DefinitionError.NEGATIVE_SIZE]、要件 15.4）、
     *   既に初期化子がある（[DefinitionError.DUPLICATE_CLASS_INITIALIZER]、要件 15.3）とき。いずれも [initializer] を変えない。
     */
    fun createClassInitializer(
        varSize: Int = 0,
        longHolderSize: Int = 0,
        stringHolderSize: Int = 0,
        objectHolderSize: Int = 0,
        intArrayHolderSize: Int = 0,
        longArrayHolderSize: Int = 0,
        stringArrayHolderSize: Int = 0,
        objectArrayHolderSize: Int = 0,
    ): FrameImage {
        vm.requireRegistration { "createClassInitializer() in class '$name'" }
        requireNonNegativeSizes(
            "class initializer", varSize,
            longHolderSize, stringHolderSize, objectHolderSize,
            intArrayHolderSize, longArrayHolderSize, stringArrayHolderSize, objectArrayHolderSize,
        )
        requireNoInitializer()
        val function = FrameImage(
            this, vm.signatureTable.classInitializer, varSize,
            longHolderSize, stringHolderSize, objectHolderSize,
            intArrayHolderSize, longArrayHolderSize, stringArrayHolderSize, objectArrayHolderSize,
        )
        registerInitializer(function)
        return function
    }

    /**
     * ネイティブ関数のクラス初期化子を作成してこのクラスの [initializer] に設定し、処理を設定するための関数定義を返す（要件 15.2）。
     *
     * 予約シグネチャを使い、引数・戻り値を持たず、領域サイズはすべて 0。フェーズ → 重複の順で検査し（[initState] は検査しない）、
     * 通過したときだけ [initializer] に設定して VM の関数一覧（確定の対象）へ登録する。宣言表と [functions] には登録しない（要件 15.7）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     * @throws McvmDefinitionException 既に初期化子がある（[DefinitionError.DUPLICATE_CLASS_INITIALIZER]、要件 15.3）とき。
     */
    fun createNativeClassInitializer(): NativeFunction {
        vm.requireRegistration { "createNativeClassInitializer() in class '$name'" }
        requireNoInitializer()
        val function = NativeFunction(this, vm.signatureTable.classInitializer)
        registerInitializer(function)
        return function
    }

    /** 既に初期化子があれば、クラス名を含めて [DefinitionError.DUPLICATE_CLASS_INITIALIZER] を通知する（要件 15.3）。 */
    private fun requireNoInitializer() {
        if (initializer != null) {
            throw McvmDefinitionException(
                DefinitionError.DUPLICATE_CLASS_INITIALIZER,
                "class '$name' already has a class initializer",
            )
        }
    }

    /** 検査済みの初期化子を [initializer] に設定し、VM の関数一覧（確定の対象）だけへ登録する（要件 15.7）。 */
    private fun registerInitializer(function: McvmFunction) {
        initializer = function
        vm.registerFunction(function)
    }

    /** 領域サイズのいずれかが負なら、[subject] とこのクラス名・全サイズを含めて [DefinitionError.NEGATIVE_SIZE] を通知する（要件 6.4, 15.4）。 */
    private fun requireNonNegativeSizes(
        subject: String,
        varSize: Int,
        longHolderSize: Int,
        stringHolderSize: Int,
        objectHolderSize: Int,
        intArrayHolderSize: Int,
        longArrayHolderSize: Int,
        stringArrayHolderSize: Int,
        objectArrayHolderSize: Int,
    ) {
        if (varSize < 0 || longHolderSize < 0 || stringHolderSize < 0 || objectHolderSize < 0 ||
            intArrayHolderSize < 0 || longArrayHolderSize < 0 || stringArrayHolderSize < 0 || objectArrayHolderSize < 0
        ) {
            throw McvmDefinitionException(
                DefinitionError.NEGATIVE_SIZE,
                "$subject in class '$name': varSize=$varSize, longHolderSize=$longHolderSize, " +
                    "stringHolderSize=$stringHolderSize, objectHolderSize=$objectHolderSize, " +
                    "intArrayHolderSize=$intArrayHolderSize, longArrayHolderSize=$longArrayHolderSize, " +
                    "stringArrayHolderSize=$stringArrayHolderSize, objectArrayHolderSize=$objectArrayHolderSize",
            )
        }
    }

    /** このクラスに [signature] の関数が既にあれば [DefinitionError.DUPLICATE_FUNCTION] を通知する（要件 6.3）。 */
    private fun requireNotDeclared(signature: MethodSignature) {
        if (signature in declared) {
            throw McvmDefinitionException(
                DefinitionError.DUPLICATE_FUNCTION,
                "function '$signature' is already defined in class '$name'",
            )
        }
    }

    /** 検査済みの関数を宣言表・[functions]・VM の関数一覧（確定の対象）へ登録する。 */
    private fun registerFunction(function: McvmFunction) {
        declared[function.signature] = function
        registeredFunctions += function
        vm.registerFunction(function)
    }

    // 呼び出し先の解決（要件 11.1–11.6, 15.7）。宣言表の検索はシグネチャの id と同一性だけで行い、
    // 文字列の解析・比較もオブジェクトの新規確保も行わない（要件 11.5）。フェーズを問わず使える（要件 10.11）。
    // クラス初期化子は宣言表に無いため、どの解決でも返らない（要件 15.7）。

    /** このクラス自身に [signature] の関数が登録されていればそれを、無ければ null を返す。親クラスは見ない。 */
    fun findDeclared(signature: MethodSignature): McvmFunction? = declared[signature]

    /**
     * 静的呼び出し（`fun`）の呼び出し先を返す（要件 11.1, 11.6）。
     *
     * このクラスから親クラスへさかのぼり、最初に見つかった [signature] の関数を返す。
     * シグネチャの種類で分岐しないため、コンストラクターのシグネチャでも自クラスに無ければ親のコンストラクターを返す（要件 11.6）。
     *
     * @throws McvmModelException 最上位の親クラスまで無いとき、このクラスと [signature] を含む [ModelFault.METHOD_NOT_FOUND]（要件 11.4）。
     */
    fun resolveStatic(signature: MethodSignature): McvmFunction {
        var current: McvmClass? = this
        while (current != null) {
            current.declared[signature]?.let { return it }
            current = current.parent
        }
        throw methodNotFound(signature)
    }

    /**
     * コンストラクター呼び出し（`init`）の呼び出し先を返す（要件 11.3）。
     *
     * このクラス自身に登録された [signature] の関数だけを返し、親クラスのコンストラクターは返さない。
     *
     * @throws McvmModelException このクラスに無いとき、このクラスと [signature] を含む [ModelFault.METHOD_NOT_FOUND]（要件 11.4）。
     */
    fun resolveConstructor(signature: MethodSignature): McvmFunction =
        declared[signature] ?: throw methodNotFound(signature)

    /**
     * このクラスに対する呼び出しの入口（要件 9.5, 11.6, 12.1, 12.3–12.6, 15.12）。
     *
     * フェーズを検査してから、[resolveStatic] で解決した関数の実行を VM に依頼する。コンストラクターのシグネチャでも
     * 自クラスに無ければ親のコンストラクターに解決する（要件 11.6）。レシーバー数は、解決した関数がコンストラクターなら 1
     * （呼び出し側が対象のインスタンスを Object 型の引数の直下に事前に積む）、それ以外は 0（要件 12.6）。
     * 引数・戻り値は積み下ろしせず（要件 12.5）、初期化状態は読み書きしない（要件 15.12）。
     *
     * @throws IllegalStateException 確定フェーズでないとき。解決も実行の依頼もしない（要件 12.3）。
     * @throws McvmModelException 呼び出し先が無いとき [ModelFault.METHOD_NOT_FOUND]。実行を依頼しない（要件 12.4）。
     */
    operator fun invoke(signature: MethodSignature) {
        vm.requireConfirmed("invoke")
        val function = resolveStatic(signature)
        vm.invoke(function, if (function.signature.isConstructor) 1 else 0)
    }

    /**
     * 文字列の [signature] を解析・intern してから、[invoke] と同じ規則で呼び出す（要件 12.1, 12.3, 12.4）。
     *
     * フェーズの検査を解析より先に行う。
     *
     * @throws IllegalStateException 確定フェーズでないとき。解析も解決も実行の依頼もしない（要件 12.3）。
     * @throws McvmDefinitionException [signature] が不正なとき（予約シグネチャを含む）[DefinitionError.INVALID_SIGNATURE]。実行を依頼しない（要件 12.4, 15.7）。
     * @throws McvmModelException 呼び出し先が無いとき [ModelFault.METHOD_NOT_FOUND]。実行を依頼しない（要件 12.4）。
     */
    operator fun invoke(signature: String) {
        vm.requireConfirmed("invoke")
        invoke(vm.signature(signature))
    }

    /**
     * Kotlin からのインスタンス作成の入口（要件 12.8–12.10）。
     *
     * フェーズ → コンストラクターであること → このクラス自身のコンストラクターの解決（[resolveConstructor]、親へはさかのぼらない）の
     * 順に検査してから、このクラスのインスタンスを作成し、Object 型の引数の直下に 1 つだけ差し込んで、
     * レシーバー数 1 でコンストラクターの実行を VM に依頼し、作成したインスタンスを返す（要件 12.8）。
     * 呼び出し側は事前にコンストラクターの引数だけを型別スタックへ積む。コンストラクターがレシーバーを消費するため、
     * 戻った後のスタックにインスタンスは残らない。初期化状態は読み書きせず、クラス初期化は実行側に委ねる（要件 15.12）。
     *
     * @throws IllegalStateException 確定フェーズでないとき。作成・差し込み・実行の依頼をしない（要件 12.9）。
     * @throws McvmDefinitionException [signature] がコンストラクターのシグネチャでないとき [DefinitionError.INVALID_SIGNATURE]。
     *   作成・差し込み・実行の依頼をしない（要件 12.9）。
     * @throws McvmModelException このクラスにコンストラクターが無いとき [ModelFault.METHOD_NOT_FOUND]。
     *   作成・差し込み・実行の依頼をしない（要件 12.9）。
     * @throws net.waclap.mcvm.memory.McvmMemoryException Object スタックに積まれた値が Object 型の引数の個数より少ないとき
     *   `STACK_UNDERFLOW`、Object スタックが満杯のとき `STACK_OVERFLOW`。スタックを変えず、実行を依頼しない（要件 12.10）。
     */
    fun init(signature: MethodSignature): McvmObject {
        vm.requireConfirmed("init")
        if (!signature.isConstructor) {
            throw McvmDefinitionException(
                DefinitionError.INVALID_SIGNATURE,
                "init in class '$name' requires a constructor signature: '$signature'",
            )
        }
        val constructor = resolveConstructor(signature)
        val instance = newInstance()
        vm.insertObject(signature.argCount(StackType.OBJECT), instance)
        vm.invoke(constructor, 1)
        return instance
    }

    /**
     * 文字列の [signature] を解析・intern してから、[init] と同じ規則でインスタンスを作成する（要件 12.8, 12.9）。
     *
     * フェーズの検査を解析より先に行う。
     *
     * @throws IllegalStateException 確定フェーズでないとき。解析も作成もしない（要件 12.9）。
     * @throws McvmDefinitionException [signature] が不正、またはコンストラクターのシグネチャでないとき
     *   [DefinitionError.INVALID_SIGNATURE]（要件 12.9）。
     * @throws McvmModelException このクラスにコンストラクターが無いとき [ModelFault.METHOD_NOT_FOUND]（要件 12.9）。
     * @throws net.waclap.mcvm.memory.McvmMemoryException Object スタックの不足・溢れ（要件 12.10）。
     */
    fun init(signature: String): McvmObject {
        vm.requireConfirmed("init")
        return init(vm.signature(signature))
    }

    /** このクラスを探索の開始クラスとする [ModelFault.METHOD_NOT_FOUND] を作る（要件 11.4）。 */
    private fun methodNotFound(signature: MethodSignature): McvmModelException =
        McvmModelException(ModelFault.METHOD_NOT_FOUND, this, signature, -1)

    /** メンバーの Long セル。Int と Long を置く。初期値 0（要件 5.1）。 */
    private val memberLongs: LongArray = newLongCells(memberSize)

    /** メンバーの参照セル。参照型 6 種を置く。初期値 null（要件 5.1）。クラスごとに独立している（要件 5.3）。 */
    private val memberRefs: Array<Any?> = newRefCells(memberSize)

    // メンバーの読み書き（要件 5.2, 5.4, 5.5）。範囲外の番号は MEMBER_INDEX_OUT_OF_RANGE で、何も変更しない（要件 13.4）。
    // 参照型の読み出しで別の参照型の値があれば MEMBER_TYPE_MISMATCH。null はどの参照型でも null を返す。
    // null を書くときはオーバーロードを型で選ぶ（`clazz[0] = null as String?`）。

    /** メンバー [index] に Int を書く。 */
    operator fun set(index: Int, value: Int) = memberLongs.writeInt(index, value, SlotKind.MEMBER, this)

    /** メンバー [index] に Long を書く。 */
    operator fun set(index: Int, value: Long) = memberLongs.writeLong(index, value, SlotKind.MEMBER, this)

    /** メンバー [index] に String を書く。 */
    operator fun set(index: Int, value: String?) = memberRefs.writeRef(index, value, SlotKind.MEMBER, this)

    /** メンバー [index] に Object を書く。 */
    operator fun set(index: Int, value: McvmObject?) = memberRefs.writeRef(index, value, SlotKind.MEMBER, this)

    /** メンバー [index] に IntArray を書く。 */
    operator fun set(index: Int, value: IntArray?) = memberRefs.writeRef(index, value, SlotKind.MEMBER, this)

    /** メンバー [index] に LongArray を書く。 */
    operator fun set(index: Int, value: LongArray?) = memberRefs.writeRef(index, value, SlotKind.MEMBER, this)

    /** メンバー [index] に StringArray を書く。 */
    operator fun set(index: Int, value: StringArray?) = memberRefs.writeRef(index, value, SlotKind.MEMBER, this)

    /** メンバー [index] に ObjectArray を書く。 */
    operator fun set(index: Int, value: McvmObjectArray?) = memberRefs.writeRef(index, value, SlotKind.MEMBER, this)

    /** メンバー [index] を Int として読む（Long セルの下位 32 ビット）。 */
    fun getInt(index: Int): Int = memberLongs.readInt(index, SlotKind.MEMBER, this)

    /** メンバー [index] を Long として読む。 */
    fun getLong(index: Int): Long = memberLongs.readLong(index, SlotKind.MEMBER, this)

    /** メンバー [index] を String として読む。 */
    fun getString(index: Int): String? = memberRefs.readString(index, SlotKind.MEMBER, this)

    /** メンバー [index] を Object として読む。 */
    fun getObject(index: Int): McvmObject? = memberRefs.readObject(index, SlotKind.MEMBER, this)

    /** メンバー [index] を IntArray として読む。 */
    fun getIntArray(index: Int): IntArray? = memberRefs.readIntArray(index, SlotKind.MEMBER, this)

    /** メンバー [index] を LongArray として読む。 */
    fun getLongArray(index: Int): LongArray? = memberRefs.readLongArray(index, SlotKind.MEMBER, this)

    /** メンバー [index] を StringArray として読む（ObjectArray とは区別する）。 */
    fun getStringArray(index: Int): StringArray? = memberRefs.readStringArray(index, SlotKind.MEMBER, this)

    /** メンバー [index] を ObjectArray として読む（StringArray とは区別する）。 */
    fun getObjectArray(index: Int): McvmObjectArray? = memberRefs.readObjectArray(index, SlotKind.MEMBER, this)

    override fun toString(): String = name
}
