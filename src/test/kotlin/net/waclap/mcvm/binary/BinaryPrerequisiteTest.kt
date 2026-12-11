// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.NativeFunction

/**
 * バイナリ形式の前提確認（要件 8.1）。
 *
 * バイナリ形式が使うクラスモデルの公開 API がテストから参照でき、テスト用 VM（[BinaryTestModel]）が
 * Minecraft を起動せずに動くことを確かめる。
 */
class BinaryPrerequisiteTest {
    @Test
    fun `native function called from the entry leaves its result on the stack`() {
        val vm = BinaryTestModel()
        val clazz = vm.createClass("Answer")
        clazz.createNativeFun("answer()I").setProcess { it.pushInt(42) }
        vm.confirm()

        clazz("answer()I")

        assertEquals(1, vm.stackDepth(StackType.INT))
        assertEquals(42, vm.popInt())
        assertEquals(listOf<Any>(clazz.functions[0]), vm.calls)
    }

    @Test
    fun `normal function is only recorded and not executed`() {
        val vm = BinaryTestModel()
        val clazz = vm.createClass("Plain")
        val function = clazz.createNormalFun("run()")
        function.append(0x00)
        vm.confirm()

        clazz("run()")

        assertEquals(listOf<Any>(function), vm.calls)
        assertEquals(0, vm.stackDepth(StackType.INT))
    }

    @Test
    fun `class model API used by the binary format is reachable`() {
        val vm = BinaryTestModel()
        val parent = vm.createClass("Parent", memberSize = 1)
        val child: McvmClass = vm.createClass("Child", parent, memberSize = 2, fieldSize = 3)
        val normal = child.createNormalFun("f(I)I", 1, 2, 3, 4, 5, 6, 7, 8)
        normal.append(0x01, 0x02)
        normal.addSignaturePool("f(I)I")
        normal.addClassPool("^Parent")
        normal.addStringPool("text")
        normal.addLongPool(7L)
        normal.addCommandArray("say a", "say b")
        val start = normal.addAnchor(0)
        val end = normal.addAnchor(1)
        val handler = normal.addAnchor(2)
        normal.addExceptionHandler(start, end, handler)
        val native = child.createNativeFun("g()")
        native.setProcess { }
        val initializer = parent.createNativeClassInitializer()
        initializer.setProcess { }
        val normalInitializer = child.createClassInitializer(1)
        normalInitializer.append(0x00)

        assertFalse(vm.isConfirmed)
        vm.confirm()
        assertTrue(vm.isConfirmed)

        assertEquals(listOf(parent, child), vm.classes)
        assertSame(parent, vm.findClass("Parent"))
        assertEquals(listOf(normal, native), child.functions)
        assertIs<NativeFunction>(parent.initializer)
        assertIs<FrameImage>(child.initializer)
        assertEquals("<clinit>", initializer.signature.text)
        assertEquals("f(I)I", normal.signature.text)
        assertContentEquals(byteArrayOf(1, 2), normal.code)
        assertEquals(listOf("f(I)I"), normal.signaturePool.map { it.text })
        assertEquals(listOf("Parent"), normal.classPool.map { it.name })
        assertContentEquals(arrayOf("text"), normal.stringPool)
        assertContentEquals(longArrayOf(7L), normal.longPool)
        assertContentEquals(intArrayOf(0, 1, 2), normal.anchors)
        assertContentEquals(intArrayOf(0, 1, 2), normal.exceptionTable)
        assertEquals(listOf(listOf("say a", "say b")), normal.commandArrays.map { it.toList() })
        assertEquals(
            listOf(1, 2, 3, 4, 5, 6, 7, 8),
            listOf(
                normal.varListSize, normal.longHolderSize, normal.stringHolderSize, normal.objectHolderSize,
                normal.intArrayHolderSize, normal.longArrayHolderSize, normal.stringArrayHolderSize, normal.objectArrayHolderSize,
            ),
        )
    }
}
