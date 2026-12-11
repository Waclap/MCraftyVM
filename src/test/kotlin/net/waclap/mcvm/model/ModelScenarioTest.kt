// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.model

import net.waclap.mcvm.memory.McvmMemoryException
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.MemoryFault
import net.waclap.mcvm.memory.StackType
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * 設計メモの「登録の例」を通した統合シナリオと、異常の区別を確かめる（要件 13.1–13.5）。
 */
class ModelScenarioTest {
    /** memo の `McvmPrimitiveInstructions.PUSH_1` に相当するバイト値（命令は vm-interpreter の範囲のため生の値を使う）。 */
    private val push1 = 0x04

    /** memo の登録例に従って VM を組み立てる。参照先クラスは参照する関数より後に登録する。 */
    private class Scenario {
        val vm = TestModel()
        val sample = vm.createClass("langmc.basic.Sample", parent = null, memberSize = 10, fieldSize = 5)
        val pos = sample.createNormalFun("pos(^langmc.basic.Entity)I;I;I", varSize = 5, longHolderSize = 1)
        val signatureIndex = pos.addSignaturePool("getEntityData(^langmc.basic.Entity)^langmc.basic.EntityData")
        val stringIndex = pos.addStringPools("pos[", "]")
        val classIndex = pos.addClassPool("^langmc.basic.Entity")
        val max = sample.createNativeFun("max(I;I)I")

        init {
            pos.append(0x04, 0)
            pos.trimCode()
            max.setProcess { vm ->
                with(vm) {
                    val a = popInt()
                    val b = popInt()
                    pushInt(if (a > b) a else b)
                }
            }
        }

        /** 関数より後に、参照先のクラスを登録する（前方参照は確定時に解決される）。 */
        val entity = vm.createClass("langmc.basic.Entity")
        val entityData = vm.createClass("langmc.basic.EntityData")
    }

    // ---- memo の登録例（要件 13 の前提となる統合シナリオ） ----

    @Test
    fun `memo registration example confirms with forward references resolved`() {
        val s = Scenario()
        s.vm.confirm()

        assertTrue(s.vm.isConfirmed)
        // 登録内容が確定後にそのまま読めること
        assertContentEquals(byteArrayOf(push1.toByte(), 0), s.pos.code)
        assertEquals(5, s.pos.varListSize)
        assertEquals(1, s.pos.longHolderSize)
        assertEquals("pos[", s.pos.stringPool[s.stringIndex])
        assertEquals("]", s.pos.stringPool[s.stringIndex + 1])
        assertSame(
            s.vm.signature("getEntityData(^langmc.basic.Entity)^langmc.basic.EntityData"),
            s.pos.signaturePool[s.signatureIndex],
        )
        // 後から登録したクラスが確定時にクラスプールへ解決されること
        assertSame(s.entity, s.pos.classPool[s.classIndex])
        assertSame(s.entityData, s.vm.findClass("langmc.basic.EntityData"))
        assertEquals(listOf(s.sample, s.entity, s.entityData), s.vm.classes)
        assertEquals(listOf<McvmFunction>(s.pos, s.max), s.sample.functions)
    }

    @Test
    fun `native max called through the class entry leaves the maximum on the int stack`() {
        val s = Scenario()
        s.vm.confirm()

        s.vm.pushInt(3)
        s.vm.pushInt(7)
        s.sample("max(I;I)I")
        assertEquals(1, s.vm.stackDepth(StackType.INT))
        assertEquals(7, s.vm.popInt())

        s.vm.pushInt(9)
        s.vm.pushInt(-2)
        s.sample(s.vm.signature("max(I;I)I"))
        assertEquals(9, s.vm.popInt())

        assertEquals(listOf(TestModel.Call(s.max, 0), TestModel.Call(s.max, 0)), s.vm.calls)
    }

    @Test
    fun `missing referenced class is a definition error at confirm and the vm stays in registration`() {
        val vm = TestModel()
        val sample = vm.createClass("langmc.basic.Sample", memberSize = 10, fieldSize = 5)
        val pos = sample.createNormalFun("pos(^langmc.basic.Entity)I;I;I", varSize = 5, longHolderSize = 1)
        pos.addClassPool("^langmc.basic.Entity")

        val error = assertFailsWith<McvmDefinitionException> { vm.confirm() }
        assertEquals(DefinitionError.UNRESOLVED_CLASS, error.error)
        assertContains(error.detail, "langmc.basic.Entity")
        assertFalse(vm.isConfirmed)

        // 参照先を後から登録すれば確定できる
        val entity = vm.createClass("langmc.basic.Entity")
        vm.confirm()
        assertSame(entity, pos.classPool[0])
    }

    // ---- 定義エラーと実行時の異常の区別（要件 13.1–13.3） ----

    @Test
    fun `definition errors carry the kind and the target`() {
        val s = Scenario()

        val badSignature = assertFailsWith<McvmDefinitionException> { s.sample.createNormalFun("pos(") }
        assertEquals(DefinitionError.INVALID_SIGNATURE, badSignature.error)
        assertContains(badSignature.detail, "pos(")

        val duplicateClass = assertFailsWith<McvmDefinitionException> { s.vm.createClass("langmc.basic.Sample") }
        assertEquals(DefinitionError.DUPLICATE_CLASS, duplicateClass.error)
        assertContains(duplicateClass.detail, "langmc.basic.Sample")

        val duplicateFunction = assertFailsWith<McvmDefinitionException> { s.sample.createNativeFun("max(I;I)I") }
        assertEquals(DefinitionError.DUPLICATE_FUNCTION, duplicateFunction.error)
        assertContains(duplicateFunction.detail, "max(I;I)I")

        val unknownParent = assertFailsWith<McvmDefinitionException> { s.vm.createClass("X", parent = "langmc.Missing") }
        assertEquals(DefinitionError.UNKNOWN_PARENT, unknownParent.error)
        assertContains(unknownParent.detail, "langmc.Missing")

        val invalidByte = assertFailsWith<McvmDefinitionException> { s.pos.append(256) }
        assertEquals(DefinitionError.INVALID_BYTE, invalidByte.error)

        val operand = assertFailsWith<McvmDefinitionException> { s.pos.appendIndex(0x8000) }
        assertEquals(DefinitionError.OPERAND_OUT_OF_RANGE, operand.error)

        val anchor = assertFailsWith<McvmDefinitionException> { s.pos.setAnchor(99, 0) }
        assertEquals(DefinitionError.INVALID_ANCHOR, anchor.error)

        // 定義エラーは実行時の異常とは別の型である（要件 13.1）
        val asThrowable: Throwable = badSignature
        assertFalse(asThrowable is McvmModelException)
    }

    @Test
    fun `runtime anomalies carry the kind, the class, the signature and the index`() {
        val s = Scenario()
        s.vm.confirm()
        val obj = s.sample.newInstance()

        val field = assertFailsWith<McvmModelException> { obj.getInt(5) }
        assertEquals(ModelFault.FIELD_INDEX_OUT_OF_RANGE, field.fault)
        assertSame(s.sample, field.mcvmClass)
        assertEquals(5, field.index)

        val member = assertFailsWith<McvmModelException> { s.sample[10] = 1 }
        assertEquals(ModelFault.MEMBER_INDEX_OUT_OF_RANGE, member.fault)
        assertSame(s.sample, member.mcvmClass)
        assertEquals(10, member.index)

        s.sample[0] = "text"
        val memberType = assertFailsWith<McvmModelException> { s.sample.getObject(0) }
        assertEquals(ModelFault.MEMBER_TYPE_MISMATCH, memberType.fault)
        assertEquals(0, memberType.index)

        obj[1] = "text"
        val fieldType = assertFailsWith<McvmModelException> { obj.getIntArray(1) }
        assertEquals(ModelFault.FIELD_TYPE_MISMATCH, fieldType.fault)
        assertEquals(1, fieldType.index)

        val cast = assertFailsWith<McvmModelException> { obj.checkCast(s.entity) }
        assertEquals(ModelFault.CLASS_CAST, cast.fault)
        assertSame(s.sample, cast.mcvmClass)
        assertSame(s.entity, cast.target)

        val missing = s.vm.signature("missing()")
        val notFound = assertFailsWith<McvmModelException> { s.sample(missing) }
        assertEquals(ModelFault.METHOD_NOT_FOUND, notFound.fault)
        assertSame(s.sample, notFound.mcvmClass)
        assertSame(missing, notFound.signature)

        // 実行時の異常は定義エラーとは別の型である（要件 13.1）
        val asThrowable: Throwable = notFound
        assertFalse(asThrowable is McvmDefinitionException)
        assertFalse(asThrowable is IllegalArgumentException)
        assertFalse(asThrowable is IllegalStateException)
    }

    @Test
    fun `failed operations do not change the state before notifying`() {
        val s = Scenario()
        s.vm.confirm()
        val obj = s.sample.newInstance()
        s.sample[3] = 42
        obj[2] = 7L

        assertFailsWith<McvmModelException> { s.sample[10] = 1 }
        assertFailsWith<McvmModelException> { obj[5] = 1 }
        assertFailsWith<McvmModelException> { obj.checkCast(s.entity) }
        assertFailsWith<McvmModelException> { s.sample("missing()") }

        assertEquals(42, s.sample.getInt(3))
        assertEquals(7L, obj.getLong(2))
        assertSame(s.sample, obj.mcvmClass)
        assertEquals(StackType.entries.map { 0 }, StackType.entries.map { s.vm.stackDepth(it) })
        assertTrue(s.vm.calls.isEmpty())
    }

    // ---- 組み込み例外へ変換しないこと（要件 13.5） ----

    /** 本仕様が送出してよい例外の型（定義エラー・実行時の異常・フェーズ違反）と vm-memory の例外。 */
    private val allowed = setOf(
        McvmDefinitionException::class,
        McvmModelException::class,
        IllegalStateException::class,
        McvmMemoryException::class,
    )

    /** [block] が例外を送出し、その型が [allowed] のいずれかちょうどであることを確かめる。 */
    private fun assertOnlyModelExceptions(name: String, block: () -> Unit): Throwable {
        val thrown = try {
            block()
            null
        } catch (e: Throwable) {
            e
        }
        assertNotNull(thrown, "$name should throw")
        assertTrue(thrown::class in allowed, "$name threw ${thrown::class.qualifiedName}")
        return thrown
    }

    @Test
    fun `representative failures throw only the model exceptions, phase violations or memory exceptions`() {
        val s = Scenario()

        // 登録フェーズ: 定義エラーとフェーズ違反
        val registrationFailures = listOf<Pair<String, () -> Unit>>(
            "bad signature" to { s.vm.signature("f(X)") },
            "negative size" to { s.vm.createClass("Neg", memberSize = -1) },
            "invalid class name" to { s.vm.createClass("") },
            "duplicate class" to { s.vm.createClass("langmc.basic.Entity") },
            "duplicate function" to { s.sample.createNormalFun("pos(^langmc.basic.Entity)I;I;I") },
            "invalid byte" to { s.pos.append(-1) },
            "invalid class pool" to { s.pos.addClassPool("I") },
            "invoke before confirm" to { s.sample("max(I;I)I") },
            "code before confirm" to { s.pos.code },
        )
        for ((name, block) in registrationFailures) assertOnlyModelExceptions(name, block)

        s.vm.confirm()
        val obj = s.sample.newInstance()
        val foreign = object : McvmObject() {}

        // 確定フェーズ: 実行時の異常・フェーズ違反・メモリの例外
        val confirmedFailures = listOf<Pair<String, () -> Unit>>(
            "field out of range" to { obj.getLong(-1) },
            "member out of range" to { s.sample.getString(10) },
            "cast failure" to { obj.checkCast(s.entityData) },
            "method not found" to { s.sample("missing()") },
            "virtual method not found" to { obj("missing()") },
            "foreign object" to { foreign.mcvmClass },
            "confirm twice" to { s.vm.confirm() },
            "create class after confirm" to { s.vm.createClass("Late") },
            "append after confirm" to { s.pos.append(0) },
            "set process after confirm" to { s.max.setProcess { } },
            "native process underflows the int stack" to { s.sample("max(I;I)I") },
        )
        for ((name, block) in confirmedFailures) assertOnlyModelExceptions(name, block)
    }

    @Test
    fun `memory exceptions from native processes pass through unconverted`() {
        val s = Scenario()
        s.vm.confirm()
        s.vm.pushInt(1)

        val thrown = assertOnlyModelExceptions("underflow") { s.sample("max(I;I)I") }
        if (thrown !is McvmMemoryException) fail("expected McvmMemoryException but was $thrown")
        assertEquals(MemoryFault.STACK_UNDERFLOW, thrown.fault)
        assertEquals(StackType.INT, thrown.type)
    }

    @Test
    fun `phase violations are distinct from both definition errors and runtime anomalies`() {
        val s = Scenario()
        s.vm.confirm()

        val violation = assertOnlyModelExceptions("confirm twice") { s.vm.confirm() }
        assertSame(IllegalStateException::class, violation::class)
        assertFalse(violation is McvmDefinitionException)
        assertFalse(violation is McvmModelException)
    }
}
