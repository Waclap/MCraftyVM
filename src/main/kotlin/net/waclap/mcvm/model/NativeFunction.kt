// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * 処理を Kotlin で記述するネイティブ関数（要件 9.1, 9.2, 9.3, 9.6）。
 *
 * 生成は [McvmClass.createNativeFun] だけが行う。変数リストとホルダーのサイズはすべて 0（要件 9.3）。
 * 引数と戻り値は型別スタック上で受け渡し、ホルダーは使わない。
 */
class NativeFunction internal constructor(
    owner: McvmClass,
    signature: MethodSignature,
) : McvmFunction(owner, signature) {
    override val varListSize: Int get() = 0
    override val longHolderSize: Int get() = 0
    override val stringHolderSize: Int get() = 0
    override val objectHolderSize: Int get() = 0
    override val intArrayHolderSize: Int get() = 0
    override val longArrayHolderSize: Int get() = 0
    override val stringArrayHolderSize: Int get() = 0
    override val objectArrayHolderSize: Int get() = 0

    /** 設定された処理。未設定なら null。 */
    private var heldProcess: NativeProcess? = null

    /** 処理が設定されていれば true。確定時の検証に使う（要件 9.4）。 */
    internal val hasProcess: Boolean get() = heldProcess != null

    /**
     * この関数の実体となる処理を設定する（要件 9.2）。登録フェーズなら何度でも置き換えられる。
     *
     * @throws IllegalStateException 確定フェーズにあるとき。処理を変えない（要件 10.5）。
     */
    fun setProcess(process: NativeProcess) {
        owner.vm.requireRegistration { "NativeFunction.setProcess" }
        heldProcess = process
    }

    /**
     * 設定された処理（要件 9.2）。確定フェーズでだけ読める（要件 10.9）。
     *
     * 処理の無いネイティブ関数があると確定できないため、確定フェーズでは常に設定されている（要件 9.4）。
     *
     * @throws IllegalStateException 登録フェーズにあるとき。
     */
    val process: NativeProcess
        get() {
            owner.vm.requireConfirmed("NativeFunction.process")
            return heldProcess ?: throw IllegalStateException("process of native function '$signature' in class '$owner' is not set")
        }
}
