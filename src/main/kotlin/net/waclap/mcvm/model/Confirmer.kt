// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

/**
 * 全関数の検証と一括確定（[McvmModel.confirm] の本体）（要件 9.4, 10.1–10.4, 15.8）。
 *
 * 検証段階で全関数を作成順に調べ、最初の問題で定義エラーを投げる。この段階では何も変更しない（要件 10.3, 13.4）。
 * 全関数が通ったときだけ確定段階で各関数を確定する。確定段階は例外を投げないため、確定は全件か無しかのどちらかになる。
 * クラス初期化子も作成時に関数一覧へ入るため、ほかの関数と同じ検証と確定を受ける（要件 15.8）。
 */
internal object Confirmer {
    /** [functions] を検証し、問題が無ければすべて確定する。例外なしで戻れば全件確定済み。 */
    fun confirm(model: McvmModel, functions: List<McvmFunction>) {
        val resolved = ArrayList<Pair<FrameImage, Array<McvmClass>>>(functions.size)
        for (function in functions) {
            when (function) {
                is FrameImage -> resolved += function to verify(model, function)
                is NativeFunction -> verifyProcess(function)
            }
        }
        for ((image, classPool) in resolved) image.freeze(classPool)
    }

    /**
     * [image] のクラスシグネチャプールを解決し（要件 10.1）、アンカーと例外テーブルを検証する（要件 10.2）。
     *
     * 解決したクラスを長さちょうどの新しい配列で返す。[image] は変更しない。
     */
    private fun verify(model: McvmModel, image: FrameImage): Array<McvmClass> {
        val names = image.classPoolNames
        val classes = Array(names.size) { index ->
            val name = names[index]
            model.findClass(name)
                ?: throw failure(DefinitionError.UNRESOLVED_CLASS, image, "class '$name' at class pool $index is not registered")
        }
        verifyAnchors(image)
        verifyHandlers(image)
        return classes
    }

    /** 各アンカーの位置が定められており、0 以上コードの長さ以下であることを検証する（要件 10.2）。 */
    private fun verifyAnchors(image: FrameImage) {
        val anchors = image.anchorList
        for (anchor in 0..<anchors.size) {
            val pc = anchors[anchor]
            if (pc == FrameImage.UNSET_ANCHOR) {
                throw failure(DefinitionError.UNSET_ANCHOR, image, "anchor $anchor is not placed")
            }
            if (pc !in 0..image.codeSize) {
                throw failure(
                    DefinitionError.ANCHOR_OUT_OF_RANGE,
                    image,
                    "anchor $anchor at $pc is out of code range 0..${image.codeSize}",
                )
            }
        }
    }

    /** 各例外テーブル項目が存在するアンカーを指し、始点の位置が終点の位置以下であることを検証する（要件 10.2）。 */
    private fun verifyHandlers(image: FrameImage) {
        val anchors = image.anchorList
        val table = image.handlerList
        var entry = 0
        while (entry < table.size) {
            val start = table[entry]
            val end = table[entry + 1]
            val handler = table[entry + 2]
            val number = entry / FrameImage.HANDLER_WIDTH
            if (!(anchors hasIndex start) || !(anchors hasIndex end) || !(anchors hasIndex handler)) {
                throw failure(
                    DefinitionError.INVALID_HANDLER,
                    image,
                    "handler $number ($start, $end, $handler) refers to a missing anchor (anchor count ${anchors.size})",
                )
            }
            if (anchors[start] > anchors[end]) {
                throw failure(
                    DefinitionError.INVALID_HANDLER,
                    image,
                    "handler $number ($start, $end, $handler) starts at ${anchors[start]} after its end ${anchors[end]}",
                )
            }
            entry += FrameImage.HANDLER_WIDTH
        }
    }

    /** ネイティブ関数に処理が設定されていることを検証する（要件 9.4, 15.8）。 */
    private fun verifyProcess(function: NativeFunction) {
        if (!function.hasProcess) throw failure(DefinitionError.MISSING_PROCESS, function, "native process is not set")
    }

    /** 関数（クラス名と関数のシグネチャ）と対象を含む確定時の定義エラーを作る（要件 10.3）。 */
    private fun failure(error: DefinitionError, function: McvmFunction, target: String) =
        McvmDefinitionException(error, "function '${function.signature}' in class '${function.owner}': $target")
}
