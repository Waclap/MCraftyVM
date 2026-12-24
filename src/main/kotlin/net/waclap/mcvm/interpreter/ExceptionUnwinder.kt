// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmInstance

/**
 * 例外テーブルの 1 項目が占める要素数（始点アンカー・終点アンカー・ハンドラーアンカーの 3 個組）。
 */
private const val ENTRY_WIDTH = 3

/** [findEntry] が「該当する項目なし」を表す値。 */
internal const val NO_ENTRY = -1

/**
 * `try $0` を実行する: 現在のフレームに例外テーブルの [entry] 番の項目の記録を作る（要件 14.5, 14.12, 14.17, 14.18, 14.19）。
 *
 * 1. [entry] が [image] の例外テーブルの項目数の範囲外なら不正コードの組み込み例外を送出し、記録は変えない（要件 14.17）。
 * 2. 現在のフレームに同じ項目の有効な記録があれば、その記録とそれより後にこのフレームで作られた記録を破棄する。
 *    `tryend` を通らずに try の先頭へ戻るループでも、1 つのフレームで同じ項目の有効な記録を高々 1 つに保つ（要件 14.12）。
 * 3. 8 種類すべてのスタックの現在の位置を、項目番号をタグとして vm-memory の記録領域に記録する（要件 14.5）。
 * 4. source スタックの現在の深さ（無ければ 0）を、記録の番号の位置に書く（vm-source-instructions 要件 5.1）。
 *
 * 記録は、source スタックの深さ（[Mcvm.trySourceDepths]）を除いて、vm-memory の記録領域にある。
 * 検索は現在のフレームの記録だけを対象にするため、呼び出し元・呼び出し先（同じ関数の再帰を含む）の記録とは混ざらない（要件 14.19）。
 * 記録数が上限（`maxStackMarks`）に達していれば vm-memory が `STACK_MARK_OVERFLOW` を通知し、主ループの変換で
 * スタック溢れの組み込み例外になる。解放した場合は記録数が減っているため、超過は既存の記録が無い場合にだけ起き、
 * 既存の記録とスタックは変わらない（要件 14.18）。確保しない。
 *
 * @param image 実行中の関数（現在のフレームの関数定義）。
 * @param entry `$0`（例外テーブルの項目番号）。
 * @param instrStart `try` 命令の先頭位置。不正コード例外の発生位置に使う。
 * @throws VmThrow 項目番号が範囲外のとき。
 */
internal fun Mcvm.beginTry(image: FrameImage, entry: Int, instrStart: Int) {
    requireEntry(image, entry, instrStart)
    val existing = findStackMark(entry)
    if (!existing.isNone) releaseStacks(existing)
    val mark = markStacks(entry)
    trySourceDepths[mark.id] = sourceStack?.depth ?: 0
}

/**
 * `tryend $0` を実行する: 現在のフレームにおける例外テーブルの [entry] 番の項目の記録と、
 * それより後にこのフレームで作られた記録を破棄する（要件 14.13, 14.17, 14.19）。
 *
 * 有効な記録が無ければ何も変えない（要件 14.14）。外側の `tryend` が内側の記録までまとめて破棄した後に
 * 内側の `tryend` を通る場合も安全に何もしない。範囲外の項目番号は不正コードの組み込み例外で、記録は変えない（要件 14.17）。
 * 確保しない。
 *
 * @param image 実行中の関数（現在のフレームの関数定義）。
 * @param entry `$0`（例外テーブルの項目番号）。
 * @param instrStart `tryend` 命令の先頭位置。不正コード例外の発生位置に使う。
 * @throws VmThrow 項目番号が範囲外のとき。
 */
internal fun Mcvm.endTry(image: FrameImage, entry: Int, instrStart: Int) {
    requireEntry(image, entry, instrStart)
    val existing = findStackMark(entry)
    if (!existing.isNone) releaseStacks(existing)
}

/**
 * [entry] が [image] の例外テーブルの項目番号の範囲（`0 until 項目数`）にあることを確かめる（要件 14.17）。
 *
 * 範囲外（負の値を含む）なら、項目番号と項目数を含む不正コードの組み込み例外を、[instrStart] を発生位置として送出する。
 * 例外テーブルは確定後のみの読み出しのため、命令ごとに [FrameImage] から読む（主ループの局所変数を増やさないため）。
 */
private fun Mcvm.requireEntry(image: FrameImage, entry: Int, instrStart: Int) {
    val entryCount = image.exceptionTable.size / ENTRY_WIDTH
    if (entry in 0 until entryCount) return
    throw VmThrow(
        newException(
            BuiltinExceptionKind.INVALID_CODE,
            "exception table entry $entry out of range for size $entryCount",
            image,
            instrStart,
        ),
    )
}

/**
 * 位置 [pos] を範囲に含む例外テーブルの項目のうち、登録順で最初のものの番号を返す（要件 14.3, 14.11）。
 *
 * 規則は `FrameImage.findHandler` と同じ（`anchors[始点] <= pos < anchors[終点]` の最初の項目）だが、
 * 記録を引くためにハンドラーの位置ではなく項目番号を返す。該当なし（例外テーブルが空の場合を含む）は [NO_ENTRY]。
 * 範囲の判定は位置で行うため、アンカーが命令の境界に置かれていることを前提にする（要件 14.11）。
 * 公開済みの `exceptionTable` と `anchors` を走査するだけで確保しない。
 *
 * @param image 例外が起きたフレームの関数定義。
 * @param pos 例外の発生位置（現在のフレームでは命令の先頭、呼び出し元では戻り先の 1 つ前）。
 */
internal fun findEntry(image: FrameImage, pos: Int): Int {
    val table = image.exceptionTable
    if (table.isEmpty()) return NO_ENTRY
    val positions = image.anchors
    var at = 0
    while (at < table.size) {
        if (pos in positions[table[at]] until positions[table[at + 1]]) return at / ENTRY_WIDTH
        at += ENTRY_WIDTH
    }
    return NO_ENTRY
}

/**
 * 現在のフレームで起きた例外 [exception] を例外テーブルで捕捉する。捕捉できなければフレームを巻き戻して呼び出し元で繰り返す
 * （要件 14.3, 14.4, 14.6, 14.7, 14.8, 14.10, 14.15, 14.16）。
 *
 * 各フレームで次を行う。
 * 1. 発生位置（現在のフレームでは [faultPc]、巻き戻した後の呼び出し元では戻り先の 1 つ前＝呼び出し命令の最後のバイト）で
 *    [findEntry] により項目を選ぶ（要件 14.3）。
 * 2. 項目が選ばれ、このフレームにその項目の記録があれば、8 種のスタックを記録の位置へ戻し（下まで取り出していた分は
 *    参照型が null・Int / Long が不定の要素として戻る。要件 14.6）、source スタックを記録した深さまで取り除き
 *    （既に浅ければそのまま。vm-source-instructions 要件 5.2, 5.5）、その記録と後の記録を破棄し（要件 14.4）、
 *    例外オブジェクトを Object スタックに積んでフレームの `pc` をハンドラーの位置にする。
 *    積む空きが無ければこのフレームでは捕捉せず、スタック溢れの組み込み例外に置き換えて伝播へ進む（要件 14.10）。
 * 3. 項目が選ばれたが記録が無ければ（`try` を通らずに区間に入った場合など）捕捉せず、項目番号と元の例外のクラス名を
 *    含む不正コードの組み込み例外に置き換えて伝播へ進む（要件 14.16）。このフレームでの探索はそこで打ち切る。
 * 4. 捕捉しなかったフレームが入口フレーム（`frameDepth == entryDepth`）なら、伝播させる例外を返して活性化の後始末に任せる。
 *    そうでなければ `destroyFrame()`（そのフレームの記録も破棄される。要件 14.15）で破棄して呼び出し元で繰り返す（要件 14.7）。
 *
 * 組み込み例外・`throw`・ネイティブ関数・コマンド実行器に由来する例外はすべてこの経路を通る（要件 14.8）。
 * 命令数上限による打ち切りはここへ渡さない（要件 14.9）。発生位置（`originFunction` / `originPc`）は伝播では更新せず、
 * 例外を置き換えたときだけ新しい例外の位置として記録する。置き換えのとき以外は確保しない。
 *
 * @param exception 起きた例外のオブジェクト。
 * @param faultPc 現在のフレームで例外を起こした命令の先頭位置（呼び出し命令から伝わった例外ではその呼び出し命令の先頭）。
 * @param entryDepth 実行中の活性化の入口フレームのネスト数。これより呼び出し元へは巻き戻さない。
 * @return 捕捉したら null（現在のフレームの `pc` がハンドラーの位置）。捕捉されずに入口フレームに達したら、
 *   活性化へ伝播させる例外オブジェクト（置き換えた場合は置き換え後のもの）。
 */
internal fun Mcvm.unwind(exception: McvmObject, faultPc: Int, entryDepth: Int): McvmObject? {
    var current = exception
    var pos = faultPc
    while (true) {
        val frame = currentFrame ?: return current
        val image = frame.layout as? FrameImage ?: return current
        val entry = findEntry(image, pos)
        if (entry != NO_ENTRY) {
            val mark = findStackMark(entry)
            if (mark.isNone) {
                current = noRecord(entry, current, image, pos)
            } else {
                restoreStacks(mark)
                sourceStack?.rewind(trySourceDepths[mark.id])
                releaseStacks(mark)
                if (stackDepth(StackType.OBJECT) < config.objectStackSize) {
                    pushObject(current)
                    frame.pc = image.anchors[image.exceptionTable[entry * ENTRY_WIDTH + 2]]
                    return null
                }
                current = noRoomForException(entry, image, pos)
            }
        }
        if (frameDepth <= entryDepth) return current
        destroyFrame()
        pos = (currentFrame ?: return current).pc - 1
    }
}

/** 記録の無い項目 [entry] が選ばれたときに伝播させる不正コード例外（要件 14.16）。 */
private fun Mcvm.noRecord(entry: Int, caught: McvmObject, image: FrameImage, pos: Int): McvmObject {
    val className = (caught as? McvmInstance)?.mcvmClass?.name ?: caught.javaClass.name
    return newException(
        BuiltinExceptionKind.INVALID_CODE,
        "no active try record for exception table entry $entry (caught $className)",
        image,
        pos,
    )
}

/** 記録へ戻した後の Object スタックに例外オブジェクトを積む空きが無いときに伝播させるスタック溢れ（要件 14.10）。 */
private fun Mcvm.noRoomForException(entry: Int, image: FrameImage, pos: Int): McvmObject = newException(
    BuiltinExceptionKind.STACK_OVERFLOW,
    "stack overflow: no room for the exception on OBJECT stack at the handler of exception table entry $entry " +
        "(size ${config.objectStackSize})",
    image,
    pos,
)
