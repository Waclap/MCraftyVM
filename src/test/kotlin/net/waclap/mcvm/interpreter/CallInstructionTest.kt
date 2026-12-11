// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.McvmModelException
import net.waclap.mcvm.model.ModelFault
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/**
 * 呼び出し規約と `ret`（要件 11.1–11.9, 11.11, 11.12, 11.14, 15.8, 7.8）。
 */
class CallInstructionTest {
    private val kit = BytecodeTestKit()
    private val vm = kit.vm

    /** 呼び出し命令 [op] とオペランド（可変長インデックス）を書き込む。 */
    private fun FrameImage.call(op: Int, vararg indices: Int) {
        append(op)
        indices.forEach(::appendIndex)
    }

    /** [kit] のテスト用クラスの関数 [signature] を `fun` で呼ぶ命令を書き込む。 */
    private fun FrameImage.funTest(signature: String, className: String = "test.Test") =
        call(I.FUN, addClassPool("^$className"), addSignaturePool(signature))

    // ---- fun と ret（要件 11.1, 11.7, 11.9） ----

    @Test
    fun `fun calls a normal function and ret resumes after the call`() {
        kit.function("add(I;I)I") { append(I.IADD, I.RET) }
        kit.function {
            append(I.PUSH_1, 2, I.PUSH_1, 3)
            funTest("add(I;I)I")
            append(I.PUSH_1, 9, I.RET)
        }
        kit.run()
        assertEquals(listOf(5, 9), kit.popInts())
        assertEquals(0, vm.frameDepth)
        kit.assertDepths()
    }

    @Test
    fun `nested calls switch code and pools and return to each caller`() {
        kit.function("c()") {
            addStringPool("c")
            append(I.STRING); appendIndex(0)
            append(I.PUSH_1, 3, I.RET)
        }
        kit.function("b()") {
            addStringPool("b")
            append(I.PUSH_1, 2)
            funTest("c()")
            append(I.STRING); appendIndex(0)
            append(I.RET)
        }
        kit.function {
            addStringPool("a")
            append(I.PUSH_1, 1)
            funTest("b()")
            append(I.STRING); appendIndex(0)
            append(I.PUSH_1, 4, I.RET)
        }
        kit.run()
        assertEquals(listOf(1, 2, 3, 4), kit.popInts())
        assertEquals(listOf<String?>("c", "b", "a"), kit.popStrings())
        assertEquals(0, vm.frameDepth)
    }

    @Test
    fun `fun with two byte indices advances past both operands`() {
        kit.function("seven()I") { append(I.PUSH_1, 7, I.RET) }
        kit.function {
            repeat(0x80) { addClassPool("^test.Test") }
            repeat(0x80) { addSignaturePool("pad$it()") }
            val cls = addClassPool("^test.Test")
            val sig = addSignaturePool("seven()I")
            assertTrue(cls >= 0x80 && sig >= 0x80)
            call(I.FUN, cls, sig)
            append(I.PUSH_1, 9, I.RET)
        }
        kit.run()
        assertEquals(listOf(7, 9), kit.popInts())
    }

    @Test
    fun `fun searches parent classes from the target class`() {
        val parent = vm.createClass("test.Parent")
        vm.createClass("test.Child", parent = parent)
        kit.function("p()I", owner = parent) { append(I.PUSH_1, 7, I.RET) }
        kit.function { funTest("p()I", "test.Child"); append(I.RET) }
        kit.run()
        assertEquals(listOf(7), kit.popInts())
    }

    @Test
    fun `multiple return values of every kind stay on the stacks`() {
        kit.function("multi(I)I;I;L;T;^test.Test") {
            addLongPool(7L)
            addStringPool("r")
            append(I.DUP_I)
            append(I.LONG); appendIndex(0)
            append(I.STRING); appendIndex(0)
            append(I.NULL_O, I.RET)
        }
        kit.function {
            append(I.PUSH_1, 4)
            funTest("multi(I)I;I;L;T;^test.Test")
            append(I.PUSH_1, 9, I.RET)
        }
        kit.run()
        assertEquals(listOf(4, 4, 9), kit.popInts())
        assertEquals(listOf(7L), kit.popLongs())
        assertEquals(listOf<String?>("r"), kit.popStrings())
        assertEquals(listOf<McvmObject?>(null), kit.popObjects())
    }

    // ---- ネイティブ関数（要件 11.8, 11.11, 15.5） ----

    @Test
    fun `native and normal functions give the same result through fun and method`() {
        val normal = vm.createClass("test.Normal")
        val native = vm.createClass("test.Native")
        kit.function("calc(I;I;T)I;T", owner = normal) {
            val bang = addStringPool("!")
            append(I.ISUB, I.STRING); appendIndex(bang)
            append(I.TADD, I.RET)
        }
        kit.native("calc(I;I;T)I;T", owner = native) { m ->
            val t = m.popString()
            val a = m.popInt()
            val b = m.popInt()
            m.pushInt(b - a)
            m.pushString(t + "!")
        }
        kit.function("m(I)I", owner = normal) { append(I.DROP_O, I.PUSH_1, 1, I.IADD, I.RET) }
        kit.native("m(I)I", owner = native) { m ->
            val a = m.popInt()
            m.popObject()
            m.pushInt(a + 1)
        }
        kit.function("test(^test.Normal;^test.Native)") {
            val x = addStringPool("x")
            for (cls in listOf("test.Normal", "test.Native")) {
                append(I.PUSH_1, 10, I.PUSH_1, 3, I.STRING); appendIndex(x)
                funTest("calc(I;I;T)I;T", cls)
            }
            // [normal, native] → native を先に method で呼ぶ
            append(I.PUSH_1, 41)
            call(I.METHOD, addSignaturePool("m(I)I"))
            append(I.PUSH_1, 41)
            call(I.METHOD, addSignaturePool("m(I)I"))
            append(I.RET)
        }
        kit.confirm()
        val normalObj = normal.newInstance()
        val nativeObj = native.newInstance()
        kit.run("test(^test.Normal;^test.Native)") { obj(normalObj, nativeObj) }
        assertEquals(listOf(7, 7, 42, 42), kit.popInts())
        assertEquals(listOf<String?>("x!", "x!"), kit.popStrings())
        kit.assertDepths()
    }

    @Test
    fun `native function does not create a frame`() {
        var depthInNative = -1
        kit.native("n()") { depthInNative = vm.frameDepth }
        kit.function { funTest("n()"); append(I.RET) }
        kit.run()
        assertEquals(1, depthInNative)
    }

    @Test
    fun `native failure is a native error at the call instruction`() {
        kit.native("boom()") { throw IllegalArgumentException("bad") }
        val fn = kit.function { append(I.PUSH_1, 1); funTest("boom()"); append(I.RET) }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.NATIVE_ERROR, "bad")
        assertSame(fn, e.originFunction)
        assertEquals(2, e.originPc)
        assertEquals(0, vm.frameDepth)
        kit.assertDepths()
    }

    // ---- method（要件 11.2, 11.3, 11.4） ----

    private fun virtualClasses(): Pair<McvmClass, McvmClass> {
        val base = vm.createClass("test.Base")
        val child = vm.createClass("test.Child", parent = base)
        kit.function("who()I", owner = base) { append(I.DROP_O, I.PUSH_1, 1, I.RET) }
        kit.function("only()I", owner = base) { append(I.DROP_O, I.PUSH_1, 10, I.RET) }
        kit.function("who()I", owner = child) { append(I.DROP_O, I.PUSH_1, 2, I.RET) }
        return base to child
    }

    @Test
    fun `method resolves virtually from the receiver class preferring the child`() {
        val (base, child) = virtualClasses()
        kit.function("test(^test.Base)") {
            append(I.DUP_O)
            call(I.METHOD, addSignaturePool("who()I"))
            call(I.METHOD, addSignaturePool("only()I"))
            append(I.RET)
        }
        kit.confirm()
        kit.run("test(^test.Base)") { obj(child.newInstance()) }
        assertEquals(listOf(2, 10), kit.popInts())
        kit.run("test(^test.Base)") { obj(base.newInstance()) }
        assertEquals(listOf(1, 10), kit.popInts())
        kit.assertDepths()
    }

    @Test
    fun `method receiver is below zero object arguments`() {
        val (_, child) = virtualClasses()
        var seen: McvmObject? = null
        kit.native("m0(I;T)I", owner = child) { m ->
            m.popString()
            val a = m.popInt()
            seen = m.popObject()
            m.pushInt(a + 1)
        }
        kit.function("test(^test.Base;I;T)") { call(I.METHOD, addSignaturePool("m0(I;T)I")); append(I.RET) }
        kit.confirm()
        val receiver = child.newInstance()
        kit.run("test(^test.Base;I;T)") { obj(receiver); int(4); string("s") }
        assertEquals(listOf(5), kit.popInts())
        assertSame(receiver, seen)
        kit.assertDepths()
    }

    @Test
    fun `method receiver is below two object arguments`() {
        val (base, child) = virtualClasses()
        val seen = ArrayList<McvmObject?>()
        kit.native("m2(^test.Base;^test.Base)I", owner = child) { m ->
            repeat(3) { seen.add(0, m.popObject()) }
            m.pushInt(2)
        }
        kit.function("m2(^test.Base;^test.Base)I", owner = base) {
            append(I.DROP_O, I.DROP_O, I.DROP_O, I.PUSH_1, 1, I.RET)
        }
        kit.function("test(^test.Base;^test.Base;^test.Base)") {
            call(I.METHOD, addSignaturePool("m2(^test.Base;^test.Base)I"))
            append(I.RET)
        }
        kit.confirm()
        val receiver = child.newInstance()
        val a1 = base.newInstance()
        val a2 = base.newInstance()
        kit.run("test(^test.Base;^test.Base;^test.Base)") { obj(receiver, a1, a2) }
        assertEquals(listOf(2), kit.popInts())
        assertEquals(listOf<McvmObject?>(receiver, a1, a2), seen)
        // 受け手が親クラスなら、子クラスの引数があっても親の実装が選ばれる
        kit.run("test(^test.Base;^test.Base;^test.Base)") { obj(base.newInstance(), child.newInstance(), child.newInstance()) }
        assertEquals(listOf(1), kit.popInts())
        kit.assertDepths()
    }

    @Test
    fun `method with null receiver is null pointer without calling`() {
        val (_, child) = virtualClasses()
        var called = false
        kit.native("m2(^test.Base;^test.Base)I", owner = child) { called = true }
        val fn = kit.function("test(^test.Base;^test.Base;^test.Base)") {
            call(I.METHOD, addSignaturePool("m2(^test.Base;^test.Base)I"))
            append(I.RET)
        }
        kit.confirm()
        val e = kit.runFailing("test(^test.Base;^test.Base;^test.Base)") {
            obj(null, child.newInstance(), child.newInstance())
        }
        kit.assertBuiltin(e, BuiltinExceptionKind.NULL_POINTER, "m2(^test.Base;^test.Base)I")
        assertFalse(called)
        assertSame(fn, e.originFunction)
        assertEquals(0, e.originPc)
        kit.assertDepths()
    }

    @Test
    fun `method without enough object values is invalid code`() {
        virtualClasses()
        kit.function("test(^test.Base)") { call(I.METHOD, addSignaturePool("m2(^test.Base;^test.Base)I")); append(I.RET) }
        kit.confirm()
        val e = kit.runFailing("test(^test.Base)") { obj(vm.findClass("test.Base")?.newInstance()) }
        kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "STACK_UNDERFLOW", "OBJECT")
        kit.assertDepths()
    }

    // ---- 未発見（要件 11.4）とプール番号の範囲外（要件 2.4） ----

    @Test
    fun `call targets not found are method not found at the call instruction`() {
        val (base, _) = virtualClasses()
        val cases = listOf<FrameImage.() -> Unit>(
            { funTest("none()") },
            { call(I.METHOD, addSignaturePool("none()")) },
            { call(I.INIT, addClassPool("^test.Base"), addSignaturePool("(I)")) },
            // init はコンストラクターでないシグネチャを受け付けない
            { call(I.INIT, addClassPool("^test.Base"), addSignaturePool("who()I")) },
        )
        val fns = cases.mapIndexed { i, case ->
            kit.function("t$i(^test.Base)") { append(I.PUSH_1, 1); case(); append(I.RET) }
        }
        kit.confirm()
        for ((i, fn) in fns.withIndex()) {
            val e = kit.runFailing("t$i(^test.Base)") { obj(base.newInstance()) }
            kit.assertBuiltin(e, BuiltinExceptionKind.METHOD_NOT_FOUND)
            assertSame(fn, e.originFunction)
            assertEquals(2, e.originPc, "case $i")
            kit.assertDepths()
        }
    }

    @Test
    fun `not found leaves the stacks unchanged`() {
        val (base, _) = virtualClasses()
        val fn = kit.function {
            addClassPool("^test.Base")
            addSignaturePools("none()", "(I)", "who()I")
            append(I.RET)
        }
        kit.confirm()
        val x = base.newInstance()
        val a = base.newInstance()
        vm.pushObject(x)
        vm.pushObject(a)
        vm.pushInt(5)
        val before = kit.depths()
        val notFound = listOf(
            { vm.resolveFun(fn, 0, 0, 0) },
            { vm.resolveMethod(fn, 0, 0) },
            { vm.prepareInit(fn, 0, 1, 0) },
        )
        for (attempt in notFound) {
            val e = assertFailsWith<McvmModelException> { attempt() }
            assertEquals(ModelFault.METHOD_NOT_FOUND, e.fault)
            assertEquals(before, kit.depths())
        }
        assertFailsWith<VmThrow> { vm.prepareInit(fn, 0, 2, 0) }
        assertEquals(before, kit.depths())
        assertEquals(listOf(5), kit.popInts())
        assertEquals(listOf<McvmObject?>(x, a), kit.popObjects())
    }

    @Test
    fun `pool indices out of range are invalid code`() {
        val cases = listOf<Pair<String, FrameImage.() -> Unit>>(
            "class pool index 1" to { addSignaturePool("test()"); call(I.FUN, 1, 0) },
            "signature pool index 3" to { addClassPool("^test.Test"); call(I.FUN, 0, 3) },
            "signature pool index 0" to { append(I.NULL_O); call(I.METHOD, 0) },
            "class pool index 2" to { addSignaturePool("()"); call(I.INIT, 2, 0) },
        )
        for ((message, build) in cases) {
            val kit = BytecodeTestKit()
            kit.function(build = { build(); append(I.RET) })
            val e = kit.runFailing()
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, message)
        }
    }

    // ---- init（要件 11.5, 11.6, 15.8） ----

    @Test
    fun `init inserts the new object twice below the object arguments`() {
        val point = vm.createClass("test.Point")
        val seen = ArrayList<McvmObject?>()
        kit.native("(^test.Test;^test.Test)", owner = point) { m ->
            for (depth in 4 downTo 0) seen += m.peekObject(depth)
            repeat(3) { m.popObject() }
        }
        kit.function("test(^test.Test;^test.Test;^test.Test)") {
            call(I.INIT, addClassPool("^test.Point"), addSignaturePool("(^test.Test;^test.Test)"))
            append(I.RET)
        }
        kit.confirm()
        val x = kit.testClass.newInstance()
        val a1 = kit.testClass.newInstance()
        val a2 = kit.testClass.newInstance()
        kit.run("test(^test.Test;^test.Test;^test.Test)") { obj(x, a1, a2) }
        val after = kit.popObjects()
        assertEquals(2, after.size)
        assertSame(x, after[0])
        val obj = after[1]
        assertTrue(obj != null && obj.mcvmClass === point)
        assertEquals(listOf<McvmObject?>(x, obj, obj, a1, a2), seen)
        kit.assertDepths()
    }

    @Test
    fun `init with a normal constructor leaves one object and keeps other arguments in place`() {
        val point = vm.createClass("test.Point")
        kit.function("(I;^test.Test)", owner = point) { append(I.DROP_O, I.DROP_O, I.DROP_I, I.RET) }
        kit.function("test(^test.Test)") {
            append(I.PUSH_1, 8, I.PUSH_1, 3)
            call(I.INIT, addClassPool("^test.Point"), addSignaturePool("(I;^test.Test)"))
            append(I.RET)
        }
        kit.confirm()
        val x = kit.testClass.newInstance()
        val a1 = kit.testClass.newInstance()
        vm.pushObject(x)
        kit.run("test(^test.Test)") { obj(a1) }
        assertEquals(listOf(8), kit.popInts())
        val after = kit.popObjects()
        assertEquals(2, after.size)
        assertSame(x, after[0])
        assertSame(point, after[1]?.mcvmClass)
    }

    @Test
    fun `init creates builtin exceptions with message-less and message constructors`() {
        val functions = BuiltinExceptionKind.entries.associateWith { kind ->
            kit.function("t${kind.ordinal}()") {
                val cls = addClassPool("^${kind.className}")
                val msg = addStringPool("boom ${kind.name}")
                call(I.INIT, cls, addSignaturePool("()"))
                append(I.STRING); appendIndex(msg)
                call(I.INIT, cls, addSignaturePool("(T)"))
                append(I.RET)
            }
        }
        kit.confirm()
        for (kind in functions.keys) {
            kit.run("t${kind.ordinal}()")
            val objs = kit.popObjects()
            assertEquals(2, objs.size)
            val (plain, withMessage) = objs
            assertTrue(plain != null && withMessage != null)
            assertSame(vm.builtins[kind], plain.mcvmClass)
            assertSame(vm.builtins[kind], withMessage.mcvmClass)
            assertNull(vm.builtins.messageOf(plain))
            assertEquals("boom ${kind.name}", vm.builtins.messageOf(withMessage))
            kit.assertDepths()
        }
    }

    @Test
    fun `init without room for two objects is stack overflow and leaves the stack unchanged`() {
        val kit = BytecodeTestKit(Mcvm.create(objectStackSize = 3))
        val vm = kit.vm
        val point = vm.createClass("test.Point")
        kit.native("()", owner = point) { it.popObject() }
        val fn = kit.function { addClassPool("^test.Point"); addSignaturePool("()"); append(I.RET) }
        kit.confirm()
        vm.pushObject(null)
        vm.pushObject(null)
        assertFailsWith<VmThrow> { vm.prepareInit(fn, 0, 0, 0) }
        assertEquals(2, vm.stackDepth(StackType.OBJECT))
        vm.drop(StackType.OBJECT)
        assertSame(point.resolveConstructor(vm.signature("()")), vm.prepareInit(fn, 0, 0, 0))
        assertEquals(3, vm.stackDepth(StackType.OBJECT))
    }

    // ---- 親コンストラクターの呼び出し（要件 11.14） ----

    @Test
    fun `child constructor calls parent constructor with dup_o and fun`() {
        val parent = vm.createClass("test.Parent")
        val child = vm.createClass("test.Child", parent = parent)
        var parentReceiver: McvmObject? = null
        var parentArg = -1
        kit.native("(I)", owner = parent) { m ->
            parentArg = m.popInt()
            parentReceiver = m.popObject()
        }
        kit.function("(I)", owner = child) {
            append(I.DUP_O) // レシーバーの複製（引数 I は Int スタックにあり、Object の並びに影響しない）
            funTest("(I)", "test.Parent")
            append(I.DROP_O, I.RET) // 元のレシーバーを消費する
        }
        kit.function {
            append(I.PUSH_1, 5)
            call(I.INIT, addClassPool("^test.Child"), addSignaturePool("(I)"))
            append(I.RET)
        }
        kit.run()
        val objs = kit.popObjects()
        assertEquals(1, objs.size)
        val obj = objs[0]
        assertSame(child, obj?.mcvmClass)
        assertSame(obj, parentReceiver)
        assertEquals(5, parentArg)
        kit.assertDepths()
    }

    @Test
    fun `fun to a constructor uses the value below the object arguments as receiver`() {
        val point = vm.createClass("test.Point")
        val seen = ArrayList<McvmObject?>()
        kit.native("(^test.Test)", owner = point) { m -> repeat(2) { seen.add(0, m.popObject()) } }
        kit.function("test(^test.Test;^test.Test)") { funTest("(^test.Test)", "test.Point"); append(I.RET) }
        kit.confirm()
        val receiver = point.newInstance()
        val arg = kit.testClass.newInstance()
        kit.run("test(^test.Test;^test.Test)") { obj(receiver, arg) }
        assertEquals(listOf<McvmObject?>(receiver, arg), seen)
        kit.assertDepths()
    }

    // ---- スタック溢れ（要件 11.12） ----

    @Test
    fun `recursion beyond max frame depth is stack overflow at the call instruction`() {
        val kit = BytecodeTestKit(Mcvm.create(maxFrameDepth = 4))
        val vm = kit.vm
        var maxDepth = 0
        kit.native("count()") { maxDepth = maxOf(maxDepth, vm.frameDepth) }
        val rec = kit.function("rec()") {
            funTest("count()") // 位置 0〜2
            funTest("rec()") // 位置 3
            append(I.RET)
        }
        kit.function { funTest("rec()"); append(I.RET) }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.STACK_OVERFLOW, "FRAME_DEPTH_EXCEEDED")
        assertEquals(4, maxDepth)
        assertSame(rec, e.originFunction)
        assertEquals(3, e.originPc)
        assertEquals(0, vm.frameDepth)
        kit.assertDepths()
        // 後始末の後も再実行できる
        kit.runFailing()
        assertEquals(0, vm.frameDepth)
    }

    @Test
    fun `exhausting a shared area is stack overflow at the call instruction`() {
        val kit = BytecodeTestKit(Mcvm.create(varListSize = 5))
        val vm = kit.vm
        var maxDepth = 0
        kit.native("count()") { maxDepth = maxOf(maxDepth, vm.frameDepth) }
        val rec = kit.function("rec()", varSize = 2) {
            funTest("count()")
            funTest("rec()")
            append(I.RET)
        }
        kit.function { funTest("rec()"); append(I.RET) }
        val e = kit.runFailing()
        kit.assertBuiltin(e, BuiltinExceptionKind.STACK_OVERFLOW, "AREA_EXHAUSTED")
        assertEquals(3, maxDepth) // test(0) + rec(2) + rec(2)、3 つ目の rec で 6 > 5
        assertSame(rec, e.originFunction)
        assertEquals(3, e.originPc)
        assertEquals(0, vm.frameDepth)
    }

    // ---- フラグ（要件 7.8） ----

    @Test
    fun `flag is not changed by call and ret`() {
        kit.function("read()I") {
            val yes = createAnchor()
            append(I.JIF); appendIndex(yes)
            append(I.PUSH_1, 0, I.RET)
            placeAnchor(yes)
            append(I.PUSH_1, 5, I.RET)
        }
        kit.function("clear()") { append(I.PUSH_1, 0, I.SETF, I.RET) }
        kit.native("nat()") { }
        kit.function {
            val yes = createAnchor()
            val no = createAnchor()
            append(I.PUSH_1, 1, I.SETF)
            funTest("read()I") // 呼び出し先から真が見える
            funTest("nat()")
            append(I.JIF); appendIndex(yes) // 復帰後も真のまま
            append(I.PUSH_1, 0, I.RET)
            placeAnchor(yes)
            append(I.PUSH_1, 1)
            funTest("clear()") // 呼び出し先が変えたフラグは復帰で戻されない
            append(I.JEL); appendIndex(no)
            append(I.PUSH_1, 0, I.RET)
            placeAnchor(no)
            append(I.PUSH_1, 2, I.RET)
        }
        kit.run()
        assertEquals(listOf(5, 1, 2), kit.popInts())
        assertFalse(vm.flag)
    }
}
