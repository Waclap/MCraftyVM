// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import java.util.Collections

/**
 * バイトコードで実装する通常関数の定義（要件 6.1, 6.2）。
 *
 * 生成は [McvmClass.createNormalFun] だけが行う。変数リストと 7 種のホルダーのサイズを、
 * VM メモリがフレームを生成するときに使う形（[net.waclap.mcvm.memory.FrameLayout]）で提供する（要件 6.2）。
 * 各サイズは作成時に検査済みで負にならない（要件 6.4）。
 *
 * 組み立て中のコードは倍々に拡張する [ByteArray] に保持し、[trimCode] で長さちょうどの配列に置き換える（要件 8.7）。
 * 定数プール・コマンド配列・アンカー・例外テーブルも追加順に保持し、追加した位置の番号を返す（要件 7.1–7.10）。
 *
 * 組み立て（追記・詰め・各種の追加とアンカーの変更）は登録フェーズでだけ行え、確定フェーズでは引数の検査より先に
 * [IllegalStateException] で拒否する（要件 10.5）。コード・各プール・アンカー・コマンド配列・例外テーブルとその検索は
 * 確定フェーズでだけ読め、確定時に作った長さちょうどの内部配列をそのまま返す（要件 10.8, 10.9）。
 * [codeSize]・[classPoolNames]・領域サイズは両フェーズで読める（要件 10.9）。
 */
class FrameImage internal constructor(
    owner: McvmClass,
    signature: MethodSignature,
    override val varListSize: Int,
    override val longHolderSize: Int,
    override val stringHolderSize: Int,
    override val objectHolderSize: Int,
    override val intArrayHolderSize: Int,
    override val longArrayHolderSize: Int,
    override val stringArrayHolderSize: Int,
    override val objectArrayHolderSize: Int,
) : McvmFunction(owner, signature) {
    /** コードを保持する領域。先頭 [codeSize] バイトが有効で、詰めるまでは余分な領域を含む。 */
    private var codeBuffer: ByteArray = EMPTY_CODE

    /** 現在のコードの長さ（要件 8.6）。両フェーズで読める（要件 10.9）。 */
    var codeSize: Int = 0
        private set

    /**
     * コードの内容（要件 10.8）。長さは [codeSize] に等しい。
     *
     * 確定時に詰めた内部配列そのものを返す（確保なし）。読み取り専用として扱うこと。
     *
     * @throws IllegalStateException 登録フェーズにあるとき（要件 10.9）。
     */
    val code: ByteArray
        get() {
            owner.vm.requireConfirmed("FrameImage.code")
            return codeBuffer
        }

    /**
     * バイト値（0〜255）をコードの末尾に順に追記する（要件 8.1）。
     *
     * 1 つでも範囲外の値があれば [DefinitionError.INVALID_BYTE] で追記全体を拒否し、コードを変更しない（要件 8.2）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun append(vararg bytes: Int) {
        owner.vm.requireRegistration { "FrameImage.append" }
        for (value in bytes) {
            if (value !in BYTE_RANGE) {
                throw McvmDefinitionException(DefinitionError.INVALID_BYTE, "$value in ${signature.text}")
            }
        }
        ensureCapacity(bytes.size)
        for (value in bytes) put(value)
    }

    /**
     * バイト列をコードの末尾にそのまま追記する（要件 8.1）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun append(bytes: ByteArray) {
        owner.vm.requireRegistration { "FrameImage.append" }
        ensureCapacity(bytes.size)
        bytes.copyInto(codeBuffer, codeSize)
        codeSize += bytes.size
    }

    /**
     * 可変長インデックス（0〜0x7FFF）を追記する（要件 8.3）。
     *
     * 0x7F 以下は 1 バイト、それより大きければ最上位ビットを 1 にした 2 バイトのビッグエンディアン形式とする。
     * 範囲外は [DefinitionError.OPERAND_OUT_OF_RANGE] で拒否する（要件 8.5）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun appendIndex(value: Int) {
        owner.vm.requireRegistration { "FrameImage.appendIndex" }
        when (value) {
            in SHORT_INDEX_RANGE -> {
                ensureCapacity(1)
                put(value)
            }
            in LONG_INDEX_RANGE -> {
                ensureCapacity(2)
                put(LONG_INDEX_FLAG or (value shr 8))
                put(value and 0xFF)
            }
            else -> throw outOfRange("index", value)
        }
    }

    /**
     * 2 バイト定数（0〜0xFFFF）をビッグエンディアンで追記する（要件 8.4）。範囲外は拒否する（要件 8.5）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun appendConst2(value: Int) {
        owner.vm.requireRegistration { "FrameImage.appendConst2" }
        if (value !in CONST2_RANGE) throw outOfRange("const2", value)
        ensureCapacity(2)
        put(value shr 8)
        put(value and 0xFF)
    }

    /**
     * 4 バイト定数（任意の Int）をビッグエンディアンで追記する（要件 8.4）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun appendConst4(value: Int) {
        owner.vm.requireRegistration { "FrameImage.appendConst4" }
        ensureCapacity(4)
        put(value ushr 24)
        put((value ushr 16) and 0xFF)
        put((value ushr 8) and 0xFF)
        put(value and 0xFF)
    }

    /**
     * コードの内容を変えずに、保持する領域をコードの長さちょうどに縮める（要件 8.7）。登録フェーズなら詰めた後も追記できる（要件 8.8）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun trimCode() {
        owner.vm.requireRegistration { "FrameImage.trimCode" }
        shrinkCode()
    }

    // --- 定数プール（要件 7.1–7.3, 7.9, 7.10） ---

    private val signatureList = ArrayList<MethodSignature>()
    private val classNameList = ArrayList<String>()
    private val stringList = ArrayList<String>()
    private val longList = ArrayList<Long>()
    private val commandArrayList = ArrayList<Array<String>>()

    /** 組み立て中のアンカーテーブル（アンカー番号 → 位置、位置未定は -1）。確定時の検証で読む。 */
    internal val anchorList = IntList()

    /** 組み立て中の例外テーブル（始点・終点・ジャンプ先のアンカー番号の 3 個組）。確定時の検証で読む。 */
    internal val handlerList = IntList()

    // 確定時に作る長さちょうどの配列（要件 10.4, 10.8）。登録フェーズでは空のまま読まれない。
    private var confirmedSignatures: Array<MethodSignature> = EMPTY_SIGNATURES
    private var confirmedClasses: Array<McvmClass> = EMPTY_CLASSES
    private var confirmedStrings: Array<String> = EMPTY_STRINGS
    private var confirmedLongs: LongArray = EMPTY_LONGS
    private var confirmedCommandArrays: Array<Array<String>> = EMPTY_COMMAND_ARRAYS
    private var confirmedAnchors: IntArray = EMPTY_INTS
    private var confirmedHandlers: IntArray = EMPTY_INTS

    /**
     * 解決済みのシグネチャプール（追加順）（要件 10.8）。確定時に作った内部配列そのものを返す。読み取り専用として扱うこと。
     *
     * @throws IllegalStateException 登録フェーズにあるとき（要件 10.9）。
     */
    val signaturePool: Array<MethodSignature>
        get() {
            owner.vm.requireConfirmed("FrameImage.signaturePool")
            return confirmedSignatures
        }

    /**
     * 解決済みのクラスシグネチャプール（追加順）（要件 10.1, 10.8）。各要素は登録済みのクラスへの直接の参照。
     * 確定時に作った内部配列そのものを返す。読み取り専用として扱うこと。
     *
     * @throws IllegalStateException 登録フェーズにあるとき（要件 10.9）。
     */
    val classPool: Array<McvmClass>
        get() {
            owner.vm.requireConfirmed("FrameImage.classPool")
            return confirmedClasses
        }

    /**
     * 文字列プール（追加順）（要件 10.8）。確定時に作った内部配列そのものを返す。読み取り専用として扱うこと。
     *
     * @throws IllegalStateException 登録フェーズにあるとき（要件 10.9）。
     */
    val stringPool: Array<String>
        get() {
            owner.vm.requireConfirmed("FrameImage.stringPool")
            return confirmedStrings
        }

    /**
     * Long プール（追加順）（要件 10.8）。確定時に作った内部配列そのものを返す。読み取り専用として扱うこと。
     *
     * @throws IllegalStateException 登録フェーズにあるとき（要件 10.9）。
     */
    val longPool: LongArray
        get() {
            owner.vm.requireConfirmed("FrameImage.longPool")
            return confirmedLongs
        }

    /**
     * コマンド配列の一覧（追加順）（要件 10.8）。確定時に作った内部配列そのものを返す。読み取り専用として扱うこと。
     *
     * @throws IllegalStateException 登録フェーズにあるとき（要件 10.9）。
     */
    val commandArrays: Array<Array<String>>
        get() {
            owner.vm.requireConfirmed("FrameImage.commandArrays")
            return confirmedCommandArrays
        }

    /**
     * アンカー番号 → 位置（要件 10.8）。確定フェーズでは全要素が 0 以上 [codeSize] 以下。
     * 確定時に作った内部配列そのものを返す。読み取り専用として扱うこと。
     *
     * @throws IllegalStateException 登録フェーズにあるとき（要件 10.9）。
     */
    val anchors: IntArray
        get() {
            owner.vm.requireConfirmed("FrameImage.anchors")
            return confirmedAnchors
        }

    /**
     * 例外テーブル（要件 10.8）。（始点・終点・ジャンプ先のアンカー番号）の 3 個組を追加順に並べる。
     * 確定時に作った内部配列そのものを返す。読み取り専用として扱うこと。
     *
     * @throws IllegalStateException 登録フェーズにあるとき（要件 10.9）。
     */
    val exceptionTable: IntArray
        get() {
            owner.vm.requireConfirmed("FrameImage.exceptionTable")
            return confirmedHandlers
        }

    /** クラスシグネチャプールのクラス名（追加順、読み取り専用ビュー）。両フェーズで読める（要件 10.9）。 */
    val classPoolNames: List<String> = Collections.unmodifiableList(classNameList)

    /**
     * メソッドシグネチャをシグネチャプールに追加し、その番号を返す（要件 7.1）。
     *
     * 追加時に VM のシグネチャ表で解析・intern する（要件 7.2）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     * @throws McvmDefinitionException 文法違反（[DefinitionError.INVALID_SIGNATURE]、プールは不変）、
     *   要素数が 0x8000 を超える（[DefinitionError.POOL_LIMIT_EXCEEDED]）とき（要件 7.2, 7.9）。
     */
    fun addSignaturePool(text: String): Int {
        owner.vm.requireRegistration { "FrameImage.addSignaturePool" }
        return appendSignatures(arrayOf(text))
    }

    /**
     * メソッドシグネチャを順にシグネチャプールに追加し、最初の番号を返す（要件 7.1）。
     *
     * 全要素を解析・検査してから追加するため、1 つでも不正ならプールは変わらない（要件 7.2, 7.9）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun addSignaturePools(vararg texts: String): Int {
        owner.vm.requireRegistration { "FrameImage.addSignaturePools" }
        return appendSignatures(texts)
    }

    private fun appendSignatures(texts: Array<out String>): Int {
        checkIndexedLimit(signatureList.size, texts.size, "signature pool")
        val parsed = texts.map { owner.vm.signature(it) }
        return signatureList.appendAll(parsed)
    }

    /**
     * クラスシグネチャ（`^{クラス名}`）をクラスシグネチャプールに追加し、その番号を返す（要件 7.1）。
     *
     * 追加時に文法を検証してクラス名を保持する。クラスへの解決は確定時に行うため、未登録のクラス名も受け付ける（要件 7.3）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     * @throws McvmDefinitionException 文法違反（[DefinitionError.INVALID_SIGNATURE]、プールは不変）、
     *   要素数が 0x8000 を超える（[DefinitionError.POOL_LIMIT_EXCEEDED]）とき（要件 7.3, 7.9）。
     */
    fun addClassPool(text: String): Int {
        owner.vm.requireRegistration { "FrameImage.addClassPool" }
        return appendClassNames(arrayOf(text))
    }

    /**
     * クラスシグネチャを順にクラスシグネチャプールに追加し、最初の番号を返す。全要素を検証してから追加する（要件 7.1, 7.3, 7.9）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun addClassPools(vararg texts: String): Int {
        owner.vm.requireRegistration { "FrameImage.addClassPools" }
        return appendClassNames(texts)
    }

    private fun appendClassNames(texts: Array<out String>): Int {
        checkIndexedLimit(classNameList.size, texts.size, "class pool")
        val names = texts.map { SignatureParser.parseClassSignature(it) }
        return classNameList.appendAll(names)
    }

    /**
     * 文字列を文字列プールに追加し、その番号を返す（要件 7.1, 7.10）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun addStringPool(value: String): Int {
        owner.vm.requireRegistration { "FrameImage.addStringPool" }
        return appendStrings(listOf(value))
    }

    /**
     * 文字列を順に文字列プールに追加し、最初の番号を返す。4 バイト定数で参照できる範囲まで追加できる（要件 7.1, 7.10）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun addStringPools(vararg values: String): Int {
        owner.vm.requireRegistration { "FrameImage.addStringPools" }
        return appendStrings(values.asList())
    }

    private fun appendStrings(values: List<String>): Int {
        checkConstLimit(stringList.size, values.size, "string pool")
        return stringList.appendAll(values)
    }

    /**
     * Long 値を Long プールに追加し、その番号を返す（要件 7.1, 7.10）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun addLongPool(value: Long): Int {
        owner.vm.requireRegistration { "FrameImage.addLongPool" }
        return appendLongs(listOf(value))
    }

    /**
     * Long 値を順に Long プールに追加し、最初の番号を返す。4 バイト定数で参照できる範囲まで追加できる（要件 7.1, 7.10）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun addLongPools(vararg values: Long): Int {
        owner.vm.requireRegistration { "FrameImage.addLongPools" }
        return appendLongs(values.asList())
    }

    private fun appendLongs(values: List<Long>): Int {
        checkConstLimit(longList.size, values.size, "long pool")
        return longList.appendAll(values)
    }

    // --- コマンド配列（要件 7.4, 7.9） ---

    /**
     * コマンドの並びを 1 個のコマンド配列として追加し、その番号を返す（要件 7.4）。
     *
     * 渡された配列は複製して保持する。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     * @throws McvmDefinitionException コマンド配列の数が 0x8000 を超える（[DefinitionError.POOL_LIMIT_EXCEEDED]）とき（要件 7.9）。
     */
    fun addCommandArray(vararg commands: String): Int {
        owner.vm.requireRegistration { "FrameImage.addCommandArray" }
        checkIndexedLimit(commandArrayList.size, 1, "command arrays")
        commandArrayList += arrayOf(*commands)
        return commandArrayList.lastIndex
    }

    // --- アンカー（要件 7.5, 7.6, 7.9） ---

    /**
     * 位置 [pc] のアンカーを追加し、その番号を返す（要件 7.5）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     * @throws McvmDefinitionException [pc] が負（[DefinitionError.OPERAND_OUT_OF_RANGE]）、
     *   アンカーの数が 0x8000 を超える（[DefinitionError.POOL_LIMIT_EXCEEDED]）とき（要件 7.9）。
     */
    fun addAnchor(pc: Int): Int {
        owner.vm.requireRegistration { "FrameImage.addAnchor" }
        checkPosition(pc)
        return newAnchor(pc)
    }

    /**
     * 位置未定のアンカーを追加し、その番号を返す（要件 7.6）。位置は [placeAnchor] か [setAnchor] で定める。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     */
    fun createAnchor(): Int {
        owner.vm.requireRegistration { "FrameImage.createAnchor" }
        return newAnchor(UNSET_ANCHOR)
    }

    /**
     * アンカー [anchor] の位置を現在のコード末尾（[codeSize]）に定める（要件 7.6）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     * @throws McvmDefinitionException 存在しないアンカー番号（[DefinitionError.INVALID_ANCHOR]）のとき。
     */
    fun placeAnchor(anchor: Int) {
        owner.vm.requireRegistration { "FrameImage.placeAnchor" }
        moveAnchor(anchor, codeSize)
    }

    /**
     * アンカー [anchor] の位置を [pc] に定める（要件 7.6）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     * @throws McvmDefinitionException 存在しないアンカー番号（[DefinitionError.INVALID_ANCHOR]）、
     *   負の位置（[DefinitionError.OPERAND_OUT_OF_RANGE]）のとき。
     */
    fun setAnchor(anchor: Int, pc: Int) {
        owner.vm.requireRegistration { "FrameImage.setAnchor" }
        moveAnchor(anchor, pc)
    }

    private fun moveAnchor(anchor: Int, pc: Int) {
        if (!(anchorList hasIndex anchor)) {
            throw McvmDefinitionException(DefinitionError.INVALID_ANCHOR, "anchor $anchor in ${signature.text}")
        }
        checkPosition(pc)
        anchorList[anchor] = pc
    }

    private fun newAnchor(pc: Int): Int {
        checkIndexedLimit(anchorList.size, 1, "anchors")
        anchorList += pc
        return anchorList.size - 1
    }

    // --- 例外テーブル（要件 7.7, 7.8） ---

    /**
     * 始点・終点・ジャンプ先のアンカー番号で例外テーブルの項目を追加し、項目の番号を返す（要件 7.7）。
     *
     * アンカーが存在するかどうかは確定時に検査する（要件 10.2）。
     *
     * @throws IllegalStateException 確定フェーズにあるとき（要件 10.5）。
     * @throws McvmDefinitionException 負のアンカー番号（[DefinitionError.INVALID_ANCHOR]）のとき。
     */
    fun addExceptionHandler(startAnchor: Int, endAnchor: Int, handlerAnchor: Int): Int {
        owner.vm.requireRegistration { "FrameImage.addExceptionHandler" }
        if (startAnchor < 0 || endAnchor < 0 || handlerAnchor < 0) {
            throw McvmDefinitionException(
                DefinitionError.INVALID_ANCHOR,
                "handler ($startAnchor, $endAnchor, $handlerAnchor) in ${signature.text}",
            )
        }
        handlerList += startAnchor
        handlerList += endAnchor
        handlerList += handlerAnchor
        return handlerList.size / HANDLER_WIDTH - 1
    }

    /**
     * 位置 [pc] を範囲（始点以上・終点未満）に含む例外テーブルの項目のうち、最初に追加されたもののジャンプ先の位置を返す（要件 7.8）。
     *
     * 該当がなければ -1 を返す。確定時に作った配列だけを読み、確保を行わない（要件 10.8, 14.1）。
     *
     * @throws IllegalStateException 登録フェーズにあるとき（要件 10.9）。
     */
    fun findHandler(pc: Int): Int {
        owner.vm.requireConfirmed("FrameImage.findHandler")
        val table = confirmedHandlers
        val positions = confirmedAnchors
        var entry = 0
        while (entry < table.size) {
            if (positions[table[entry]] <= pc && pc < positions[table[entry + 1]]) return positions[table[entry + 2]]
            entry += HANDLER_WIDTH
        }
        return NO_HANDLER
    }

    // --- 確定（要件 10.4） ---

    /**
     * 検証済みのこの関数を確定する。[Confirmer] が全関数の検証を終えた後にだけ呼ぶ（要件 10.3, 10.4）。
     *
     * 解決したクラス [resolvedClasses] と各プールを長さちょうどの配列として保持し、未詰めのコードを詰める。例外を投げない。
     * 組み立て用のリストは以後使わないため空にする（クラス名の一覧は [classPoolNames] のために残す）。
     */
    internal fun freeze(resolvedClasses: Array<McvmClass>) {
        shrinkCode()
        confirmedSignatures = signatureList.toTypedArray()
        confirmedClasses = resolvedClasses
        confirmedStrings = stringList.toTypedArray()
        confirmedLongs = longList.toLongArray()
        confirmedCommandArrays = commandArrayList.toTypedArray()
        confirmedAnchors = anchorList.toIntArray()
        confirmedHandlers = handlerList.toIntArray()
        signatureList.release()
        stringList.release()
        longList.release()
        commandArrayList.release()
    }

    /** 可変長インデックスで参照する要素の数が 0x8000 を超えないことを検査する（要件 7.9）。 */
    private fun checkIndexedLimit(current: Int, adding: Int, kind: String) {
        if (adding > INDEXED_LIMIT - current) {
            throw McvmDefinitionException(DefinitionError.POOL_LIMIT_EXCEEDED, "$kind in ${signature.text}")
        }
    }

    /** 4 バイト定数で参照する要素の番号が Int の範囲に収まることを検査する（要件 7.10）。 */
    private fun checkConstLimit(current: Int, adding: Int, kind: String) {
        if (adding > Int.MAX_VALUE - 1 - current) {
            throw McvmDefinitionException(DefinitionError.POOL_LIMIT_EXCEEDED, "$kind in ${signature.text}")
        }
    }

    /** 位置が負でないことを検査する（要件 7.6）。 */
    private fun checkPosition(pc: Int) {
        if (pc < 0) throw outOfRange("pc", pc)
    }

    /** [values] を末尾に追加し、最初の要素の番号を返す。 */
    private fun <T> ArrayList<T>.appendAll(values: List<T>): Int {
        val first = size
        addAll(values)
        return first
    }

    /** 確定後に使わなくなった組み立て用のリストを空にし、領域を解放する。 */
    private fun ArrayList<*>.release() {
        clear()
        trimToSize()
    }

    /** コードを保持する領域を長さちょうどに縮める（要件 8.7）。 */
    private fun shrinkCode() {
        if (codeBuffer.size != codeSize) codeBuffer = codeBuffer.copyOf(codeSize)
    }

    /** 追記前に [additional] バイト分の空きを倍々の拡張で確保する。 */
    private fun ensureCapacity(additional: Int) {
        val required = codeSize + additional
        val buffer = codeBuffer
        if (required <= buffer.size) return
        var capacity = maxOf(buffer.size, MIN_CAPACITY)
        while (capacity < required) capacity = if (capacity > Int.MAX_VALUE / 2) required else capacity * 2
        codeBuffer = buffer.copyOf(capacity)
    }

    /** 容量確保済みの領域に 1 バイト書き込む。 */
    private fun put(value: Int) {
        codeBuffer[codeSize++] = value.toByte()
    }

    private fun outOfRange(kind: String, value: Int) =
        McvmDefinitionException(DefinitionError.OPERAND_OUT_OF_RANGE, "$kind $value in ${signature.text}")

    internal companion object {
        /** 位置未定のアンカーを表す内部の値。 */
        const val UNSET_ANCHOR = -1

        /** 例外テーブルの 1 項目を構成する Int の個数（始点・終点・ジャンプ先）。 */
        const val HANDLER_WIDTH = 3

        private val EMPTY_CODE = ByteArray(0)
        private val EMPTY_SIGNATURES = emptyArray<MethodSignature>()
        private val EMPTY_CLASSES = emptyArray<McvmClass>()
        private val EMPTY_STRINGS = emptyArray<String>()
        private val EMPTY_LONGS = LongArray(0)
        private val EMPTY_COMMAND_ARRAYS = emptyArray<Array<String>>()
        private val EMPTY_INTS = IntArray(0)
        private const val MIN_CAPACITY = 16
        private const val LONG_INDEX_FLAG = 0x80
        private val BYTE_RANGE = 0..0xFF
        private val SHORT_INDEX_RANGE = 0..0x7F
        private val LONG_INDEX_RANGE = 0x80..0x7FFF
        private val CONST2_RANGE = 0..0xFFFF
        private const val INDEXED_LIMIT = 0x8000
        private const val NO_HANDLER = -1
    }
}
