// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.VmCommandRoute
import net.waclap.mcvm.interpreter.VmSourceStack

/**
 * この VM の実行器を文脈スタック [E] にし、それを返す（要件 1.7–1.10, 4.5）。
 *
 * - 実行器が既に [E] なら、作成せずにそれを返す。
 * - 実行器が未設定なら [create] で作成して設定する。tick 取得手段も未設定なら [MinecraftTickClock] を設定する（1.7）。
 *   利用者が設定済みの tick 取得手段は置き換えない（4.5）。
 * - それ以外の実行器が設定済みなら、置き換えずにエラーにする（1.8）。
 *
 * 設置するときは、VM の命令から使う経路として、コマンドの実行（[VmCommandRoute]）と、反復要素の操作
 * （[VmSourceStack]。vm-source-instructions 要件 1.1, 1.2）も渡す。設置済みなら経路も作り直さないので、
 * 実行の途中で呼ばれても、VM から見た source スタックは変わらない。
 *
 * 実行器は VM のフィールドなので、文脈スタックは VM ごとに独立する（1.9）。
 * 実行器と tick 取得手段は確定後も変更できる実行時の設定なので、VM の確定状態は参照・変更せず、
 * `vm.confirm()` の前でも後でも同じに動く（1.10）。Minecraft に依存しない。
 *
 * @param E 設置する文脈スタックの型。
 * @param create 実行器が未設定のときに文脈スタックを作る処理。
 * @return この VM に設置されている文脈スタック。
 * @throws IllegalStateException [E] 以外の実行器が設定済みのとき。実行器と tick 取得手段は変わらない。
 */
internal inline fun <reified E : McvmSourceStack<*>> Mcvm.installSourceStack(create: () -> E): E {
    when (val current = commandExecutor) {
        is E -> return current
        null -> {
            val stack = create()
            installCommandExecutor(
                stack,
                VmCommandRoute { command, fixed -> stack.executeFromVm(command, fixed) },
                stack.asVmSourceStack(),
            )
            if (tickClock == null) {
                tickClock = MinecraftTickClock
            }
            return stack
        }
        else -> throw IllegalStateException("command executor already set: ${current.javaClass.name}")
    }
}

/**
 * この VM に設置されている文脈スタック [E] を、設置せずに返す（要件 1.9, 1.10）。
 *
 * VM の確定状態は参照・変更しない。
 *
 * @param E 取り出す文脈スタックの型。
 * @return 実行器が [E] ならそれ、未設定または別の実行器なら null。
 */
internal inline fun <reified E : McvmSourceStack<*>> Mcvm.installedSourceStack(): E? = commandExecutor as? E

/** この文脈スタックを、VM の命令と例外処理から操作するための内部の契約にする。 */
internal fun McvmSourceStack<*>.asVmSourceStack(): VmSourceStack = SourceStackAdapter(this)

/**
 * [stack] の内部の操作を [VmSourceStack] に結び付けるアダプター。状態を持たない。
 *
 * [VmSourceStack] は `internal` なので、公開の [McvmSourceStack] には実装させない。
 */
private class SourceStackAdapter(private val stack: McvmSourceStack<*>) : VmSourceStack {
    override val depth: Int get() = stack.size

    override fun expand(modifiers: String, fixed: Boolean) = stack.expandFromVm(modifiers, fixed)

    override fun hasIterationAbove(base: Int): Boolean = stack.hasIterationAbove(base)

    override fun advance(): Boolean = stack.advance()

    override fun popIteration() = stack.popIteration()

    override fun rewind(depth: Int) = stack.rewind(depth)

    override fun dropIterations(base: Int) = stack.dropIterations(base)
}
