// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmDefinitionException
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.NativeProcess

/**
 * 中間レコードを、クラスモデルの公開のビルダー API で VM に登録する（要件 4.1–4.6, 5.1–5.3, 6.6, 6.7, 9.4–9.7）。
 *
 * 登録の前に、名前の重複・未知の親・ネイティブ処理の不在をすべて検査し、いずれかがあれば VM を変更せずに拒否する。
 * 登録中にクラスモデルが定義エラーを通知したら [BinaryFormatError.DEFINITION_REJECTED] で中止し、それまでの登録は残す。
 * VM の確定は行わず、初期化状態にも触れない。
 */
internal object DefinitionLoader {
    /**
     * [records] を記録順に [vm] へ登録し、作成したクラスを記録順に返す。
     *
     * @throws McvmBinaryFormatException 事前検査の誤り（[BinaryFormatError.DUPLICATE_CLASS]・[BinaryFormatError.UNKNOWN_PARENT]・
     *   [BinaryFormatError.UNBOUND_NATIVE]。VM は不変）、またはクラスモデルによる登録の拒否（[BinaryFormatError.DEFINITION_REJECTED]）。
     */
    fun load(vm: McvmModel, records: List<ClassRecord>, natives: NativeBinder): List<McvmClass> {
        val processes = precheck(vm, records, natives).iterator()
        return records.map { record -> register(vm, record, processes) }
    }

    /** 登録前の検査。ネイティブ関数・ネイティブの初期化子に結び付ける処理を、登録で出会う順に返す。 */
    private fun precheck(vm: McvmModel, records: List<ClassRecord>, natives: NativeBinder): List<NativeProcess> {
        val seen = HashSet<String>()
        val processes = ArrayList<NativeProcess>()
        for (record in records) {
            if (record.name in seen || vm.findClass(record.name) != null) {
                throw McvmBinaryFormatException(
                    BinaryFormatError.DUPLICATE_CLASS, record.offset, "class '${record.name}' is already defined",
                )
            }
            val parentName = record.parentName
            if (parentName != null && parentName !in seen && vm.findClass(parentName) == null) {
                throw McvmBinaryFormatException(
                    BinaryFormatError.UNKNOWN_PARENT, record.offset,
                    "parent '$parentName' of class '${record.name}' is neither defined earlier nor registered in the VM",
                )
            }
            seen += record.name
            for (function in record.allFunctions) {
                if (function !is NativeFunctionRecord) continue
                processes += natives.bind(record.name, function.signature) ?: throw McvmBinaryFormatException(
                    BinaryFormatError.UNBOUND_NATIVE, function.offset,
                    "no native process for '${function.signature}' in class '${record.name}'",
                )
            }
        }
        return processes
    }

    /** 関数を記録順に並べ、初期化子があれば最後に加えた一覧（登録と同じ順）。 */
    private val ClassRecord.allFunctions: List<FunctionRecord> get() = initializer?.let { functions + it } ?: functions

    private fun register(vm: McvmModel, record: ClassRecord, processes: Iterator<NativeProcess>): McvmClass {
        val clazz = rejecting(record.offset, { "class '${record.name}'" }) {
            val parent = record.parentName?.let { name ->
                checkNotNull(vm.findClass(name)) { "parent '$name' disappeared after the precheck" }
            }
            vm.createClass(record.name, parent, record.memberSize, record.fieldSize)
        }
        for (function in record.functions) {
            clazz.registering(function) {
                when (function) {
                    is NormalFunctionRecord -> with(function.sizes) {
                        createNormalFun(function.signature, this[0], this[1], this[2], this[3], this[4], this[5], this[6], this[7])
                    }.fill(function)
                    is NativeFunctionRecord -> createNativeFun(function.signature).setProcess(processes.next())
                }
            }
        }
        record.initializer?.let { initializer ->
            clazz.registering(initializer) {
                when (initializer) {
                    is NormalFunctionRecord -> with(initializer.sizes) {
                        createClassInitializer(this[0], this[1], this[2], this[3], this[4], this[5], this[6], this[7])
                    }.fill(initializer)
                    is NativeFunctionRecord -> createNativeClassInitializer().setProcess(processes.next())
                }
            }
        }
        return clazz
    }

    /** 記録順に追記・追加して、各番号を書き出し時と同じにする（要件 4.4, 4.6）。 */
    private fun FrameImage.fill(record: NormalFunctionRecord) {
        append(record.code)
        record.signaturePool.forEach { addSignaturePool(it) }
        record.classPool.forEach { addClassPool("^$it") }
        record.stringPool.forEach { addStringPool(it) }
        record.longPool.forEach { addLongPool(it) }
        record.commandArrays.forEach { addCommandArray(*it.toTypedArray()) }
        record.anchors.forEach { addAnchor(it) }
        record.exceptionTable.asList().chunked(3).forEach { (start, end, handler) -> addExceptionHandler(start, end, handler) }
    }

    private inline fun McvmClass.registering(function: FunctionRecord, block: McvmClass.() -> Unit) =
        rejecting(function.offset, { "function '${function.signature}' in class '$name'" }) { block() }

    /** [block] 中の定義エラーを、区画位置 [offset] の [BinaryFormatError.DEFINITION_REJECTED] にする（要件 6.7）。 */
    private inline fun <T> rejecting(offset: Int, subject: () -> String, block: () -> T): T =
        try {
            block()
        } catch (e: McvmDefinitionException) {
            throw McvmBinaryFormatException(BinaryFormatError.DEFINITION_REJECTED, offset, "${subject()}: ${e.message}", e)
        }
}
