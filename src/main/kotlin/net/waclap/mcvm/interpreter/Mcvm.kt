// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.McvmConfig
import net.waclap.mcvm.memory.McvmMemoryException
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.ClassInitState
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmDefinitionException
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.McvmInstance
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.McvmModelException
import net.waclap.mcvm.model.McvmPhaseException
import net.waclap.mcvm.model.MethodSignature
import net.waclap.mcvm.model.NativeFunction

/**
 * MCrafty VM の本体（要件 7.8, 15.1, 15.6, 18.1, 18.10）。
 *
 * クラスモデル VM を継承し、push / pop・クラスの登録・`invoke` をそのまま公開する。
 * 作成時に、登録段階のまま利用者のクラスより先に組み込み例外クラスを登録する（要件 18.10）。
 * 利用者はクラス・関数を登録してから `confirm()` で組み込み例外クラスとまとめて確定し、その後に関数を呼び出す。
 *
 * 状態はすべて直接フィールドとして作成時に用意する。try の記録は vm-memory が持つため、ここには source スタックの深さだけを置く。
 *
 * @param config VM メモリの設定。省略時は既定値（要件 18.1）。
 */
class Mcvm(config: McvmConfig = McvmConfig()) : McvmModel(config) {
    /** 組み込み例外クラス（要件 15.1, 15.6）。作成時に登録段階で登録される（要件 18.10）。 */
    val builtins: McvmBuiltinExceptions = McvmBuiltinExceptions(this)

    /** `setf` / `jif` / `jel` が使うフラグ。作成時は false（要件 7.8）。 */
    internal var flag: Boolean = false

    /** 実行した命令の数（要件 16.1, 16.6）。同じ tick 内のすべての呼び出しで合算する。 */
    var instructionCount: Int = 0
        internal set

    /** 前回の最も外側の呼び出しの tick（要件 16.5）。[hasLastTick] が false なら意味を持たない。 */
    internal var lastTick: Long = 0L

    /**
     * 直前の最も外側の呼び出しで tick の取得手段から tick を得たなら true（要件 16.5）。
     *
     * 取得手段が無い呼び出しの後は false にし、次に取得手段から得た tick を値にかかわらず新しい tick として扱う。
     */
    internal var hasLastTick: Boolean = false

    /** 進行中の活性化の数。0 なら次の活性化が最も外側の呼び出しになる。 */
    internal var activationDepth: Int = 0

    /**
     * 最後に投げられた例外が、最初に発生した関数（要件 17.2）。未発生か不明なら null。
     *
     * 次の例外が投げられると変わる（その例外が捕捉されても元に戻らない）。後で使う場合は、例外を捕捉した直後に読み取って保存する。
     */
    var originFunction: McvmFunction? = null
        internal set

    /** [originFunction] の中で、最初に例外が発生した命令の位置（要件 17.2）。未発生か不明なら -1。 */
    var originPc: Int = -1
        internal set

    /**
     * 失敗状態のクラスごとの、最初の失敗の内容（メッセージと原因を持つクラス初期化失敗。要件 21.7, 21.8）。
     *
     * 以後の参照ではここからメッセージと原因を写した例外を新しく作って送出する。追加は初期化の失敗時だけ。
     */
    internal val classInitFailures: HashMap<McvmClass, McvmObject> = HashMap()

    /** コマンドの実行器（要件 13.2）。初期値 null。確定後も変更できる（要件 18.11）。 */
    var commandExecutor: McvmCommandExecutor? = null
        set(value) {
            field = value
            commandFromVm = null
            sourceStack = null
        }

    /**
     * VM の命令から [commandExecutor] でコマンドを実行する経路（モジュール内部用。要件 1.2, 2.1, 2.3）。
     * null なら `execute` を呼び、固定の文字列かどうかの情報は使わない。
     *
     * この経路では失敗の例外のメッセージだけが使われるため、スタックトレースを記録しない
     * [McvmCommandException] で失敗を通知してよい。[commandExecutor] を設定し直すと null に戻る。
     */
    internal var commandFromVm: VmCommandRoute? = null
        private set

    /**
     * VM の命令と例外処理から source スタックを操作する経路（モジュール内部用。要件 6.7, 6.8）。
     * null なら、設定されている実行器は修飾の展開に対応していない。[commandExecutor] を設定し直すと null に戻る。
     *
     * 深さは source スタックごとの値なので、別の source スタックで測った深さを使わないよう、設定のたびに
     * [sourceBase] と有効な記録の深さ（[trySourceDepths]）を、設定した時点の深さ（null なら 0）にする。
     * 実行中に置き換えても、新しい source スタックに前からあった要素は、巻き戻しでも `src_next` / `src_pop` でも変わらない。
     */
    internal var sourceStack: VmSourceStack? = null
        private set(value) {
            field = value
            sourceBase = value?.depth ?: 0
            trySourceDepths.fill(sourceBase)
        }

    /**
     * 今の活性化の入口での [sourceStack] の深さ（要件 6.6）。`src_next` / `src_pop` は、これより上の反復要素だけを対象にする。
     * 活性化の途中で [sourceStack] が設定し直されたら、その時点の深さになる。
     */
    internal var sourceBase: Int = 0
        private set

    /**
     * `try` を実行した時点の [sourceStack] の深さ（要件 5.1）。添字は `StackMark.id`。
     *
     * `try` で確保しないよう、記録数の上限の長さで作成時に用意する（要件 5.7）。
     */
    internal val trySourceDepths: IntArray = IntArray(config.maxStackMarks)

    /**
     * [executor] を実行器に設定し、VM の命令からはそれと同じ規則で動く [route] を使うようにする。
     * 修飾の展開には対応しない（[sourceStack] は null になる）。
     *
     * source スタックの経路を省略できる形を既定値ではなく多重定義にしているのは、[route] を末尾のラムダで渡せるようにするため。
     *
     * @param executor 設定する実行器。
     * @param route VM の命令から呼ぶ経路。[executor] の `execute` と同じ結果・同じメッセージの例外を返すこと。
     */
    internal fun installCommandExecutor(executor: McvmCommandExecutor, route: VmCommandRoute) =
        installCommandExecutor(executor, route, sources = null)

    /**
     * [executor] と [route] に加えて、[executor] の source スタックを操作する経路 [sources] を設定する（要件 6.7）。
     *
     * @param executor 設定する実行器。
     * @param route VM の命令から呼ぶ経路。[executor] の `execute` と同じ結果・同じメッセージの例外を返すこと。
     * @param sources [executor] の source スタックを操作する経路。修飾の展開に対応しないなら null。
     */
    internal fun installCommandExecutor(executor: McvmCommandExecutor, route: VmCommandRoute, sources: VmSourceStack?) {
        commandExecutor = executor
        commandFromVm = route
        sourceStack = sources
    }

    /** tick の取得手段（要件 16.5）。初期値 null。確定後も変更できる（要件 18.11）。 */
    var tickClock: McvmTickClock? = null

    /** 活性化が 1 つ以上進行中なら true。 */
    val isExecuting: Boolean get() = activationDepth > 0

    /**
     * 設定されたコマンド実行器で [command] を実行し、その結果を返す（要件 13.9, 18.8）。
     *
     * 活性化を作らないため、命令の数・tick の判定・スタックには影響しない。
     * ネイティブ関数の中から呼んだ場合の失敗は、呼び出し側の変換で元の例外オブジェクトに戻る（要件 17.4）。
     *
     * @throws IllegalStateException 登録内容がまだ確定されていないとき（実行器を呼ばない。[McvmRuntimeException] ではない）。
     * @throws McvmRuntimeException 実行器が無いとき、または実行器が失敗を通知したとき（コマンド失敗の組み込み例外）。
     */
    fun run(command: String): Int = try {
        runCommandFromKotlin(command)
    } catch (e: VmThrow) {
        throw toRuntimeException(e.exception)
    }

    /**
     * クラス名 [className] のクラスから親クラスへさかのぼって [signature] の関数を探し、同期的に実行する
     * （要件 17.6, 18.2, 18.5, 18.7, 18.8, 18.9, 21.2）。
     *
     * 引数は呼び出し前に型別スタックへ積み、戻り値は呼び出し後のスタックに残る（要件 18.5）。
     * レシーバー数は `McvmClass.invoke` と同じく、呼び出し先がコンストラクターなら 1（呼び出し元が Object 型の引数の
     * 直下にインスタンスを積む）、それ以外は 0（要件 18.9）。指定したクラスは活性化の中で実行の前に初期化する（要件 21.2）。
     *
     * @throws IllegalStateException 登録内容がまだ確定されていないとき（何も実行・変更しない。[McvmRuntimeException] ではない。要件 18.8）。
     * @throws McvmRuntimeException クラス・関数が見つからないとき（メソッド未発見の組み込み例外）、[signature] が不正なとき
     *   （`exception` は null、`cause` は定義エラー）、例外がどのフレームでも捕捉されなかったとき（要件 17.1, 17.6）。
     * @throws McvmInstructionLimitException 命令数の上限に達したとき。
     */
    fun invokeStatic(className: String, signature: String) {
        checkConfirmed { "invokeStatic($className, $signature)" }
        val cls = findClass(className)
            ?: throw notFound("method not found: class $className is not registered (for $signature)")
        callStatic(cls, parseSignature(signature))
    }

    /**
     * 登録済みのすべてのクラスのうち、[signature] の関数を自身に宣言しているクラスがちょうど 1 つならその関数を同期的に実行する
     * （要件 17.6, 18.3, 18.5, 18.7, 18.8, 18.9, 21.2）。
     *
     * 親クラスから継承しているだけのクラスは数えない。レシーバー数・初期化は [invokeStatic] のクラス名つきの形と同じ。
     *
     * @throws IllegalStateException 登録内容がまだ確定されていないとき（何も実行・変更しない。要件 18.8）。
     * @throws McvmRuntimeException 宣言するクラスが無いとき（メソッド未発見の組み込み例外）、2 つ以上あるとき
     *   （`exception` は null の曖昧なエントリーポイント）、[signature] が不正なとき、例外が捕捉されなかったとき（要件 18.3）。
     * @throws McvmInstructionLimitException 命令数の上限に達したとき。
     */
    fun invokeStatic(signature: String) {
        checkConfirmed { "invokeStatic($signature)" }
        val sig = parseSignature(signature)
        var found: McvmClass? = null
        var count = 0
        for (cls in classes) {
            if (cls.findDeclared(sig) == null) continue
            if (found == null) found = cls
            count++
        }
        if (found == null) throw notFound("method not found: no class declares $sig")
        if (count > 1) {
            val names = classes.filter { it.findDeclared(sig) != null }.joinToString(", ") { it.name }
            throw McvmRuntimeException("ambiguous entry point: $sig in $names", null, null, null, null, -1, vm = this)
        }
        callStatic(found, sig)
    }

    /**
     * クラス [clazz] から親クラスへさかのぼって [signature] の関数を探し、同期的に実行する（要件 18.2, 18.5, 18.7, 18.8, 18.9, 21.2）。
     *
     * レシーバー数・初期化は [invokeStatic] のクラス名つきの形と同じ。
     *
     * @throws IllegalStateException 登録内容がまだ確定されていないとき（何も実行・変更しない。要件 18.8）。
     * @throws McvmRuntimeException 関数が見つからないとき（メソッド未発見の組み込み例外）、例外が捕捉されなかったとき。
     * @throws McvmInstructionLimitException 命令数の上限に達したとき。
     */
    fun invokeStatic(clazz: McvmClass, signature: MethodSignature) {
        checkConfirmed { "invokeStatic(${clazz.name}, $signature)" }
        callStatic(clazz, signature)
    }

    /**
     * `method` 命令と同じ規則で、スタック上のレシーバーの実行時クラスから [signature] の関数を解決し、同期的に実行する
     * （要件 17.6, 18.4, 18.5, 18.7, 18.8, 18.9）。
     *
     * レシーバーは呼び出し元が Object 型の引数の直下に積む。`McvmObject.invoke` と同じくレシーバー数 1 で活性化するため、
     * 捕捉されなかった例外の後始末ではレシーバーも取り除かれる（要件 17.3, 18.9）。
     *
     * @throws IllegalStateException 登録内容がまだ確定されていないとき（何も実行・変更しない。要件 18.8）。
     * @throws McvmRuntimeException [signature] が不正なとき、レシーバーが null のとき（null 参照）、Object スタックの要素が
     *   足りないとき（不正コード）、関数が見つからないとき（メソッド未発見）、例外が捕捉されなかったとき。
     *   実行前の失敗では関数を実行せず、スタックも変えない（要件 17.6）。
     * @throws McvmInstructionLimitException 命令数の上限に達したとき。
     */
    fun invokeMethod(signature: String) {
        checkConfirmed { "invokeMethod($signature)" }
        callMethod(parseSignature(signature))
    }

    /**
     * [invokeMethod] の解析済みのシグネチャを受け取る形（要件 18.4, 18.5, 18.7, 18.8, 18.9）。
     *
     * @throws IllegalStateException 登録内容がまだ確定されていないとき（何も実行・変更しない。要件 18.8）。
     * @throws McvmRuntimeException 文字列の形と同じ（シグネチャの解析を除く）。
     * @throws McvmInstructionLimitException 命令数の上限に達したとき。
     */
    fun invokeMethod(signature: MethodSignature) {
        checkConfirmed { "invokeMethod($signature)" }
        callMethod(signature)
    }

    /**
     * 入口の最初の確認（要件 18.8）。確定前なら関数・初期化子を実行せず、状態を変えずに [IllegalStateException] を投げる。
     *
     * API の誤用であるため [McvmRuntimeException] には包まない。
     * 確定後の正常な経路で操作名の文字列を作らないよう、インライン化し、[operation] は失敗時にだけ評価する。
     */
    private inline fun checkConfirmed(operation: () -> String) {
        if (!isConfirmed) throw McvmPhaseException("MCrafty VM is not confirmed yet: ${operation()}")
    }

    /** [text] を解析する。不正なら定義エラーを原因とする [McvmRuntimeException]（`exception` は null。要件 17.6）。 */
    private fun parseSignature(text: String): MethodSignature = try {
        signature(text)
    } catch (e: McvmDefinitionException) {
        throw McvmRuntimeException("invalid signature: $text: ${e.message}", null, null, null, null, -1, e, this)
    }

    /**
     * [cls] から [signature] を解決し、`McvmClass.invoke` と同じレシーバー数で活性化する（要件 18.2, 18.9）。
     *
     * 初期化は活性化の中で [cls] に対して行う（活性化の前に行うと初期化子の活性化が最も外側になり、tick の判定が二重に走る。要件 16.5, 21.2）。
     */
    private fun callStatic(cls: McvmClass, signature: MethodSignature) {
        val function = beforeActivation { cls.resolveStatic(signature) }
        activate(function, if (function.signature.isConstructor) 1 else 0, initClass = cls)
    }

    /**
     * Object 型の引数の直下のレシーバーから `method` 命令と同じ規則で [signature] を解決し、レシーバー数 1 で活性化する
     * （要件 18.4, 18.9）。解決に失敗したらスタックを変えずに [McvmRuntimeException] を投げる（要件 17.6）。
     */
    private fun callMethod(signature: MethodSignature) {
        val receiver = beforeActivation { peekObject(signature.objectArgCount) }
            ?: throw toRuntimeException(
                newException(BuiltinExceptionKind.NULL_POINTER, "null receiver at invokeMethod $signature", null, -1),
            )
        val function = beforeActivation { resolveVirtual(receiver, signature) }
        activate(function, 1)
    }

    /**
     * 活性化の前の処理 [block] で出た下位層の異常を、変換表の組み込み例外を持つ [McvmRuntimeException] にする（要件 17.6）。
     *
     * 発生位置は不明（null / -1）とする。
     */
    private inline fun <T> beforeActivation(block: () -> T): T = try {
        block()
    } catch (e: McvmMemoryException) {
        throw toRuntimeException(toVmException(e))
    } catch (e: McvmModelException) {
        throw toRuntimeException(toVmException(e))
    }

    /** メソッド未発見の組み込み例外を持つ [McvmRuntimeException]（発生位置は不明。要件 17.6）。 */
    private fun notFound(message: String): McvmRuntimeException =
        toRuntimeException(newException(BuiltinExceptionKind.METHOD_NOT_FOUND, message, null, -1))

    /** 命令の数を 0 に戻す（要件 16.6）。 */
    fun resetInstructionCount() {
        instructionCount = 0
    }

    /**
     * クラスモデルの入口から渡された関数を、渡されたレシーバー数のまま活性化して実行する（要件 18.9）。
     *
     * レシーバー数は自分では推定しない（`McvmObject.invoke` は 1、`McvmClass.invoke` / `McvmModel.invoke` は
     * 呼び出し先がコンストラクターなら 1・それ以外は 0）。
     */
    override fun execute(function: McvmFunction, receiverCount: Int) = activate(function, receiverCount)

    /**
     * 1 回の活性化（Kotlin からの 1 回の呼び出し）で [function] を同期的に実行する（要件 2.1, 11.10, 17.1, 17.3, 17.5, 18.9）。
     *
     * 1. 最も外側の活性化なら tick を判定して命令数を戻す（要件 16.5）。
     * 2. 入口の基準位置として、8 種のスタックの現在の要素数から引数の個数を引いた位置を局所変数に記録する。
     *    Object スタックではさらに [receiverCount] を引く（要件 17.3, 18.9）。
     * 3. 所属クラス（静的な呼び出しの入口では指定されたクラス [initClass]）の初期化を確認する（要件 21.2）。初期化の失敗も 5. の後始末と変換を通る（要件 21.7）。
     *    [function] が初期化子そのもの（`signature.isClassInitializer`）なら、所属クラスの初期化の確認だけを行い、
     *    初期化子を二重に実行しない（未初期化のときだけ確認の中で 1 回実行される。要件 21.3, 21.4）。
     *    [runsInitializer] が true（[ensureInitialized] が初期化子を実行する入れ子の活性化）なら確認を行わない。
     * 4. 通常関数はフレームを作って主ループを実行し、入口フレームの `ret` で戻る（要件 11.10）。
     *    ネイティブ関数はフレームを作らずに処理を実行する。
     * 5. 例外で終わった場合は、この活性化で作られたフレームをすべて破棄し、8 種のスタックを基準位置まで戻して
     *    （既に低ければそのまま）、例外オブジェクトを [McvmRuntimeException] にして投げる（要件 17.1, 17.3）。
     *    打ち切りと [Error] は変換せずに投げ直す（要件 16.3）。後始末の後も VM は次の呼び出しを受け付ける（要件 17.5）。
     *
     * 正常に戻った場合は型別スタックに手を触れず、引数の消費と戻り値は呼び出し先に任せる。
     *
     * source スタックは、例外と打ち切りでは入口の深さまで戻し、正常に戻るときは残った反復要素だけを取り除く
     * （vm-source-instructions 要件 4.4, 5.4）。実行している間は [sourceBase] を入口の深さにして、外側の反復を守る（同 要件 6.6）。
     *
     * @throws McvmRuntimeException 例外がどのフレームでも捕捉されなかったとき。
     * @param runsInitializer [ensureInitialized] がクラス初期化子を実行するときだけ true。
     * @param initClass 3. で初期化を確認するクラス。既定は [function] の所属クラス。静的な呼び出しの入口では指定されたクラス
     *   （親クラスから継承した関数でも、指定されたクラスを初期化する。親クラスは先に初期化される。要件 21.2, 21.3）。
     * @throws McvmInstructionLimitException 命令数の上限に達したとき。
     */
    internal fun activate(
        function: McvmFunction,
        receiverCount: Int,
        runsInitializer: Boolean = false,
        initClass: McvmClass = function.owner,
    ) {
        if (activationDepth == 0) resetCountOnNewTick()
        val signature = function.signature
        val baseInt = stackDepth(StackType.INT) - signature.argCount(StackType.INT)
        val baseLong = stackDepth(StackType.LONG) - signature.argCount(StackType.LONG)
        val baseString = stackDepth(StackType.STRING) - signature.argCount(StackType.STRING)
        val baseObject = stackDepth(StackType.OBJECT) - signature.argCount(StackType.OBJECT) - receiverCount
        val baseIntArray = stackDepth(StackType.INT_ARRAY) - signature.argCount(StackType.INT_ARRAY)
        val baseLongArray = stackDepth(StackType.LONG_ARRAY) - signature.argCount(StackType.LONG_ARRAY)
        val baseStringArray = stackDepth(StackType.STRING_ARRAY) - signature.argCount(StackType.STRING_ARRAY)
        val baseObjectArray = stackDepth(StackType.OBJECT_ARRAY) - signature.argCount(StackType.OBJECT_ARRAY)
        val baseFrameDepth = frameDepth
        val entrySources = sourceStack
        val entrySourceDepth = entrySources?.depth ?: 0
        val outerSourceBase = sourceBase
        sourceBase = entrySourceDepth
        activationDepth++
        try {
            if (!runsInitializer) {
                if (initClass.initState !== ClassInitState.INITIALIZED) ensureInitialized(initClass)
                if (signature.isClassInitializer) return
            }
            when (function) {
                is FrameImage -> {
                    enterFunction(function)
                    runLoop(frameDepth)
                }
                is NativeFunction -> callNativeTranslated(function)
            }
        } catch (e: Throwable) {
            while (frameDepth > baseFrameDepth) destroyFrame()
            dropTo(StackType.INT, baseInt)
            dropTo(StackType.LONG, baseLong)
            dropTo(StackType.STRING, baseString)
            dropTo(StackType.OBJECT, baseObject)
            dropTo(StackType.INT_ARRAY, baseIntArray)
            dropTo(StackType.LONG_ARRAY, baseLongArray)
            dropTo(StackType.STRING_ARRAY, baseStringArray)
            dropTo(StackType.OBJECT_ARRAY, baseObjectArray)
            entrySources?.rewind(entrySourceDepth)
            replacedSources(entrySources)?.rewind(sourceBase)
            throw when (e) {
                is McvmInstructionLimitException, is Error -> e
                is VmThrow -> toRuntimeException(e.exception)
                else -> toRuntimeException(toVmException(e))
            }
        } finally {
            activationDepth--
            // 例外の場合は巻き戻し済みなので、取り除く反復要素は残っていない
            entrySources?.dropIterations(entrySourceDepth)
            replacedSources(entrySources)?.dropIterations(sourceBase)
            // 置き換えられていれば、外側の深さは前の source スタックのものなので戻さない
            if (sourceStack === entrySources) sourceBase = outerSourceBase
        }
    }

    /**
     * 記録しておいた source スタック [entrySources]（活性化の入口、または保護つきのコマンドの実行の直前のもの）が
     * 途中で置き換えられていれば、現在のもの。そうでなければ null。
     */
    internal fun replacedSources(entrySources: VmSourceStack?): VmSourceStack? =
        sourceStack.takeIf { it !== entrySources }

    /**
     * tick 取得手段が無ければ毎回、あれば tick が変わったときだけ命令数を 0 に戻す（要件 16.5）。
     *
     * 取得手段が無い呼び出しの後（作成直後を含む）に初めて取得手段から得た tick は、新しい tick として扱う。
     */
    private fun resetCountOnNewTick() {
        val clock = tickClock
        if (clock == null) {
            instructionCount = 0
            hasLastTick = false
            return
        }
        val tick = clock.currentTick()
        if (!hasLastTick || tick != lastTick) {
            instructionCount = 0
            lastTick = tick
            hasLastTick = true
        }
    }

    /**
     * [type] のスタックを [base] 個まで取り除く。既に [base] 以下ならそのまま（要件 17.3）。
     *
     * 呼び出し元がシグネチャより少ない引数しか積んでいないと [base] は負になるため、スタックの底（0）で止める
     * （止めないと空のスタックからの取り出しで下位層の異常が VM の外へ漏れる。要件 17.1）。
     */
    private fun dropTo(type: StackType, base: Int) {
        val target = maxOf(base, 0)
        while (stackDepth(type) > target) drop(type)
    }

    /**
     * 捕捉されなかった例外オブジェクト [obj] を VM の外へ出す例外にする（要件 17.1, 17.2）。
     *
     * クラス名・メッセージ（組み込み例外の基底の子孫ならフィールド 0）・最初の発生位置を含める。
     */
    internal fun toRuntimeException(obj: McvmObject): McvmRuntimeException {
        val className = (obj as? McvmInstance)?.mcvmClass?.name
        val message = builtins.messageOf(obj)
        val origin = originFunction
        val pc = originPc
        return McvmRuntimeException(
            McvmRuntimeException.formatMessage(className ?: obj.javaClass.name, message, origin, pc),
            obj,
            className,
            message,
            origin,
            pc,
            vm = this,
        )
    }

    companion object {
        /** [config] で VM を作成する（要件 18.1）。組み込み例外クラスは登録段階で登録済み（要件 18.10）。 */
        fun create(config: McvmConfig): Mcvm = Mcvm(config)

        /**
         * [McvmConfig] の全項目を同名・同既定値の名前付き引数で受け取り、VM を作成する（要件 18.1）。
         *
         * [maxStackMarks] は VM 全体で同時に有効な try の記録数の上限（要件 14.18）。
         *
         * @throws IllegalArgumentException 不正な値が指定されたとき（[McvmConfig] の検証）。
         */
        fun create(
            maxInstruction: Int = 65_536,
            intStackSize: Int = 1_024,
            longStackSize: Int = 1_024,
            stringStackSize: Int = 1_024,
            objectStackSize: Int = 1_024,
            intArrayStackSize: Int = 1_024,
            longArrayStackSize: Int = 1_024,
            stringArrayStackSize: Int = 1_024,
            objectArrayStackSize: Int = 1_024,
            varListSize: Int = 65_536,
            longHolderSize: Int = 8_192,
            stringHolderSize: Int = 4_096,
            objectHolderSize: Int = 4_096,
            intArrayHolderSize: Int = 4_096,
            longArrayHolderSize: Int = 4_096,
            stringArrayHolderSize: Int = 4_096,
            objectArrayHolderSize: Int = 4_096,
            maxFrameDepth: Int = 1_024,
            maxStackMarks: Int = 1_024,
        ): Mcvm = Mcvm(
            McvmConfig(
                maxInstruction = maxInstruction,
                intStackSize = intStackSize,
                longStackSize = longStackSize,
                stringStackSize = stringStackSize,
                objectStackSize = objectStackSize,
                intArrayStackSize = intArrayStackSize,
                longArrayStackSize = longArrayStackSize,
                stringArrayStackSize = stringArrayStackSize,
                objectArrayStackSize = objectArrayStackSize,
                varListSize = varListSize,
                longHolderSize = longHolderSize,
                stringHolderSize = stringHolderSize,
                objectHolderSize = objectHolderSize,
                intArrayHolderSize = intArrayHolderSize,
                longArrayHolderSize = longArrayHolderSize,
                stringArrayHolderSize = stringArrayHolderSize,
                objectArrayHolderSize = objectArrayHolderSize,
                maxFrameDepth = maxFrameDepth,
                maxStackMarks = maxStackMarks,
            ),
        )
    }
}
