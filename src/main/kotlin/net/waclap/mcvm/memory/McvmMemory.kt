// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.memory

/**
 * VM 1 個が持つメモリ領域とその基本操作（要件 1.5, 2.x, 7.3, 12.3）。
 *
 * 作成時に [config] どおりの全領域（8 種の型別スタック、変数リスト、ホルダー 7 種、
 * スタック位置の記録領域とタグ領域）を確保し、以後は再確保・拡張しない（要件 1.5）。
 * 操作はすべて「検査 → 状態変更」の順で行い、異常時は状態を変えずに [McvmMemoryException] を投げる（要件 12.3）。
 *
 * スタックの異常の番号と上限:
 * - [MemoryFault.STACK_OVERFLOW]: index = 現在の要素数、limit = スタックの容量
 * - [MemoryFault.STACK_UNDERFLOW]: index = 要求した深さ（最上位 = 0）、limit = 現在の要素数
 *
 * 上位層（vm-class-model の `McvmModel`、vm-interpreter の `Mcvm`）が継承するため `open class` とするが、
 * JIT のインライン化を妨げないようメンバーは `open` にしない。単一スレッドからの利用を前提とし、同期を行わない。
 */
open class McvmMemory(val config: McvmConfig = McvmConfig()) {
    // ---- 型別スタック 8 種（要件 2.1）とそれぞれのトップ（= 現在の要素数） ----

    internal val intStack: IntArray = IntArray(config.intStackSize)
    internal val longStack: LongArray = LongArray(config.longStackSize)
    internal val stringStack: Array<String?> = arrayOfNulls(config.stringStackSize)
    internal val objectStack: Array<McvmObject?> = arrayOfNulls(config.objectStackSize)
    internal val intArrayStack: Array<IntArray?> = arrayOfNulls(config.intArrayStackSize)
    internal val longArrayStack: Array<LongArray?> = arrayOfNulls(config.longArrayStackSize)
    internal val stringArrayStack: Array<StringArray?> = arrayOfNulls(config.stringArrayStackSize)
    internal val objectArrayStack: Array<McvmObjectArray?> = arrayOfNulls(config.objectArrayStackSize)

    internal var intTop: Int = 0
    internal var longTop: Int = 0
    internal var stringTop: Int = 0
    internal var objectTop: Int = 0
    internal var intArrayTop: Int = 0
    internal var longArrayTop: Int = 0
    internal var stringArrayTop: Int = 0
    internal var objectArrayTop: Int = 0

    // ---- 変数リストとホルダー 7 種の共有領域（要件 5.1） ----

    internal val varList: IntArray = IntArray(config.varListSize)
    internal val longHolders: LongArray = LongArray(config.longHolderSize)
    internal val stringHolders: Array<String?> = arrayOfNulls(config.stringHolderSize)
    internal val objectHolders: Array<McvmObject?> = arrayOfNulls(config.objectHolderSize)
    internal val intArrayHolders: Array<IntArray?> = arrayOfNulls(config.intArrayHolderSize)
    internal val longArrayHolders: Array<LongArray?> = arrayOfNulls(config.longArrayHolderSize)
    internal val stringArrayHolders: Array<StringArray?> = arrayOfNulls(config.stringArrayHolderSize)
    internal val objectArrayHolders: Array<McvmObjectArray?> = arrayOfNulls(config.objectArrayHolderSize)

    // ---- 各領域のベースインデックス（要件 6.2, 6.6）: 現在フレームが無ければ 0 ----

    internal var varListBase: Int = 0
    internal var longHolderBase: Int = 0
    internal var stringHolderBase: Int = 0
    internal var objectHolderBase: Int = 0
    internal var intArrayHolderBase: Int = 0
    internal var longArrayHolderBase: Int = 0
    internal var stringArrayHolderBase: Int = 0
    internal var objectArrayHolderBase: Int = 0

    // ---- スタック位置の記録（要件 8.x）: 記録 i の 8 トップは [i * 8, i * 8 + 8)（StackType.ordinal 順） ----

    internal val markTops: IntArray = IntArray(Math.multiplyExact(config.maxStackMarks, STACK_TYPE_COUNT))

    /** 記録 i のタグ（タグなしは -1）。 */
    internal val markTags: IntArray = IntArray(config.maxStackMarks)

    /** 現在有効な記録の数。生成するフレームの [Frame.markBase] になる。 */
    internal var markCount: Int = 0

    // ---- フレーム（要件 6.x） ----

    /** 現在のフレーム（無ければ null）。呼び出し元へは [Frame.caller] で連鎖する（要件 6.8）。 */
    var currentFrame: Frame? = null
        private set

    /** 現在のフレームのネスト数（= 現在フレームから呼び出し元をたどった数）（要件 6.8）。 */
    var frameDepth: Int = 0
        private set

    // ---- 変数リスト・ホルダーのアクセサ（要件 5.2–5.5, 7.3） ----
    // 現在フレームのベースからの番号で `vm.vars[n]` の形で読み書きする。value class なので取得しても確保しない。

    /** 現在フレームの変数リスト（Int）。 */
    val vars: VarList get() = VarList(this)

    /** 現在フレームの Long ホルダー。 */
    val longHolder: LongHolder get() = LongHolder(this)

    /** 現在フレームの String ホルダー。 */
    val stringHolder: StringHolder get() = StringHolder(this)

    /** 現在フレームの Object ホルダー。 */
    val objectHolder: ObjectHolder get() = ObjectHolder(this)

    /** 現在フレームの IntArray ホルダー。 */
    val intArrayHolder: IntArrayHolder get() = IntArrayHolder(this)

    /** 現在フレームの LongArray ホルダー。 */
    val longArrayHolder: LongArrayHolder get() = LongArrayHolder(this)

    /** 現在フレームの StringArray ホルダー。 */
    val stringArrayHolder: StringArrayHolder get() = StringArrayHolder(this)

    /** 現在フレームの ObjectArray ホルダー。 */
    val objectArrayHolder: ObjectArrayHolder get() = ObjectArrayHolder(this)

    // ---- Int スタック（要件 2.1–2.4, 2.7, 2.8） ----

    /** Int スタックに [value] を積む。満杯なら [MemoryFault.STACK_OVERFLOW]。 */
    fun pushInt(value: Int) {
        val top = intTop
        if (top == intStack.size) throw overflow(StackType.INT, top, intStack.size)
        intStack[top] = value
        intTop = top + 1
    }

    /** Int スタックの最上位を取り出す。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun popInt(): Int {
        val top = intTop
        if (top == 0) throw underflow(StackType.INT, top)
        val newTop = top - 1
        intTop = newTop
        return intStack[newTop]
    }

    /** Int スタックの最上位を変えずに返す。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun peekInt(): Int {
        val top = intTop
        if (top == 0) throw underflow(StackType.INT, top)
        return intStack[top - 1]
    }

    // ---- Long スタック（要件 2.1–2.4, 2.7, 2.8） ----

    /** Long スタックに [value] を積む。満杯なら [MemoryFault.STACK_OVERFLOW]。 */
    fun pushLong(value: Long) {
        val top = longTop
        if (top == longStack.size) throw overflow(StackType.LONG, top, longStack.size)
        longStack[top] = value
        longTop = top + 1
    }

    /** Long スタックの最上位を取り出す。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun popLong(): Long {
        val top = longTop
        if (top == 0) throw underflow(StackType.LONG, top)
        val newTop = top - 1
        longTop = newTop
        return longStack[newTop]
    }

    /** Long スタックの最上位を変えずに返す。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun peekLong(): Long {
        val top = longTop
        if (top == 0) throw underflow(StackType.LONG, top)
        return longStack[top - 1]
    }

    // ---- String スタック（要件 2.1–2.8） ----

    /** String スタックに [value]（null 可）を積む。満杯なら [MemoryFault.STACK_OVERFLOW]。 */
    fun pushString(value: String?) {
        val top = stringTop
        if (top == stringStack.size) throw overflow(StackType.STRING, top, stringStack.size)
        stringStack[top] = value
        stringTop = top + 1
    }

    /** String スタックの最上位を取り出し、空いたスロットを null にする。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun popString(): String? {
        val top = stringTop
        if (top == 0) throw underflow(StackType.STRING, top)
        val newTop = top - 1
        val value = stringStack[newTop]
        stringStack[newTop] = null
        stringTop = newTop
        return value
    }

    /** String スタックの最上位を変えずに返す。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun peekString(): String? {
        val top = stringTop
        if (top == 0) throw underflow(StackType.STRING, top)
        return stringStack[top - 1]
    }

    // ---- Object スタック（要件 2.1–2.8） ----

    /** Object スタックに [value]（null 可）を積む。満杯なら [MemoryFault.STACK_OVERFLOW]。 */
    fun pushObject(value: McvmObject?) {
        val top = objectTop
        if (top == objectStack.size) throw overflow(StackType.OBJECT, top, objectStack.size)
        objectStack[top] = value
        objectTop = top + 1
    }

    /** Object スタックの最上位を取り出し、空いたスロットを null にする。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun popObject(): McvmObject? {
        val top = objectTop
        if (top == 0) throw underflow(StackType.OBJECT, top)
        val newTop = top - 1
        val value = objectStack[newTop]
        objectStack[newTop] = null
        objectTop = newTop
        return value
    }

    /** Object スタックの最上位を変えずに返す。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun peekObject(): McvmObject? {
        val top = objectTop
        if (top == 0) throw underflow(StackType.OBJECT, top)
        return objectStack[top - 1]
    }

    // ---- Object スタックの深い位置（要件 2.9–2.12）: 最上位を深さ 0 とする。確保しない ----

    /**
     * Object スタックの最上位から [depth] 個下の要素を変えずに返す（`depth = 0` は [peekObject] と同じ）。
     * [depth] が `0 until 要素数` の外なら [MemoryFault.STACK_UNDERFLOW]（index = depth、limit = 要素数）。
     */
    fun peekObject(depth: Int): McvmObject? {
        val top = objectTop
        if (depth !in 0 until top) throw underflow(StackType.OBJECT, depth, top)
        return objectStack[top - 1 - depth]
    }

    /**
     * Object スタックの最上位から [depth] 個の要素の直下に [value] を差し込み、要素数を 1 増やす
     * （`depth = 0` は [pushObject] と同じ）。上の [depth] 個は順序を保って 1 つ上へずらす（配列内の移動のみ）。
     * [depth] が `0..要素数` の外なら [MemoryFault.STACK_UNDERFLOW]（index = depth、limit = 要素数）、
     * 範囲内で満杯なら [MemoryFault.STACK_OVERFLOW]（範囲の検査を先に行う）。
     */
    fun insertObject(depth: Int, value: McvmObject?) {
        val top = objectTop
        if (depth !in 0..top) throw underflow(StackType.OBJECT, depth, top)
        if (top == objectStack.size) throw overflow(StackType.OBJECT, top, objectStack.size)
        val position = top - depth
        System.arraycopy(objectStack, position, objectStack, position + 1, depth)
        objectStack[position] = value
        objectTop = top + 1
    }

    // ---- IntArray スタック（要件 2.1–2.8） ----

    /** IntArray スタックに [value]（null 可）を積む。満杯なら [MemoryFault.STACK_OVERFLOW]。 */
    fun pushIntArray(value: IntArray?) {
        val top = intArrayTop
        if (top == intArrayStack.size) throw overflow(StackType.INT_ARRAY, top, intArrayStack.size)
        intArrayStack[top] = value
        intArrayTop = top + 1
    }

    /** IntArray スタックの最上位を取り出し、空いたスロットを null にする。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun popIntArray(): IntArray? {
        val top = intArrayTop
        if (top == 0) throw underflow(StackType.INT_ARRAY, top)
        val newTop = top - 1
        val value = intArrayStack[newTop]
        intArrayStack[newTop] = null
        intArrayTop = newTop
        return value
    }

    /** IntArray スタックの最上位を変えずに返す。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun peekIntArray(): IntArray? {
        val top = intArrayTop
        if (top == 0) throw underflow(StackType.INT_ARRAY, top)
        return intArrayStack[top - 1]
    }

    // ---- LongArray スタック（要件 2.1–2.8） ----

    /** LongArray スタックに [value]（null 可）を積む。満杯なら [MemoryFault.STACK_OVERFLOW]。 */
    fun pushLongArray(value: LongArray?) {
        val top = longArrayTop
        if (top == longArrayStack.size) throw overflow(StackType.LONG_ARRAY, top, longArrayStack.size)
        longArrayStack[top] = value
        longArrayTop = top + 1
    }

    /** LongArray スタックの最上位を取り出し、空いたスロットを null にする。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun popLongArray(): LongArray? {
        val top = longArrayTop
        if (top == 0) throw underflow(StackType.LONG_ARRAY, top)
        val newTop = top - 1
        val value = longArrayStack[newTop]
        longArrayStack[newTop] = null
        longArrayTop = newTop
        return value
    }

    /** LongArray スタックの最上位を変えずに返す。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun peekLongArray(): LongArray? {
        val top = longArrayTop
        if (top == 0) throw underflow(StackType.LONG_ARRAY, top)
        return longArrayStack[top - 1]
    }

    // ---- StringArray スタック（要件 2.1–2.8） ----

    /** StringArray スタックに [value]（null 可）を積む。満杯なら [MemoryFault.STACK_OVERFLOW]。 */
    fun pushStringArray(value: StringArray?) {
        val top = stringArrayTop
        if (top == stringArrayStack.size) throw overflow(StackType.STRING_ARRAY, top, stringArrayStack.size)
        stringArrayStack[top] = value
        stringArrayTop = top + 1
    }

    /** StringArray スタックの最上位を取り出し、空いたスロットを null にする。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun popStringArray(): StringArray? {
        val top = stringArrayTop
        if (top == 0) throw underflow(StackType.STRING_ARRAY, top)
        val newTop = top - 1
        val value = stringArrayStack[newTop]
        stringArrayStack[newTop] = null
        stringArrayTop = newTop
        return value
    }

    /** StringArray スタックの最上位を変えずに返す。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun peekStringArray(): StringArray? {
        val top = stringArrayTop
        if (top == 0) throw underflow(StackType.STRING_ARRAY, top)
        return stringArrayStack[top - 1]
    }

    // ---- ObjectArray スタック（要件 2.1–2.8） ----

    /** ObjectArray スタックに [value]（null 可）を積む。満杯なら [MemoryFault.STACK_OVERFLOW]。 */
    fun pushObjectArray(value: McvmObjectArray?) {
        val top = objectArrayTop
        if (top == objectArrayStack.size) throw overflow(StackType.OBJECT_ARRAY, top, objectArrayStack.size)
        objectArrayStack[top] = value
        objectArrayTop = top + 1
    }

    /** ObjectArray スタックの最上位を取り出し、空いたスロットを null にする。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun popObjectArray(): McvmObjectArray? {
        val top = objectArrayTop
        if (top == 0) throw underflow(StackType.OBJECT_ARRAY, top)
        val newTop = top - 1
        val value = objectArrayStack[newTop]
        objectArrayStack[newTop] = null
        objectArrayTop = newTop
        return value
    }

    /** ObjectArray スタックの最上位を変えずに返す。空なら [MemoryFault.STACK_UNDERFLOW]。 */
    fun peekObjectArray(): McvmObjectArray? {
        val top = objectArrayTop
        if (top == 0) throw underflow(StackType.OBJECT_ARRAY, top)
        return objectArrayStack[top - 1]
    }

    // ---- スタック種別を指定した操作（要件 4.2, 4.3, 4.5） ----

    /**
     * [type] のスタックの最上位の値をもう 1 つ同じスタックに積む（要件 4.2）。確保しない。
     * 空なら [MemoryFault.STACK_UNDERFLOW]（空の検査を先に行う）、満杯なら [MemoryFault.STACK_OVERFLOW]。
     * どちらの異常でも状態は変えない。
     */
    fun duplicate(type: StackType) {
        when (type) {
            StackType.INT -> pushInt(peekInt())
            StackType.LONG -> pushLong(peekLong())
            StackType.STRING -> pushString(peekString())
            StackType.OBJECT -> pushObject(peekObject())
            StackType.INT_ARRAY -> pushIntArray(peekIntArray())
            StackType.LONG_ARRAY -> pushLongArray(peekLongArray())
            StackType.STRING_ARRAY -> pushStringArray(peekStringArray())
            StackType.OBJECT_ARRAY -> pushObjectArray(peekObjectArray())
        }
    }

    /**
     * [type] のスタックの最上位を取り除く（要件 4.3）。参照型は空いたスロットを null にする（要件 2.6）。確保しない。
     * 空なら [MemoryFault.STACK_UNDERFLOW] で、状態は変えない。
     */
    fun drop(type: StackType) {
        // Int / Long は pop の戻り値を when の値として扱うとボックス化されるため、トップを直接下げる
        when (type) {
            StackType.INT -> {
                val top = intTop
                if (top == 0) throw underflow(StackType.INT, top)
                intTop = top - 1
            }
            StackType.LONG -> {
                val top = longTop
                if (top == 0) throw underflow(StackType.LONG, top)
                longTop = top - 1
            }
            StackType.STRING -> popString()
            StackType.OBJECT -> popObject()
            StackType.INT_ARRAY -> popIntArray()
            StackType.LONG_ARRAY -> popLongArray()
            StackType.STRING_ARRAY -> popStringArray()
            StackType.OBJECT_ARRAY -> popObjectArray()
        }
    }

    // ---- 種別指定の問い合わせ ----

    /** [type] のスタックの現在の要素数（診断・テスト・上位層の検証用）。確保しない。 */
    fun stackDepth(type: StackType): Int = when (type) {
        StackType.INT -> intTop
        StackType.LONG -> longTop
        StackType.STRING -> stringTop
        StackType.OBJECT -> objectTop
        StackType.INT_ARRAY -> intArrayTop
        StackType.LONG_ARRAY -> longArrayTop
        StackType.STRING_ARRAY -> stringArrayTop
        StackType.OBJECT_ARRAY -> objectArrayTop
    }

    // ---- フレームの生成と破棄（要件 6.1–6.9, 7.2） ----

    /**
     * [layout] の領域サイズを持つフレームを生成し、現在のフレームにする（要件 6.1）。
     * 各領域のベースは直前の現在フレームのサイズだけ進む（最初のフレームは 0。要件 6.2）。
     * 新しいフレームの pc は 0、[Frame.markBase] は現在の記録数。確保するのは [Frame] 1 個だけ（要件 7.1, 7.2）。
     *
     * 異常時は状態を変えない:
     * - [layout] に負のサイズがある → [IllegalArgumentException]（関数定義の誤り）
     * - ネスト数が [McvmConfig.maxFrameDepth] に達している → [MemoryFault.FRAME_DEPTH_EXCEEDED]
     *   （index = 現在のネスト数、limit = 最大ネスト数。要件 6.4）
     * - いずれかの領域の残りに収まらない → [MemoryFault.AREA_EXHAUSTED]
     *   （type = その領域、index = 要求サイズ、limit = 残り。[StackType] の順で最初の不足を通知する。要件 6.3）
     */
    fun createFrame(layout: FrameLayout): Frame {
        requireNonNegativeSizes(layout)
        val depth = frameDepth
        if (depth == config.maxFrameDepth) {
            throw McvmMemoryException(MemoryFault.FRAME_DEPTH_EXCEEDED, null, depth, config.maxFrameDepth)
        }

        val previous = currentFrame
        val newVarListBase = varListBase + (previous?.varListSize ?: 0)
        val newLongHolderBase = longHolderBase + (previous?.longHolderSize ?: 0)
        val newStringHolderBase = stringHolderBase + (previous?.stringHolderSize ?: 0)
        val newObjectHolderBase = objectHolderBase + (previous?.objectHolderSize ?: 0)
        val newIntArrayHolderBase = intArrayHolderBase + (previous?.intArrayHolderSize ?: 0)
        val newLongArrayHolderBase = longArrayHolderBase + (previous?.longArrayHolderSize ?: 0)
        val newStringArrayHolderBase = stringArrayHolderBase + (previous?.stringArrayHolderSize ?: 0)
        val newObjectArrayHolderBase = objectArrayHolderBase + (previous?.objectArrayHolderSize ?: 0)

        checkRoom(StackType.INT, newVarListBase, layout.varListSize, varList.size)
        checkRoom(StackType.LONG, newLongHolderBase, layout.longHolderSize, longHolders.size)
        checkRoom(StackType.STRING, newStringHolderBase, layout.stringHolderSize, stringHolders.size)
        checkRoom(StackType.OBJECT, newObjectHolderBase, layout.objectHolderSize, objectHolders.size)
        checkRoom(StackType.INT_ARRAY, newIntArrayHolderBase, layout.intArrayHolderSize, intArrayHolders.size)
        checkRoom(StackType.LONG_ARRAY, newLongArrayHolderBase, layout.longArrayHolderSize, longArrayHolders.size)
        checkRoom(StackType.STRING_ARRAY, newStringArrayHolderBase, layout.stringArrayHolderSize, stringArrayHolders.size)
        checkRoom(StackType.OBJECT_ARRAY, newObjectArrayHolderBase, layout.objectArrayHolderSize, objectArrayHolders.size)

        val frame = Frame(layout, previous, markCount)
        varListBase = newVarListBase
        longHolderBase = newLongHolderBase
        stringHolderBase = newStringHolderBase
        objectHolderBase = newObjectHolderBase
        intArrayHolderBase = newIntArrayHolderBase
        longArrayHolderBase = newLongArrayHolderBase
        stringArrayHolderBase = newStringArrayHolderBase
        objectArrayHolderBase = newObjectArrayHolderBase
        currentFrame = frame
        frameDepth = depth + 1
        return frame
    }

    /**
     * 現在のフレームを破棄する（要件 6.5, 6.6）。
     * String・Object・IntArray・LongArray・StringArray・ObjectArray ホルダーのそのフレームの範囲を null にし、
     * 変数リストと Long ホルダーは変更しない。各ベースを生成前の位置に戻し、呼び出し元フレームを
     * その pc を保ったまま現在のフレームに戻す。記録数を [Frame.markBase] に戻し、このフレームの間に作られた
     * 記録を無効にする（要件 8.5）。確保しない。
     * フレームが無ければ [MemoryFault.NO_FRAME]（要件 6.7）で、状態は変えない。
     */
    fun destroyFrame() {
        val frame = currentFrame ?: throw McvmMemoryException(MemoryFault.NO_FRAME, null, -1, -1)

        stringHolders.clear(stringHolderBase, frame.stringHolderSize)
        objectHolders.clear(objectHolderBase, frame.objectHolderSize)
        intArrayHolders.clear(intArrayHolderBase, frame.intArrayHolderSize)
        longArrayHolders.clear(longArrayHolderBase, frame.longArrayHolderSize)
        stringArrayHolders.clear(stringArrayHolderBase, frame.stringArrayHolderSize)
        objectArrayHolders.clear(objectArrayHolderBase, frame.objectArrayHolderSize)

        // 生成時は呼び出し元のサイズだけ進めたので、同じだけ戻す（呼び出し元が無ければ 0 のまま）
        val caller = frame.caller
        varListBase -= caller?.varListSize ?: 0
        longHolderBase -= caller?.longHolderSize ?: 0
        stringHolderBase -= caller?.stringHolderSize ?: 0
        objectHolderBase -= caller?.objectHolderSize ?: 0
        intArrayHolderBase -= caller?.intArrayHolderSize ?: 0
        longArrayHolderBase -= caller?.longArrayHolderSize ?: 0
        stringArrayHolderBase -= caller?.stringArrayHolderSize ?: 0
        objectArrayHolderBase -= caller?.objectArrayHolderSize ?: 0
        // このフレームの間に作られた記録を無効にする（要件 8.5）
        markCount = frame.markBase
        currentFrame = caller
        frameDepth--
    }

    // ---- スタック位置の記録・復元・解放（要件 8.1–8.11, 7.3） ----
    // 異常の番号と上限:
    // - STACK_MARK_OVERFLOW: index = 現在の記録数、limit = maxStackMarks
    // - INVALID_STACK_MARK: index = 目印の番号、limit = 現在の記録数

    /** タグなし（タグ -1）で 8 種のスタック位置を記録する。[markStacks]`(-1)` と同じ（要件 8.1, 8.8）。 */
    fun markStacks(): StackMark = markStacks(NO_TAG)

    /**
     * 8 種のスタックの現在の位置を記録し、[tag] を付けてその記録の目印を返す（要件 8.1, 8.8）。確保しない。
     * 記録数が [McvmConfig.maxStackMarks] に達していれば [MemoryFault.STACK_MARK_OVERFLOW] で、状態は変えない（要件 8.6）。
     */
    fun markStacks(tag: Int): StackMark {
        val id = markCount
        if (id == config.maxStackMarks) {
            throw McvmMemoryException(MemoryFault.STACK_MARK_OVERFLOW, null, id, config.maxStackMarks)
        }

        val at = id * STACK_TYPE_COUNT
        markTops[at, StackType.INT] = intTop
        markTops[at, StackType.LONG] = longTop
        markTops[at, StackType.STRING] = stringTop
        markTops[at, StackType.OBJECT] = objectTop
        markTops[at, StackType.INT_ARRAY] = intArrayTop
        markTops[at, StackType.LONG_ARRAY] = longArrayTop
        markTops[at, StackType.STRING_ARRAY] = stringArrayTop
        markTops[at, StackType.OBJECT_ARRAY] = objectArrayTop
        markTags[id] = tag
        markCount = id + 1
        return StackMark(id)
    }

    /**
     * 現在のフレームの間に作られた有効な記録（フレームが無ければすべての有効な記録）を新しい順に調べ、
     * タグが [tag] の最初の記録の目印を返す（要件 8.9）。呼び出し元フレームの記録は返さない。
     * 見つからなければ [StackMark.NONE]（要件 8.10）。状態を変えず、確保しない。
     */
    fun findStackMark(tag: Int): StackMark {
        val lowest = currentFrame?.markBase ?: 0
        var id = markCount - 1
        while (id >= lowest) {
            if (markTags[id] == tag) return StackMark(id)
            id--
        }
        return StackMark.NONE
    }

    /**
     * 8 種のスタックの位置を [mark] の記録時の位置に戻す（要件 8.2）。位置が下がる参照型スタックでは、
     * 戻した位置より上に残っていた参照を null にする（要件 8.3）。[mark] は有効なまま。確保しない。
     * [mark] が無効（[StackMark.NONE] を含む）なら [MemoryFault.INVALID_STACK_MARK] で、状態は変えない（要件 8.7, 8.11）。
     */
    fun restoreStacks(mark: StackMark) {
        val at = requireValid(mark) * STACK_TYPE_COUNT
        intTop = markTops[at, StackType.INT]
        longTop = markTops[at, StackType.LONG]
        stringTop = stringStack.cutBack(stringTop, markTops[at, StackType.STRING])
        objectTop = objectStack.cutBack(objectTop, markTops[at, StackType.OBJECT])
        intArrayTop = intArrayStack.cutBack(intArrayTop, markTops[at, StackType.INT_ARRAY])
        longArrayTop = longArrayStack.cutBack(longArrayTop, markTops[at, StackType.LONG_ARRAY])
        stringArrayTop = stringArrayStack.cutBack(stringArrayTop, markTops[at, StackType.STRING_ARRAY])
        objectArrayTop = objectArrayStack.cutBack(objectArrayTop, markTops[at, StackType.OBJECT_ARRAY])
    }

    /**
     * [mark] とそれより後に作られた記録を無効にする（要件 8.4）。スタックは変えない。確保しない。
     * [mark] が無効（[StackMark.NONE] を含む）なら [MemoryFault.INVALID_STACK_MARK] で、状態は変えない（要件 8.7, 8.11）。
     */
    fun releaseStacks(mark: StackMark) {
        markCount = requireValid(mark)
    }

    // ---- 初期状態への復帰（要件 13.1–13.3） ----

    /**
     * VM メモリを作成直後の状態に戻す（要件 13.1–13.3）。実行が例外で中断された後に、上位層が次の実行の前に呼ぶ。
     * すべてのフレームとスタック位置の記録を破棄し、8 種のスタックを空にし、すべてのベースを 0 に戻す（要件 13.1）。
     * 参照型スタック 6 種と参照型ホルダー 6 種の全スロットを null にする（要件 13.2）。
     * [config] と各領域（配列のインスタンスと長さ）はそのまま使い続け、再確保しない（要件 13.3, 1.5）。
     * Int / Long のスタック・変数リスト・Long ホルダー・記録のタグの値は消さない（参照されなくなるため）。異常は無い。
     */
    fun reset() {
        stringStack.fill(null)
        objectStack.fill(null)
        intArrayStack.fill(null)
        longArrayStack.fill(null)
        stringArrayStack.fill(null)
        objectArrayStack.fill(null)
        stringHolders.fill(null)
        objectHolders.fill(null)
        intArrayHolders.fill(null)
        longArrayHolders.fill(null)
        stringArrayHolders.fill(null)
        objectArrayHolders.fill(null)

        intTop = 0
        longTop = 0
        stringTop = 0
        objectTop = 0
        intArrayTop = 0
        longArrayTop = 0
        stringArrayTop = 0
        objectArrayTop = 0

        varListBase = 0
        longHolderBase = 0
        stringHolderBase = 0
        objectHolderBase = 0
        intArrayHolderBase = 0
        longArrayHolderBase = 0
        stringArrayHolderBase = 0
        objectArrayHolderBase = 0

        markCount = 0
        currentFrame = null
        frameDepth = 0
    }

    /**
     * [mark] が現在のフレームの有効な記録（番号が `記録ベース until 記録数`。フレームが無ければ `0 until 記録数`）を
     * 指すことを確かめ、その番号を返す。呼び出し元フレームの記録は復元・解放できない（要件 8.7, 8.12）。
     */
    private fun requireValid(mark: StackMark): Int {
        val id = mark.id
        val base = currentFrame?.markBase ?: 0
        if (id < base || id >= markCount) {
            throw McvmMemoryException(MemoryFault.INVALID_STACK_MARK, null, id, markCount)
        }
        return id
    }

    private companion object {
        val STACK_TYPE_COUNT: Int = StackType.entries.size

        /** タグを指定しない記録のタグ。 */
        const val NO_TAG: Int = -1

        /** 記録領域で、[at] から始まる記録のうち [type] のトップを読む。 */
        operator fun IntArray.get(at: Int, type: StackType): Int = this[at + type.ordinal]

        /** 記録領域で、[at] から始まる記録のうち [type] のトップに [top] を書く。 */
        operator fun IntArray.set(at: Int, type: StackType, top: Int) {
            this[at + type.ordinal] = top
        }

        /**
         * 参照型スタックのトップを [top] から [recorded] に戻し、位置が下がる場合は `[recorded, top)` を null にする。
         * 新しいトップを返す。確保しない。
         */
        fun <T> Array<T?>.cutBack(top: Int, recorded: Int): Int {
            if (recorded < top) fill(null, recorded, top)
            return recorded
        }

        /** 満杯の [type] スタックへの push。index = 要素数、limit = 容量。 */
        fun overflow(type: StackType, size: Int, capacity: Int): McvmMemoryException =
            McvmMemoryException(MemoryFault.STACK_OVERFLOW, type, size, capacity)

        /** 空の [type] スタックの最上位（深さ 0）へのアクセス。index = 深さ 0、limit = 要素数。 */
        fun underflow(type: StackType, size: Int): McvmMemoryException = underflow(type, 0, size)

        /** [type] スタックの範囲外の深さ [depth]（最上位 = 0）へのアクセス。index = 深さ、limit = 要素数。 */
        fun underflow(type: StackType, depth: Int, size: Int): McvmMemoryException =
            McvmMemoryException(MemoryFault.STACK_UNDERFLOW, type, depth, size)

        /**
         * [type] の領域で、ベース [base] から [size] 個が容量 [capacity] に収まることを確かめる。
         * 収まらなければ [MemoryFault.AREA_EXHAUSTED]（index = 要求サイズ、limit = 残り）。
         * 不変条件 `base <= capacity` により `capacity - base` は桁あふれしない。
         */
        fun checkRoom(type: StackType, base: Int, size: Int, capacity: Int) {
            val remaining = capacity - base
            if (size > remaining) throw McvmMemoryException(MemoryFault.AREA_EXHAUSTED, type, size, remaining)
        }

        /** 関数定義の各サイズが 0 以上であることを確かめる。負なら [IllegalArgumentException]。 */
        fun requireNonNegativeSizes(layout: FrameLayout) {
            "varListSize" mustNotBeNegative layout.varListSize
            "longHolderSize" mustNotBeNegative layout.longHolderSize
            "stringHolderSize" mustNotBeNegative layout.stringHolderSize
            "objectHolderSize" mustNotBeNegative layout.objectHolderSize
            "intArrayHolderSize" mustNotBeNegative layout.intArrayHolderSize
            "longArrayHolderSize" mustNotBeNegative layout.longArrayHolderSize
            "stringArrayHolderSize" mustNotBeNegative layout.stringArrayHolderSize
            "objectArrayHolderSize" mustNotBeNegative layout.objectArrayHolderSize
        }

        private infix fun String.mustNotBeNegative(value: Int) {
            require(value >= 0) { "FrameLayout.$this must be non-negative: $value" }
        }

        /** [from] から [count] 個の参照を null にする。確保しない。 */
        fun <T> Array<T?>.clear(from: Int, count: Int) {
            fill(null, from, from + count)
        }
    }
}
