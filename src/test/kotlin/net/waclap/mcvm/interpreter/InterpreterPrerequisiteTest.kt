// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.AllocationMeter
import net.waclap.mcvm.memory.FrameLayout
import net.waclap.mcvm.memory.McvmConfig
import net.waclap.mcvm.memory.McvmMemory
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackMark
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.ClassInitState
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmFunction
import net.waclap.mcvm.model.McvmModel
import net.waclap.mcvm.model.NativeFunction
import net.waclap.mcvm.model.invoke

/**
 * インタプリタの前提確認。
 *
 * インタプリタが依存する vm-memory と vm-class-model の公開 API（design.md の「Required upstream changes (vm-memory)」と
 * 「Cross-spec seams (vm-class-model)」）がビルドから使え、Minecraft を起動せずに単体テストが実行できることを確かめる
 * （要件 20.1, 20.2）。本ファイルは Minecraft・Fabric のクラスを参照しない。
 */
class InterpreterPrerequisiteTest {
    /**
     * 抽象の実行メソッドを実装できることを確かめるための最小のクラスモデル VM。
     *
     * [execute] に渡された関数とレシーバー数を記録し、ネイティブ関数なら処理を呼ぶ。通常関数はバイトコードを実行しない。
     */
    private class ProbeModel : McvmModel(McvmConfig()) {
        var lastFunction: McvmFunction? = null
        var lastReceiverCount: Int = -1

        override fun execute(function: McvmFunction, receiverCount: Int) {
            lastFunction = function
            lastReceiverCount = receiverCount
            when (function) {
                is NativeFunction -> function.process.execute(this)
                is FrameImage -> Unit
            }
        }
    }

    private class Probe : McvmObject()

    @Test
    fun `object stack peek and insert at depth are available`() {
        val memory = McvmMemory()
        val a = Probe()
        val b = Probe()
        val c = Probe()
        memory.pushObject(a)
        memory.pushObject(b)

        // 最上位から 1 個下の参照（要件 20.1 の前提: peekObject(depth)）
        assertSame(a, memory.peekObject(1))
        assertSame(b, memory.peekObject(0))

        // 最上位から 1 個の要素の直下へ差し込む
        memory.insertObject(1, c)
        assertEquals(3, memory.stackDepth(StackType.OBJECT))
        assertSame(b, memory.popObject())
        assertSame(c, memory.popObject())
        assertSame(a, memory.popObject())
    }

    @Test
    fun `tagged stack marks and the none sentinel are available`() {
        val memory = McvmMemory()
        val frame = memory.createFrame(EmptyLayout)
        assertEquals(1, memory.frameDepth)
        assertSame(frame, memory.currentFrame)

        // 「記録なし」の番兵
        assertTrue(StackMark.NONE.isNone)
        assertTrue(memory.findStackMark(7).isNone)

        // タグ付きの記録を作成し、現在フレームの中から検索できる
        memory.pushInt(1)
        val mark = memory.markStacks(7)
        assertFalse(mark.isNone)
        assertEquals(mark, memory.findStackMark(7))

        // 記録へ戻す・解放する
        memory.pushInt(2)
        memory.restoreStacks(mark)
        assertEquals(1, memory.stackDepth(StackType.INT))
        memory.releaseStacks(mark)
        assertTrue(memory.findStackMark(7).isNone)

        // フレームの破棄で記録も破棄される
        memory.markStacks(9)
        memory.destroyFrame()
        assertEquals(0, memory.frameDepth)
        assertNull(memory.currentFrame)
        assertTrue(memory.findStackMark(9).isNone)
    }

    @Test
    fun `class model confirm, resolution, initializer and execute hook are available`() {
        val vm = ProbeModel()
        val base = vm.createClass("pkg.Base")
        val child = vm.createClass("pkg.Child", base)

        val baseFun = base.createNormalFun("f(I)I", varSize = 1)
        baseFun.append(0x00)
        val start = baseFun.addAnchor(0)
        val end = baseFun.createAnchor()
        baseFun.placeAnchor(end)
        val entry = baseFun.addExceptionHandler(start, end, start)
        baseFun.addSignaturePool("f(I)I")
        baseFun.addClassPool("^pkg.Child")
        baseFun.addStringPool("s")
        baseFun.addLongPool(5L)

        val constructor = child.createNormalFun("()")
        val initializer = child.createClassInitializer()
        val native = child.createNativeFun("g()")
        native.setProcess { model -> model.pushInt(42) }

        // クラス初期化子と初期化状態（作成時は未初期化）
        assertSame(initializer, child.initializer)
        assertTrue(initializer.signature.isClassInitializer)
        assertSame(ClassInitState.NOT_INITIALIZED, child.initState)

        // 登録内容の一括確定
        assertFalse(vm.isConfirmed)
        vm.confirm()
        assertTrue(vm.isConfirmed)

        // 確定後の関数定義の読み取り
        assertEquals(1, baseFun.codeSize)
        assertEquals(0x00.toByte(), baseFun.code[0])
        assertEquals(1, baseFun.varListSize)
        assertSame(vm.signature("f(I)I"), baseFun.signaturePool[0])
        assertSame(child, baseFun.classPool[0])
        assertEquals("s", baseFun.stringPool[0])
        assertEquals(5L, baseFun.longPool[0])
        assertEquals(0, entry)
        assertEquals(3, baseFun.exceptionTable.size)
        assertEquals(0, baseFun.anchors[start])
        assertEquals(1, baseFun.anchors[end])
        assertEquals(0, baseFun.findHandler(0))
        assertEquals(-1, baseFun.findHandler(1))

        // 静的・仮想・コンストラクターの解決（静的解決はコンストラクターも返す）
        assertSame(baseFun, child.resolveStatic(vm.signature("f(I)I")))
        assertSame(constructor, child.resolveStatic(vm.signature("()")))
        assertSame(constructor, child.resolveConstructor(vm.signature("()")))
        val instance = child.newInstance()
        assertSame(baseFun, vm.resolveVirtual(instance, vm.signature("f(I)I")))

        // 初期化状態はインタプリタが書き込める
        child.initState = ClassInitState.INITIALIZED
        assertSame(ClassInitState.INITIALIZED, child.initState)

        // 実行の抽象メソッドへ関数とレシーバー数が渡る
        child(vm.signature("g()"))
        assertSame(native, vm.lastFunction)
        assertEquals(0, vm.lastReceiverCount)
        assertEquals(42, vm.popInt())

        vm.pushInt(1)
        instance(vm.signature("f(I)I"))
        assertSame(baseFun, vm.lastFunction)
        assertEquals(1, vm.lastReceiverCount)
    }

    @Test
    fun `allocation meter owned by vm-memory is usable from the interpreter tests`() {
        val memory = McvmMemory()
        val bytes = AllocationMeter.allocatedBytes(iterations = 1_000, warmup = 1_000) {
            memory.pushInt(1)
            memory.popInt()
        }
        assertTrue(bytes >= 0, "allocated bytes must be non-negative: $bytes")
    }

    private object EmptyLayout : FrameLayout {
        override val varListSize: Int = 0
        override val longHolderSize: Int = 0
        override val stringHolderSize: Int = 0
        override val objectHolderSize: Int = 0
        override val intArrayHolderSize: Int = 0
        override val longArrayHolderSize: Int = 0
        override val stringArrayHolderSize: Int = 0
        override val objectArrayHolderSize: Int = 0
    }
}
