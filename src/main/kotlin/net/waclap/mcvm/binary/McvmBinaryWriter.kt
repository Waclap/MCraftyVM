// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import java.io.OutputStream
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmModel

/**
 * 確定済みの VM のクラス定義をバイナリ形式で書き出す公開の入口（要件 1.1, 1.2, 2.3, 8.2, 8.3）。
 *
 * 明示的に呼ばれたときだけ動作し、データパックやリソースを探索しない。VM の登録内容と確定状態は変えない。
 *
 * vm-interpreter の `Mcvm` は生成時に組み込みの例外クラスを自動登録するため、既定値の `vm.classes` にはそれらも含まれる。
 * そのまま書き出したバイト列を新しい `Mcvm` に読み込むと名前の重複で拒否されるので、`Mcvm` から書き出すときは
 * 自分が登録したクラスだけを `classes` に渡すこと。
 */
object McvmBinaryWriter {
    /**
     * [vm] の [classes]（既定は VM の全クラス）を書き出したバイト列を返す。
     *
     * @throws IllegalStateException [vm] が未確定のとき。
     * @throws McvmBinaryFormatException 他の VM のクラスを含むとき（[BinaryFormatError.FOREIGN_CLASS]）、
     *   または符号化できない文字列を含むとき（[BinaryFormatError.UNENCODABLE_STRING]）。
     */
    fun write(vm: McvmModel, classes: List<McvmClass> = vm.classes): ByteArray =
        RecordEncoder.encode(DefinitionCapture.capture(vm, classes))

    /**
     * [vm] の [classes]（既定は VM の全クラス）を書き出したバイト列を [out] に書く。[out] は閉じない。
     *
     * 誤りがあれば [out] には何も書かない。投げる例外はバイト列を返す版と同じ。
     */
    fun write(vm: McvmModel, out: OutputStream, classes: List<McvmClass> = vm.classes) {
        out.write(write(vm, classes))
    }
}
