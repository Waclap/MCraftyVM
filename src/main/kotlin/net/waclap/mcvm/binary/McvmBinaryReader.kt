// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import java.io.InputStream
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.McvmPhaseException

/**
 * バイナリ形式のバイト列を読み、クラス定義を未確定の VM に登録する公開の入口（要件 4.1, 4.5, 4.7, 8.2, 8.3）。
 *
 * 明示的に呼ばれたときだけ動作し、データパックやリソースを探索しない。読み込みは VM を確定しないため、
 * 戻り値のクラスを使う前に呼び出し側が `vm.confirm()` を呼ぶ。
 */
object McvmBinaryReader {
    /**
     * [bytes] を復号して [vm] に登録し、作成したクラスを記録順に返す。
     *
     * ネイティブ関数・ネイティブの初期化子の処理は [natives]（既定は処理を返さない [NativeBinder.NONE]）から得る。
     *
     * @throws IllegalStateException [vm] が確定済みのとき。復号より前に検査し、何も登録しない。
     * @throws McvmBinaryFormatException 形式の誤り・事前検査の誤り（いずれも VM は不変）、
     *   またはクラスモデルによる登録の拒否（[BinaryFormatError.DEFINITION_REJECTED]）。
     */
    fun read(vm: McvmModel, bytes: ByteArray, natives: NativeBinder = NativeBinder.NONE): List<McvmClass> {
        if (vm.isConfirmed) throw McvmPhaseException("VM is already confirmed: read into an unconfirmed VM")
        return DefinitionLoader.load(vm, RecordDecoder.decode(bytes), natives)
    }

    /**
     * [input] から全バイトを読み、バイト列を受け取る版と同じ処理を行う。[input] は閉じない。
     *
     * 確定済みの VM なら、[input] を読む前に拒否する。投げる例外はバイト列を受け取る版と同じ。
     */
    fun read(vm: McvmModel, input: InputStream, natives: NativeBinder = NativeBinder.NONE): List<McvmClass> {
        if (vm.isConfirmed) throw McvmPhaseException("VM is already confirmed: read into an unconfirmed VM")
        return read(vm, input.readAllBytes(), natives)
    }
}
