// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.NativeFunction
import net.waclap.mcvm.model.mcvmClass

/**
 * インタプリタのテスト用の組み立てキット（design の Testing Strategy）。
 *
 * VM の作成 → クラスと関数の登録（コード・プール・アンカー・例外テーブル）→ [confirm] → 引数を積む → 実行 →
 * スタックの検査を短く書けるようにする。各テストファイルはこのキットを共通の土台にする。
 *
 * ```
 * val kit = BytecodeTestKit()
 * kit.function("test(I)") { append(I.RET) }
 * kit.confirm()
 * kit.run("test(I)") { int(5) }
 * kit.assertDepths(int = 0)
 * ```
 *
 * @param vm 使う VM。既定は既定設定の VM。
 * @param className テスト用のクラスの名前。
 */
class BytecodeTestKit(
    val vm: Mcvm = Mcvm.create(),
    className: String = "test.Test",
) {
    /** 関数を登録するテスト用のクラス（クラス名は [className]）。 */
    val testClass: McvmClass = vm.createClass(className, memberSize = 8, fieldSize = 8)

    /**
     * [testClass] に通常関数 [signature] を登録し、[build] でコード等を組み立てる。
     *
     * サイズの引数は `createNormalFun` と同じ。
     */
    fun function(
        signature: String = TEST,
        varSize: Int = 0,
        longHolderSize: Int = 0,
        stringHolderSize: Int = 0,
        objectHolderSize: Int = 0,
        intArrayHolderSize: Int = 0,
        longArrayHolderSize: Int = 0,
        stringArrayHolderSize: Int = 0,
        objectArrayHolderSize: Int = 0,
        owner: McvmClass = testClass,
        build: FrameImage.() -> Unit,
    ): FrameImage = owner.createNormalFun(
        signature, varSize,
        longHolderSize, stringHolderSize, objectHolderSize,
        intArrayHolderSize, longArrayHolderSize, stringArrayHolderSize, objectArrayHolderSize,
    ).apply(build)

    /** [owner] にネイティブ関数 [signature] を登録し、処理を [process] にする。 */
    fun native(signature: String, owner: McvmClass = testClass, process: (McvmModel) -> Unit): NativeFunction =
        owner.createNativeFun(signature).apply { setProcess(process) }

    /** 登録内容を確定する。 */
    fun confirm() = vm.confirm()

    /**
     * [args] で引数を積み、[testClass] の [signature] をクラスに対する入口（`McvmClass.invoke`）で実行する。
     *
     * 確定前なら先に確定する。
     */
    fun run(signature: String = TEST, args: Args.() -> Unit = {}) {
        if (!vm.isConfirmed) confirm()
        Args(vm).args()
        testClass(signature)
    }

    /** [run] が [McvmRuntimeException] を投げることを確認し、その例外を返す。 */
    fun runFailing(signature: String = TEST, args: Args.() -> Unit = {}): McvmRuntimeException =
        assertFailsWith<McvmRuntimeException> { run(signature, args) }

    /** 8 種のスタックの要素数（[StackType] の順）。 */
    fun depths(): List<Int> = vm.depths()

    /** 指定したスタックの要素数を確認する（省いたスタックは 0 であること）。 */
    fun assertDepths(
        int: Int = 0, long: Int = 0, string: Int = 0, obj: Int = 0,
        intArray: Int = 0, longArray: Int = 0, stringArray: Int = 0, objectArray: Int = 0,
    ) = assertEquals(listOf(int, long, string, obj, intArray, longArray, stringArray, objectArray), depths())

    /** Int スタックの値を全て取り出し、底から順のリストで返す。 */
    fun popInts(): List<Int> = List(vm.stackDepth(StackType.INT)) { vm.popInt() }.asReversed()

    /** Long スタックの値を全て取り出し、底から順のリストで返す。 */
    fun popLongs(): List<Long> = List(vm.stackDepth(StackType.LONG)) { vm.popLong() }.asReversed()

    /** String スタックの値を全て取り出し、底から順のリストで返す。 */
    fun popStrings(): List<String?> = List(vm.stackDepth(StackType.STRING)) { vm.popString() }.asReversed()

    /** Object スタックの値を全て取り出し、底から順のリストで返す。 */
    fun popObjects(): List<McvmObject?> = List(vm.stackDepth(StackType.OBJECT)) { vm.popObject() }.asReversed()

    /** [e] の例外オブジェクトが [kind] の組み込み例外で、メッセージに [parts] を含むことを確認する。 */
    fun assertBuiltin(e: McvmRuntimeException, kind: BuiltinExceptionKind, vararg parts: String) {
        val obj = e.exception
        assertNotNull(obj, "exception object")
        assertSame(vm.builtins[kind], obj.mcvmClass, "kind of ${e.message}")
        assertEquals(vm.builtins[kind].name, e.exceptionClassName)
        val message = vm.builtins.messageOf(obj)
        assertNotNull(message, "message of ${e.message}")
        assertEquals(message, e.exceptionMessage)
        for (part in parts) assertTrue(part in message, "'$part' not in '$message'")
    }

    /** 引数を型別スタックへ積むための短い書き方。 */
    class Args(private val vm: Mcvm) {
        fun int(vararg values: Int) = values.forEach(vm::pushInt)
        fun long(vararg values: Long) = values.forEach(vm::pushLong)
        fun string(vararg values: String?) = values.forEach(vm::pushString)
        fun obj(vararg values: McvmObject?) = values.forEach(vm::pushObject)
        fun intArray(value: IntArray?) = vm.pushIntArray(value)
        fun longArray(value: LongArray?) = vm.pushLongArray(value)
        fun stringArray(value: Array<String?>?) = vm.pushStringArray(value)
        fun objectArray(value: Array<McvmObject?>?) = vm.pushObjectArray(value)
    }

    companion object {
        /** 既定のテスト関数のシグネチャ。 */
        const val TEST = "test()"
    }
}

/** 8 種のスタックの要素数（[StackType] の順）。 */
fun Mcvm.depths(): List<Int> = StackType.entries.map(::stackDepth)

/** 実行されたコマンドを記録し、[results] の順（尽きたら 0）で結果を返すテスト用のコマンド実行器。 */
class RecordingCommandExecutor(private vararg val results: Int) : McvmCommandExecutor {
    /** 実行されたコマンド（実行順）。 */
    val commands = ArrayList<String>()

    override fun execute(command: String): Int {
        commands += command
        return results.getOrElse(commands.size - 1) { 0 }
    }
}

/** [tick] を返すテスト用の tick 取得手段。値は後から変えられる。 */
class FixedTickClock(var tick: Long = 0L) : McvmTickClock {
    override fun currentTick(): Long = tick
}
