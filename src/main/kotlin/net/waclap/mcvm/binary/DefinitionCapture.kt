// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.McvmPhaseException
import net.waclap.mcvm.model.NativeFunction

/**
 * 確定済みの VM のクラス定義を中間レコードとして収集する（要件 1.1–1.7, 2.1–2.4, 9.1–9.4）。
 *
 * 実行状態（クラスメンバーの値・オブジェクト・スタック）と初期化状態は読まない。
 * クラスモデルの読み取りプロパティが返す内部配列は複製してからレコードに入れる。
 */
internal object DefinitionCapture {
    /**
     * [classes] のクラス定義を、対象に含まれる祖先を子より先に並べたレコードの一覧にする。
     *
     * 指定順を保ち、同じクラスの重複指定は最初の 1 回だけ扱う。親が対象外でも親の名前は記録する。
     * VM の確定は自ら行わない。
     *
     * @throws IllegalStateException [vm] が確定していないとき（他の検査より先に行う。要件 2.3, 2.4）。
     * @throws McvmBinaryFormatException [classes] に [vm] 以外のクラスが含まれるとき（[BinaryFormatError.FOREIGN_CLASS]、要件 1.6）。
     */
    fun capture(vm: McvmModel, classes: List<McvmClass>): List<ClassRecord> {
        if (!vm.isConfirmed) throw McvmPhaseException("VM is not confirmed: confirm() before writing")
        val targets = LinkedHashSet<McvmClass>()
        for (clazz in classes) {
            if (clazz.vm !== vm) {
                throw McvmBinaryFormatException(
                    BinaryFormatError.FOREIGN_CLASS,
                    -1,
                    "class '${clazz.name}' is not registered in the VM being written",
                )
            }
            targets += clazz
        }
        val ordered = LinkedHashSet<McvmClass>()
        targets.forEach { ordered.addAncestorsFirst(it, targets) }
        return ordered.map { it.toRecord() }
    }

    /** [clazz] より先に、[targets] に含まれる最も近い祖先（とその祖先）を加える（要件 1.4）。 */
    private fun MutableSet<McvmClass>.addAncestorsFirst(clazz: McvmClass, targets: Set<McvmClass>) {
        if (clazz in this) return
        generateSequence(clazz.parent) { it.parent }
            .firstOrNull { it in targets }
            ?.let { addAncestorsFirst(it, targets) }
        add(clazz)
    }

    private fun McvmClass.toRecord() = ClassRecord(
        name = name,
        parentName = parent?.name,
        memberSize = memberSize,
        fieldSize = fieldSize,
        functions = functions.map { it.toRecord(it.signature.text) },
        initializer = initializer?.toRecord(NativeBinder.CLASS_INITIALIZER),
    )

    private fun McvmFunction.toRecord(signature: String): FunctionRecord = when (this) {
        is FrameImage -> NormalFunctionRecord(
            signature = signature,
            sizes = intArrayOf(
                varListSize,
                longHolderSize,
                stringHolderSize,
                objectHolderSize,
                intArrayHolderSize,
                longArrayHolderSize,
                stringArrayHolderSize,
                objectArrayHolderSize,
            ),
            code = code.copyOf(),
            signaturePool = signaturePool.map { it.text },
            classPool = classPool.map { it.name },
            stringPool = stringPool.toList(),
            longPool = longPool.copyOf(),
            anchors = anchors.copyOf(),
            commandArrays = commandArrays.map { it.toList() },
            exceptionTable = exceptionTable.copyOf(),
        )
        is NativeFunction -> NativeFunctionRecord(signature)
    }
}
