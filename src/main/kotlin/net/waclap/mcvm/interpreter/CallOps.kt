// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.ClassInitState
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.MethodSignature
import net.waclap.mcvm.model.NativeFunction
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 呼び出し命令 [op]（`fun` / `method` / `init`）を、解読済みのオペランド [index0] / [index1] で実行する
 * （要件 11.1–11.8, 11.11, 11.12）。
 *
 * 1. 呼び出し先を解決する（`init` ではオブジェクトを作って Object 型引数の直下に 2 つ差し込む）。
 * 2. 現在のフレーム（呼び出し元）に戻り先 [returnPc] を保存する。
 * 3. 通常関数ならフレームを作って現在のフレームにし、その関数を返す。主ループは局所状態を切り替えて
 *    コードの先頭から実行する（要件 11.7）。ネイティブ関数なら処理を同期的に実行して null を返し、
 *    主ループは [returnPc] から続行する（要件 11.8）。
 *
 * 呼び出し命令からは両者を区別せず、同じ解決と同じ受け渡しで扱う（要件 11.11）。引数・戻り値はスタック上にそのまま置き、
 * 移動・検査しない（要件 11.7, 11.9）。フレーム数・共有領域の超過は、フレームの生成前に失敗するため
 * 現在フレームが呼び出し元のまま `McvmMemoryException` が出て、主ループが呼び出し命令の位置でスタック溢れにする（要件 11.12）。
 *
 * @param returnPc 呼び出し命令のオペランドの直後の位置（戻り先）。
 * @param caller 呼び出し元の関数（プールの参照と発生位置の記録に使う）。
 * @param instrStart 呼び出し命令の先頭位置。
 * @return 新しいフレームを作った通常関数。ネイティブ関数を実行した場合は null。
 * @throws VmThrow プール番号の範囲外・null のレシーバー・ネイティブ関数の失敗など。
 */
internal fun Mcvm.invokeCallee(
    op: Int,
    index0: Int,
    index1: Int,
    returnPc: Int,
    caller: FrameImage,
    instrStart: Int,
): FrameImage? {
    val callee = when (op) {
        I.FUN -> resolveFun(caller, index0, index1, instrStart)
        I.METHOD -> resolveMethod(caller, index0, instrStart)
        else -> prepareInit(caller, index0, index1, instrStart)
    }
    checkNotNull(currentFrame) { "no current frame at a call instruction" }.pc = returnPc
    return when (callee) {
        is FrameImage -> {
            enterFunction(callee)
            callee
        }
        is NativeFunction -> {
            callNativeTranslated(callee, caller, instrStart)
            null
        }
    }
}

/**
 * `fun $0 $1` の呼び出し先を返す（要件 11.1, 11.14, 21.1）。
 *
 * クラスシグネチャプールの [classIndex] 番のクラスの初期化を確認してから、そのクラスから親クラスへさかのぼって
 * シグネチャプールの [sigIndex] 番の関数（コンストラクターを含む）を探す。呼び出し先がコンストラクターのとき、
 * レシーバーは呼び出し元が Object 型引数の直下に積んだ値（親コンストラクターの呼び出しでは `dup_o` で複製したもの）で、
 * インタプリタはオブジェクトを作らない（要件 11.14）。スタックは変更しない。
 *
 * @throws VmThrow プール番号の範囲外（不正コード。要件 2.4）、クラス初期化失敗（この命令の位置。要件 21.7, 21.8）。
 * @throws McvmInstructionLimitException 初期化子の実行中に打ち切られたとき（要件 21.9）。
 * @throws net.waclap.mcvm.model.McvmModelException 見つからないとき `METHOD_NOT_FOUND`（要件 11.4）。スタックは変わらない。
 */
internal fun Mcvm.resolveFun(image: FrameImage, classIndex: Int, sigIndex: Int, instrStart: Int): McvmFunction {
    val cls = classAt(image, classIndex, instrStart)
    val signature = signatureAt(image, sigIndex, instrStart)
    if (cls.initState !== ClassInitState.INITIALIZED) ensureInitialized(cls, image, instrStart)
    return cls.resolveStatic(signature)
}

/**
 * `method $0` の呼び出し先を返す（要件 11.2, 11.3, 21.6）。
 *
 * Object スタックで、シグネチャの Object 型引数の個数だけ最上位から下にある値をレシーバーとし、
 * その実行時クラスから親クラスへさかのぼって探す（子クラスの上書きが優先される）。初期化状態は確認しない（要件 21.6）。
 * スタックは変更しない。
 *
 * @throws VmThrow プール番号の範囲外（不正コード）、レシーバーが null（null 参照。要件 11.3）。
 * @throws net.waclap.mcvm.memory.McvmMemoryException Object スタックの要素が足りないとき `STACK_UNDERFLOW`（不正コードに変換される）。
 * @throws net.waclap.mcvm.model.McvmModelException 見つからないとき `METHOD_NOT_FOUND`（要件 11.4）。
 */
internal fun Mcvm.resolveMethod(image: FrameImage, sigIndex: Int, instrStart: Int): McvmFunction {
    val signature = signatureAt(image, sigIndex, instrStart)
    val receiver = peekObject(signature.objectArgCount)
        ?: throw VmThrow(
            newException(BuiltinExceptionKind.NULL_POINTER, "null receiver at method $signature", image, instrStart),
        )
    return resolveVirtual(receiver, signature)
}

/**
 * `init $0 $1` の呼び出し先を解決し、呼び出しの準備をする（要件 11.4, 11.5, 11.6, 15.8, 21.1）。
 *
 * クラスシグネチャプールの [classIndex] 番のクラスの初期化を確認してから、そのクラス自身に宣言された
 * シグネチャプールの [sigIndex] 番のコンストラクターを探す（親のコンストラクターは使わない）。見つかったら
 * オブジェクトを 1 つ作り、Object 型引数（k 個）の直下に 2 つ差し込む（`[..., obj, obj, a1, ..., ak]`）。
 * コンストラクターが受け手 1 個と引数 k 個を消費するため、正しく復帰すると `[..., obj]` が残る（要件 11.6）。
 *
 * 見つからない場合・コンストラクターでないシグネチャの場合・差し込めない場合は、オブジェクトを差し込まず、スタックを変えない。
 *
 * @throws VmThrow プール番号の範囲外（不正コード）、クラス初期化失敗（この命令の位置。要件 21.7, 21.8）、コンストラクターでないシグネチャ（メソッド未発見）、
 *   Object スタックに 2 つ差し込む空きが無い（スタック溢れ）。
 * @throws net.waclap.mcvm.memory.McvmMemoryException Object スタックの要素が k 個に満たないとき `STACK_UNDERFLOW`。
 * @throws net.waclap.mcvm.model.McvmModelException このクラスに無いとき `METHOD_NOT_FOUND`（要件 11.4）。
 */
internal fun Mcvm.prepareInit(image: FrameImage, classIndex: Int, sigIndex: Int, instrStart: Int): McvmFunction {
    val cls = classAt(image, classIndex, instrStart)
    val signature = signatureAt(image, sigIndex, instrStart)
    if (cls.initState !== ClassInitState.INITIALIZED) ensureInitialized(cls, image, instrStart)
    if (!signature.isConstructor) {
        throw VmThrow(
            newException(
                BuiltinExceptionKind.METHOD_NOT_FOUND,
                "method not found: ${cls.name} $signature is not a constructor",
                image,
                instrStart,
            ),
        )
    }
    val constructor = cls.resolveConstructor(signature)
    val k = signature.objectArgCount
    val depth = stackDepth(StackType.OBJECT)
    // 1 つ目だけ差し込んで 2 つ目で失敗するとスタックが変わるため、要素数と空きを先に確かめる。
    // k 個に満たなければ peekObject が状態を変えずに STACK_UNDERFLOW を投げる（不正コードに変換される）
    if (k > 0) peekObject(k - 1)
    if (config.objectStackSize - depth < 2) {
        throw VmThrow(
            newException(
                BuiltinExceptionKind.STACK_OVERFLOW,
                "stack overflow: no room for 2 objects on OBJECT stack at init (depth $depth, size ${config.objectStackSize})",
                image,
                instrStart,
            ),
        )
    }
    val obj = cls.newInstance()
    insertObject(k, obj)
    insertObject(k, obj)
    return constructor
}

/**
 * 通常関数 [function] のフレームを作り、現在のフレームにする（要件 2.1, 11.7）。
 *
 * 新しいフレームの pc は 0 で、実行はコードのオフセット 0 から始まる（要件 2.1）。
 * フレームへの進入ではスタック位置の記録を作らない（記録は `try` が作る）。
 *
 * @throws net.waclap.mcvm.memory.McvmMemoryException フレーム数・共有領域の超過（`FRAME_DEPTH_EXCEEDED` / `AREA_EXHAUSTED`）。
 *   状態は変わらない。
 */
internal fun Mcvm.enterFunction(function: FrameImage) {
    createFrame(function)
}

/** クラスシグネチャプールの [index] 番のクラス。範囲外は不正コード（要件 2.4）。 */
private fun Mcvm.classAt(image: FrameImage, index: Int, instrStart: Int): McvmClass {
    val pool = image.classPool
    if (index !in pool.indices) throw outOfRange(CLASS_POOL, index, pool.size, image, instrStart)
    return pool[index]
}

/** シグネチャプールの [index] 番のシグネチャ。範囲外は不正コード（要件 2.4）。 */
private fun Mcvm.signatureAt(image: FrameImage, index: Int, instrStart: Int): MethodSignature {
    val pool = image.signaturePool
    if (index !in pool.indices) throw outOfRange(SIGNATURE_POOL, index, pool.size, image, instrStart)
    return pool[index]
}

/** プール番号の範囲外の不正コード例外（ExecutionLoop の範囲検査と同じ文言。要件 2.4）。 */
private fun Mcvm.outOfRange(pool: String, index: Int, size: Int, function: McvmFunction, instrStart: Int): VmThrow =
    VmThrow(
        newException(
            BuiltinExceptionKind.INVALID_CODE,
            "$pool index $index out of range for size $size",
            function,
            instrStart,
        ),
    )

/** 範囲外の不正コード例外のメッセージに使うクラスシグネチャプールの名前。 */
private const val CLASS_POOL = "class pool"

/** 範囲外の不正コード例外のメッセージに使うシグネチャプールの名前。 */
private const val SIGNATURE_POOL = "signature pool"
