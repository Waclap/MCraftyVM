// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.NativeProcess

/**
 * 往復テスト用のクラス群を組み立てる共通ヘルパー（要件 7.1–7.3, 7.5, 9.9）。
 *
 * 3 段継承（Base ← Middle ← Leaf）に、全種類のプール・後から位置を決めたアンカー・例外テーブル・コマンド配列・
 * 非 ASCII の文字列・ネイティブ関数・通常の初期化子（Middle）・ネイティブの初期化子（Leaf）・初期化子なしのクラス（Base）を含める。
 * ネイティブの処理は [processes] の 1 つの表から組み立て時にも読み込み時（[binder]）にも結び付けるため、
 * 書き出し元と読み込み先の VM には同じ処理が結び付く。
 */
object BinaryFixtures {
    const val BASE = "Base"
    const val MIDDLE = "Middle"
    const val LEAF = "Leaf"

    /** Int を受け取り 2 倍に 1 を足して返すネイティブ関数（Base）。 */
    const val TWICE = "twice(I)I"

    /** Long を受け取り符号を反転して返すネイティブ関数（Middle）。 */
    const val NEGATE = "negate(L)L"

    /** 非 ASCII の文字列を返すネイティブ関数（Leaf）。 */
    const val GREET = "greet()T"

    /** [GREET] が返す文字列。 */
    const val GREETING = "こんにちは🌏"

    /** Leaf のネイティブの初期化子が設定するメンバー値。 */
    const val LEAF_INT = 0x1234_5678
    const val LEAF_LONG = -(1L shl 40)
    const val LEAF_STRING = "初期化😀"

    /** 「クラス名 to シグネチャ」から処理への表。組み立てと読み込みの両方で使う。 */
    val processes: Map<Pair<String, String>, NativeProcess> = mapOf(
        (BASE to TWICE) to NativeProcess { vm -> vm.pushInt(vm.popInt() * 2 + 1) },
        (MIDDLE to NEGATE) to NativeProcess { vm -> vm.pushLong(-vm.popLong()) },
        (LEAF to GREET) to NativeProcess { vm -> vm.pushString(GREETING) },
        (LEAF to NativeBinder.CLASS_INITIALIZER) to NativeProcess { vm ->
            val leaf = checkNotNull(vm.findClass(LEAF)) { "class $LEAF is not registered" }
            leaf[0] = LEAF_INT
            leaf[1] = LEAF_LONG
            leaf[2] = LEAF_STRING
        },
    )

    /** 読み込み時に [processes] と同じ処理を結び付ける対応付け。 */
    val binder: NativeBinder = NativeBinder.fromMap(processes)

    /** [className] の [signature] に結び付ける処理。 */
    private fun process(className: String, signature: String): NativeProcess =
        checkNotNull(processes[className to signature]) { "no process for $className $signature" }

    /** 確定前の [vm] にクラス群を組み立てて、登録順（Base, Middle, Leaf）に返す。確定はしない。 */
    fun build(vm: McvmModel): List<McvmClass> {
        val base = vm.createClass(BASE, memberSize = 2, fieldSize = 1)
        val middle = vm.createClass(MIDDLE, base, memberSize = 1, fieldSize = 2)
        val leaf = vm.createClass(LEAF, middle, memberSize = 3, fieldSize = 3)

        buildBase(base)
        buildMiddle(middle)
        buildLeaf(leaf)
        return listOf(base, middle, leaf)
    }

    /** 初期化子なし。全種類のプール・後から位置を決めたアンカー・例外テーブル・コマンド配列を持つ通常関数とネイティブ関数。 */
    private fun buildBase(base: McvmClass) {
        base.createNormalFun("run(I;^Middle;T)L", 3, 1, 2, 1, 1, 1, 1, 1).apply {
            append(0x01, 0x02)
            val tryStart = addAnchor(0)
            val tryEnd = addAnchor(0)
            val handler = createAnchor()
            val exit = createAnchor()
            append(0x03, 0x04, 0x05, 0x06)
            setAnchor(tryEnd, codeSize)
            append(0x07, 0x08)
            placeAnchor(handler)
            append(0x09)
            setAnchor(exit, codeSize)
            setAnchor(tryStart, 2)
            addExceptionHandler(tryStart, tryEnd, handler)
            addExceptionHandler(tryStart, handler, exit)

            addSignaturePools("run(I;^Middle;T)L", TWICE, "make(^Leaf;[I)[T")
            addClassPools("^Leaf", "^Base", "^Middle")
            addStringPools("plain", "日本語の文字列", "絵文字🎉👍", "")
            addLongPools(0L, Long.MIN_VALUE, Long.MAX_VALUE, -1L)
            addCommandArray("say こんにちは", "tellraw @a \"🌟\"")
            addCommandArray()
            addCommandArray("")
        }
        base.createNativeFun(TWICE).setProcess(process(BASE, TWICE))
        base.createNormalFun("empty()").append(0x00)
    }

    /** プール・後から位置を決めたアンカー・例外テーブルを持つ通常の初期化子とネイティブ関数。 */
    private fun buildMiddle(middle: McvmClass) {
        middle.createClassInitializer(2, 0, 1, 0, 0, 0, 0, 1).apply {
            val start = createAnchor()
            val end = createAnchor()
            val handler = createAnchor()
            append(0x10, 0x11)
            placeAnchor(start)
            append(0x12)
            placeAnchor(end)
            append(0x13, 0x14)
            setAnchor(handler, codeSize - 1)
            addExceptionHandler(start, end, handler)

            addSignaturePool("empty()")
            addClassPool("^Middle")
            addStringPool("初期化中")
            addLongPool(42L)
            addCommandArray("say 初期化")
        }
        middle.createNativeFun(NEGATE).setProcess(process(MIDDLE, NEGATE))
        middle.createNormalFun("(I)", 1).append(0x00)
    }

    /** ネイティブの初期化子とネイティブ関数。 */
    private fun buildLeaf(leaf: McvmClass) {
        leaf.createNativeClassInitializer().setProcess(process(LEAF, NativeBinder.CLASS_INITIALIZER))
        leaf.createNativeFun(GREET).setProcess(process(LEAF, GREET))
    }
}
