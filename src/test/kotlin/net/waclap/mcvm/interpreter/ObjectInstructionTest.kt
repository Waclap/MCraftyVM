// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import net.waclap.mcvm.memory.AllocationMeter
import net.waclap.mcvm.memory.McvmObject
import net.waclap.mcvm.memory.StackType
import net.waclap.mcvm.model.ClassInitState
import net.waclap.mcvm.model.FrameImage
import net.waclap.mcvm.model.McvmClass
import net.waclap.mcvm.model.getInt
import net.waclap.mcvm.model.getIntArray
import net.waclap.mcvm.model.getLong
import net.waclap.mcvm.model.getLongArray
import net.waclap.mcvm.model.getObject
import net.waclap.mcvm.model.getObjectArray
import net.waclap.mcvm.model.getString
import net.waclap.mcvm.model.getStringArray
import net.waclap.mcvm.model.mcvmClass
import net.waclap.mcvm.model.set
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

/** オブジェクト・クラスメンバー命令（要件 10.1–10.12, 21.1）のテスト。 */
class ObjectInstructionTest {

    /** フィールド・メンバーの値の型ごとの命令と、値を置くスタック・シグネチャ上の型。 */
    internal enum class Kind(
        val oget: Int, val oset: Int, val mget: Int, val mset: Int,
        val stack: StackType, val type: String,
    ) {
        INT(I.OGET_I, I.OSET_I, I.MGET_I, I.MSET_I, StackType.INT, "I"),
        LONG(I.OGET_L, I.OSET_L, I.MGET_L, I.MSET_L, StackType.LONG, "L"),
        STRING(I.OGET_T, I.OSET_T, I.MGET_T, I.MSET_T, StackType.STRING, "T"),
        OBJECT(I.OGET_O, I.OSET_O, I.MGET_O, I.MSET_O, StackType.OBJECT, "^test.Test"),
        INT_ARRAY(I.OGET_IA, I.OSET_IA, I.MGET_IA, I.MSET_IA, StackType.INT_ARRAY, "[I"),
        LONG_ARRAY(I.OGET_LA, I.OSET_LA, I.MGET_LA, I.MSET_LA, StackType.LONG_ARRAY, "[L"),
        STRING_ARRAY(I.OGET_TA, I.OSET_TA, I.MGET_TA, I.MSET_TA, StackType.STRING_ARRAY, "[T"),
        OBJECT_ARRAY(I.OGET_OA, I.OSET_OA, I.MGET_OA, I.MSET_OA, StackType.OBJECT_ARRAY, "[^test.Test"),
    }

    private val kit = BytecodeTestKit()
    private val vm = kit.vm
    private val testClass = kit.testClass

    /** 命令 [op] とオペランド（可変長インデックス）を書き込む。 */
    private fun FrameImage.op(op: Int, vararg indices: Int) {
        append(op)
        indices.forEach(::appendIndex)
    }

    /** [kind] の型の見本の値（参照型は毎回新しい実体。Object は [testClass] のオブジェクト）。 */
    private fun sample(kind: Kind): Any = when (kind) {
        Kind.INT -> -123_456_789
        Kind.LONG -> Long.MIN_VALUE + 5
        Kind.STRING -> "hello"
        Kind.OBJECT -> testClass.newInstance()
        Kind.INT_ARRAY -> intArrayOf(1, 2)
        Kind.LONG_ARRAY -> longArrayOf(3L)
        Kind.STRING_ARRAY -> arrayOf<String?>("a")
        Kind.OBJECT_ARRAY -> arrayOfNulls<McvmObject>(2)
    }

    /** [value] を [kind] の型のスタックに積む。 */
    @Suppress("UNCHECKED_CAST")
    private fun push(kind: Kind, value: Any?) = when (kind) {
        Kind.INT -> vm.pushInt(value as Int)
        Kind.LONG -> vm.pushLong(value as Long)
        Kind.STRING -> vm.pushString(value as String?)
        Kind.OBJECT -> vm.pushObject(value as McvmObject?)
        Kind.INT_ARRAY -> vm.pushIntArray(value as IntArray?)
        Kind.LONG_ARRAY -> vm.pushLongArray(value as LongArray?)
        Kind.STRING_ARRAY -> vm.pushStringArray(value as Array<String?>?)
        Kind.OBJECT_ARRAY -> vm.pushObjectArray(value as Array<McvmObject?>?)
    }

    /** [kind] の型のスタックから 1 つ取り出す。 */
    private fun pop(kind: Kind): Any? = when (kind) {
        Kind.INT -> vm.popInt()
        Kind.LONG -> vm.popLong()
        Kind.STRING -> vm.popString()
        Kind.OBJECT -> vm.popObject()
        Kind.INT_ARRAY -> vm.popIntArray()
        Kind.LONG_ARRAY -> vm.popLongArray()
        Kind.STRING_ARRAY -> vm.popStringArray()
        Kind.OBJECT_ARRAY -> vm.popObjectArray()
    }

    /** Kotlin の API でオブジェクト [obj] のフィールド [index] を [kind] の型として読む。 */
    private fun readField(kind: Kind, obj: McvmObject, index: Int): Any? = when (kind) {
        Kind.INT -> obj.getInt(index)
        Kind.LONG -> obj.getLong(index)
        Kind.STRING -> obj.getString(index)
        Kind.OBJECT -> obj.getObject(index)
        Kind.INT_ARRAY -> obj.getIntArray(index)
        Kind.LONG_ARRAY -> obj.getLongArray(index)
        Kind.STRING_ARRAY -> obj.getStringArray(index)
        Kind.OBJECT_ARRAY -> obj.getObjectArray(index)
    }

    /** Kotlin の API でクラス [cls] のメンバー [index] を [kind] の型として読む。 */
    private fun readMember(kind: Kind, cls: McvmClass, index: Int): Any? = when (kind) {
        Kind.INT -> cls.getInt(index)
        Kind.LONG -> cls.getLong(index)
        Kind.STRING -> cls.getString(index)
        Kind.OBJECT -> cls.getObject(index)
        Kind.INT_ARRAY -> cls.getIntArray(index)
        Kind.LONG_ARRAY -> cls.getLongArray(index)
        Kind.STRING_ARRAY -> cls.getStringArray(index)
        Kind.OBJECT_ARRAY -> cls.getObjectArray(index)
    }

    /** Int / Long は値で、参照型は同一性で比べる。 */
    private fun assertValue(kind: Kind, expected: Any?, actual: Any?, label: String) {
        if (kind == Kind.INT || kind == Kind.LONG) assertEquals(expected, actual, label) else assertSame(expected, actual, label)
    }

    // ---- フィールドの読み書き（要件 10.1, 10.2） ----

    @Test
    fun `oset then oget round trips each of the 8 types through a field`() {
        for (kind in Kind.entries) {
            // Object スタック: [読み出し用のオブジェクト, (Object 型なら値), 書き込み用のオブジェクト]
            kit.function("rw_${kind.name}(${kind.type};^test.Test;^test.Test)") {
                op(kind.oset, 3)
                op(kind.oget, 3)
                append(I.RET)
            }
        }
        kit.confirm()
        for (kind in Kind.entries) {
            val obj = testClass.newInstance()
            val value = sample(kind)
            vm.pushObject(obj)
            push(kind, value)
            vm.pushObject(obj)
            testClass("rw_${kind.name}(${kind.type};^test.Test;^test.Test)")
            assertValue(kind, value, pop(kind), "$kind read back")
            assertValue(kind, value, readField(kind, obj, 3), "$kind field")
            kit.assertDepths()
        }
    }

    @Test
    fun `oset pops the object before the value`() {
        kit.function("w(^test.Test;^test.Test)") {
            op(I.OSET_O, 0)
            append(I.RET)
        }
        kit.confirm()
        val target = testClass.newInstance()
        val value = testClass.newInstance()
        vm.pushObject(value)
        vm.pushObject(target)
        testClass("w(^test.Test;^test.Test)")
        assertSame(value, target.getObject(0))
        assertNull(value.getObject(0))
        kit.assertDepths()
    }

    // ---- null のオブジェクト（要件 10.5） ----

    @Test
    fun `oget and oset of every type on a null object throw a null pointer`() {
        for (kind in Kind.entries) {
            kit.function("get_${kind.name}(^test.Test)") {
                op(kind.oget, 0)
                append(I.RET)
            }
            kit.function("set_${kind.name}(${kind.type};^test.Test)") {
                op(kind.oset, 0)
                append(I.RET)
            }
        }
        kit.confirm()
        for (kind in Kind.entries) {
            vm.pushObject(null)
            val getError = assertFailsWith<McvmRuntimeException> { testClass("get_${kind.name}(^test.Test)") }
            kit.assertBuiltin(getError, BuiltinExceptionKind.NULL_POINTER, "null")
            kit.assertDepths()

            push(kind, sample(kind))
            vm.pushObject(null)
            val setError = assertFailsWith<McvmRuntimeException> { testClass("set_${kind.name}(${kind.type};^test.Test)") }
            kit.assertBuiltin(setError, BuiltinExceptionKind.NULL_POINTER, "null")
            assertEquals(0, setError.originPc)
            kit.assertDepths()
        }
    }

    @Test
    fun `oset on a null object fails before taking the value`() {
        val image = kit.function { append(I.RET) }
        kit.confirm()
        for (kind in Kind.entries) {
            val value = sample(kind)
            push(kind, value)
            vm.pushObject(null)
            val e = assertFailsWith<VmThrow> { vm.execObject(kind.oset, 0, 0, image, 0) }
            assertSame(vm.builtins[BuiltinExceptionKind.NULL_POINTER], e.exception.mcvmClass)
            // 値は取り出されずにスタックに残る
            assertValue(kind, value, pop(kind), "$kind value is left")
            kit.assertDepths()
        }
    }

    // ---- 範囲外と型の不一致（要件 10.6） ----

    @Test
    fun `an out of range field index is invalid code and changes nothing`() {
        kit.function("get(^test.Test)") {
            op(I.OGET_I, 8)
            append(I.RET)
        }
        kit.function("set(T;^test.Test)") {
            op(I.OSET_T, 8)
            append(I.RET)
        }
        kit.confirm()
        val obj = testClass.newInstance()
        val getError = kit.runFailing("get(^test.Test)") { obj(obj) }
        kit.assertBuiltin(getError, BuiltinExceptionKind.INVALID_CODE, "invalid code")
        kit.assertDepths()
        val setError = kit.runFailing("set(T;^test.Test)") {
            string("x")
            obj(obj)
        }
        kit.assertBuiltin(setError, BuiltinExceptionKind.INVALID_CODE, "invalid code")
        for (i in 0 until 8) assertNull(obj.getString(i), "field $i")
        kit.assertDepths()
    }

    @Test
    fun `reading a field holding another reference type is invalid code and keeps the value`() {
        kit.function("get(^test.Test)") {
            op(I.OGET_IA, 0)
            append(I.RET)
        }
        kit.confirm()
        val obj = testClass.newInstance()
        obj[0] = "text"
        val e = kit.runFailing("get(^test.Test)") { obj(obj) }
        kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "invalid code")
        assertEquals("text", obj.getString(0))
        kit.assertDepths()
    }

    @Test
    fun `out of range member indices and a type mismatch are invalid code and change nothing`() {
        kit.function("get()") {
            op(I.MGET_I, addClassPool("^test.Test"), 8)
            append(I.RET)
        }
        kit.function("set(T)") {
            op(I.MSET_T, addClassPool("^test.Test"), 8)
            append(I.RET)
        }
        kit.function("mismatch()") {
            op(I.MGET_LA, addClassPool("^test.Test"), 1)
            append(I.RET)
        }
        kit.confirm()
        val array = intArrayOf(9)
        testClass[1] = array
        kit.assertBuiltin(kit.runFailing("get()"), BuiltinExceptionKind.INVALID_CODE, "invalid code")
        kit.assertBuiltin(kit.runFailing("set(T)") { string("x") }, BuiltinExceptionKind.INVALID_CODE, "invalid code")
        kit.assertBuiltin(kit.runFailing("mismatch()"), BuiltinExceptionKind.INVALID_CODE, "invalid code")
        for (i in 0 until 8) if (i != 1) assertNull(testClass.getString(i), "member $i")
        assertSame(array, testClass.getIntArray(1))
        kit.assertDepths()
    }

    @Test
    fun `an out of range class pool index is invalid code for member and type instructions`() {
        kit.function("mget()") { op(I.MGET_I, 5, 0); append(I.RET) }
        kit.function("mset(I)") { op(I.MSET_I, 5, 0); append(I.RET) }
        kit.function("isinst(^test.Test)") { op(I.ISINST, 5); append(I.RET) }
        kit.function("checkchild(^test.Test)") { op(I.CHECKCHILD, 5); append(I.RET) }
        kit.confirm()
        val obj = testClass.newInstance()
        for ((signature, args) in listOf<Pair<String, BytecodeTestKit.Args.() -> Unit>>(
            "mget()" to {},
            "mset(I)" to { int(1) },
            "isinst(^test.Test)" to { obj(obj) },
            "checkchild(^test.Test)" to { obj(obj) },
        )) {
            val e = kit.runFailing(signature, args)
            kit.assertBuiltin(e, BuiltinExceptionKind.INVALID_CODE, "class pool index 5 out of range for size 0")
            assertEquals(0, e.originPc, signature)
            kit.assertDepths()
        }
        assertEquals(0, testClass.getInt(0))
    }

    // ---- クラスメンバーの読み書き（要件 10.3, 10.4） ----

    @Test
    fun `mset then mget round trips each of the 8 types through a member`() {
        for (kind in Kind.entries) {
            kit.function("rw_${kind.name}(${kind.type})") {
                val cls = addClassPool("^test.Test")
                op(kind.mset, cls, 2)
                op(kind.mget, cls, 2)
                append(I.RET)
            }
        }
        kit.confirm()
        for (kind in Kind.entries) {
            val value = sample(kind)
            push(kind, value)
            testClass("rw_${kind.name}(${kind.type})")
            assertValue(kind, value, pop(kind), "$kind read back")
            assertValue(kind, value, readMember(kind, testClass, 2), "$kind member")
            kit.assertDepths()
        }
    }

    // ---- メンバー命令がクラスの初期化を先に行う（要件 21.1） ----

    @Test
    fun `every mget and mset runs the class initializer before the access`() {
        val log = ArrayList<String>()
        val classes = HashMap<Int, McvmClass>()
        for (kind in Kind.entries) {
            for (opcode in listOf(kind.mget, kind.mset)) {
                val cls = vm.createClass("test.M$opcode", memberSize = 1)
                classes[opcode] = cls
                cls.createNativeClassInitializer().setProcess {
                    log += "${cls.name}.<clinit>"
                    // 初期化子が書いた値を、命令が読む（mget）・上書きする（mset）
                    when (kind) {
                        Kind.INT -> cls[0] = 1
                        Kind.LONG -> cls[0] = 1L
                        Kind.STRING -> cls[0] = "init"
                        else -> Unit
                    }
                }
                val signature = if (opcode == kind.mget) "m$opcode()" else "m$opcode(${kind.type})"
                kit.function(signature) {
                    op(opcode, addClassPool("^test.M$opcode"), 0)
                    append(I.RET)
                }
            }
        }
        kit.confirm()
        for (kind in Kind.entries) {
            val getClass = classes.getValue(kind.mget)
            testClass("m${kind.mget}()")
            assertEquals(listOf("${getClass.name}.<clinit>"), log, "$kind mget")
            val read = pop(kind)
            when (kind) {
                Kind.INT -> assertEquals(1, read)
                Kind.LONG -> assertEquals(1L, read)
                Kind.STRING -> assertEquals("init", read)
                else -> assertNull(read)
            }
            assertSame(ClassInitState.INITIALIZED, getClass.initState)
            log.clear()

            val setClass = classes.getValue(kind.mset)
            val value = sample(kind)
            push(kind, value)
            testClass("m${kind.mset}(${kind.type})")
            assertEquals(listOf("${setClass.name}.<clinit>"), log, "$kind mset")
            // 初期化子が後から上書きしていない
            assertValue(kind, value, readMember(kind, setClass, 0), "$kind member after mset")
            assertSame(ClassInitState.INITIALIZED, setClass.initState)
            log.clear()
            kit.assertDepths()
        }
    }

    @Test
    fun `a member instruction runs the initializer only once`() {
        val a = vm.createClass("test.A", memberSize = 1)
        var runs = 0
        a.createNativeClassInitializer().setProcess { runs++ }
        kit.function {
            val cls = addClassPool("^test.A")
            op(I.MGET_I, cls, 0)
            append(I.PUSH_1, 1, I.IADD)
            op(I.MSET_I, cls, 0)
            append(I.RET)
        }
        kit.run()
        kit.run()
        assertEquals(1, runs)
        assertEquals(2, a.getInt(0))
        kit.assertDepths()
    }

    @Test
    fun `a member instruction inside the initializer of its own class does not rerun it`() {
        val a = vm.createClass("test.A", memberSize = 1)
        a.createClassInitializer().apply {
            val cls = addClassPool("^test.A")
            op(I.MGET_I, cls, 0)
            append(I.PUSH_1, 10, I.IADD)
            op(I.MSET_I, cls, 0)
            append(I.RET)
        }
        kit.function {
            op(I.MGET_I, addClassPool("^test.A"), 0)
            append(I.RET)
        }
        kit.run()
        assertEquals(listOf(10), kit.popInts())
        assertSame(ClassInitState.INITIALIZED, a.initState)
    }

    @Test
    fun `a member instruction initializes the parent first`() {
        val log = ArrayList<String>()
        val initParent = vm.createClass("test.InitParent")
        val initChild = vm.createClass("test.InitChild", parent = initParent, memberSize = 1)
        initParent.createNativeClassInitializer().setProcess { log += "parent" }
        initChild.createNativeClassInitializer().setProcess { log += "child" }
        kit.function {
            op(I.MGET_I, addClassPool("^test.InitChild"), 0)
            append(I.DROP_I, I.RET)
        }
        kit.run()
        assertEquals(listOf("parent", "child"), log)
    }

    @Test
    fun `a failing initializer makes the member instruction throw a class init error at its position`() {
        val a = vm.createClass("test.A", memberSize = 1)
        a.createNativeClassInitializer().setProcess { throw IllegalStateException("member boom") }
        val test = kit.function("test(I)") {
            append(I.PUSH_1, 3, I.DROP_I) // offset 0–2
            op(I.MSET_I, addClassPool("^test.A"), 0) // offset 3
            append(I.RET)
        }
        val e = kit.runFailing("test(I)") { int(7) }
        kit.assertBuiltin(e, BuiltinExceptionKind.CLASS_INIT, "test.A initialization failed", "member boom")
        assertSame(test, e.originFunction)
        assertEquals(3, e.originPc)
        assertSame(ClassInitState.FAILED, a.initState)
        assertEquals(0, a.getInt(0))
        kit.assertDepths()
    }

    // ---- 判定命令（要件 10.7–10.12） ----

    @Test
    fun `isnull pushes 1 for null and 0 otherwise`() {
        kit.function("t(^test.Test)") { append(I.ISNULL, I.RET) }
        kit.confirm()
        kit.run("t(^test.Test)") { obj(null) }
        kit.run("t(^test.Test)") { obj(testClass.newInstance()) }
        assertEquals(listOf(1, 0), kit.popInts())
        kit.assertDepths()
    }

    @Test
    fun `the reference type isnull variants push 1 for null and 0 otherwise`() {
        val cases = listOf(
            Triple(I.ISNULL_T, Kind.STRING, "T"),
            Triple(I.ISNULL_IA, Kind.INT_ARRAY, "[I"),
            Triple(I.ISNULL_LA, Kind.LONG_ARRAY, "[L"),
            Triple(I.ISNULL_TA, Kind.STRING_ARRAY, "[T"),
            Triple(I.ISNULL_OA, Kind.OBJECT_ARRAY, "[^test.Test"),
        )
        for ((opcode, _, type) in cases) kit.function("n$opcode($type)") { append(opcode, I.RET) }
        kit.confirm()
        for ((opcode, kind, type) in cases) {
            push(kind, null)
            testClass("n$opcode($type)")
            push(kind, sample(kind))
            testClass("n$opcode($type)")
            assertEquals(listOf(1, 0), kit.popInts(), McvmInstructionSet.nameOf(opcode))
            kit.assertDepths()
        }
    }

    @Test
    fun `oeq compares identity including two nulls`() {
        kit.function("t(^test.Test;^test.Test)") { append(I.OEQ, I.RET) }
        kit.confirm()
        val a = testClass.newInstance()
        val b = testClass.newInstance()
        val cases = listOf(
            Triple(a, a, 1),
            Triple(a, b, 0),
            Triple(null, null, 1),
            Triple(null, a, 0),
            Triple(a, null, 0),
        )
        for ((x, y, expected) in cases) {
            kit.run("t(^test.Test;^test.Test)") { obj(x, y) }
            assertEquals(listOf(expected), kit.popInts(), "$x $y")
            kit.assertDepths()
        }
    }

    /** 親子と無関係のクラス。 */
    private val parent = vm.createClass("test.Parent")
    private val child = vm.createClass("test.Child", parent = parent)
    private val other = vm.createClass("test.Other")

    @Test
    fun `isinst covers null self child parent and unrelated classes`() {
        kit.function("toParent(^test.Parent)") { op(I.ISINST, addClassPool("^test.Parent")); append(I.RET) }
        kit.function("toChild(^test.Parent)") { op(I.ISINST, addClassPool("^test.Child")); append(I.RET) }
        kit.confirm()
        val cases = listOf(
            Triple("toParent", null, 0),
            Triple("toParent", parent.newInstance(), 1),
            Triple("toParent", child.newInstance(), 1),
            Triple("toParent", other.newInstance(), 0),
            Triple("toChild", parent.newInstance(), 0),
            Triple("toChild", child.newInstance(), 1),
            Triple("toChild", null, 0),
        )
        for ((name, obj, expected) in cases) {
            kit.run("$name(^test.Parent)") { obj(obj) }
            assertEquals(listOf(expected), kit.popInts(), "$name $obj")
            kit.assertDepths()
        }
    }

    @Test
    fun `checkchild passes null self and children and pushes nothing`() {
        kit.function("toParent(^test.Parent)") { op(I.CHECKCHILD, addClassPool("^test.Parent")); append(I.RET) }
        kit.function("toChild(^test.Parent)") { op(I.CHECKCHILD, addClassPool("^test.Child")); append(I.RET) }
        kit.confirm()
        for ((name, obj) in listOf(
            "toParent" to null,
            "toParent" to parent.newInstance(),
            "toParent" to child.newInstance(),
            "toChild" to child.newInstance(),
            "toChild" to null,
        )) {
            kit.run("$name(^test.Parent)") { obj(obj) }
            kit.assertDepths()
        }
    }

    @Test
    fun `checkchild throws a class cast for a parent or an unrelated object`() {
        val test = kit.function("toChild(^test.Parent)") {
            append(I.PUSH_1, 0, I.DROP_I) // offset 0–2
            op(I.CHECKCHILD, addClassPool("^test.Child")) // offset 3
            append(I.RET)
        }
        kit.confirm()
        val parentError = kit.runFailing("toChild(^test.Parent)") { obj(parent.newInstance()) }
        kit.assertBuiltin(parentError, BuiltinExceptionKind.CLASS_CAST, "test.Parent cannot be cast to test.Child")
        assertSame(test, parentError.originFunction)
        assertEquals(3, parentError.originPc)
        kit.assertDepths()
        val otherError = kit.runFailing("toChild(^test.Parent)") { obj(other.newInstance()) }
        kit.assertBuiltin(otherError, BuiltinExceptionKind.CLASS_CAST, "test.Other cannot be cast to test.Child")
        kit.assertDepths()
    }

    // ---- 確保なし（要件 2.8）: 値を作らない命令 ----

    @Test
    fun `object and member instructions do not allocate`() {
        val kit = BytecodeTestKit(Mcvm.create(maxInstruction = Int.MAX_VALUE))
        val vm = kit.vm
        kit.function("loop(I;^test.Test)") {
            val cls = addClassPool("^test.Test")
            val loop = createAnchor()
            val end = createAnchor()
            placeAnchor(loop)
            append(I.DUP_I, I.SETF)
            append(I.JEL); appendIndex(end)
            // フィールド: 0 番を読んで 1 番に書く。自分自身を 2 番に書いて読み、捨てる
            append(I.DUP_O); op(I.OGET_I, 0)
            append(I.DUP_O); op(I.OSET_I, 1)
            append(I.DUP_O, I.DUP_O); op(I.OSET_O, 2)
            append(I.DUP_O); op(I.OGET_O, 2); append(I.DROP_O)
            // メンバー: 0 番を読んで書き戻す
            op(I.MGET_L, cls, 0); op(I.MSET_L, cls, 0)
            // 判定
            append(I.DUP_O, I.ISNULL, I.DROP_I)
            append(I.DUP_O, I.DUP_O, I.OEQ, I.DROP_I)
            append(I.DUP_O); op(I.ISINST, cls); append(I.DROP_I)
            append(I.DUP_O); op(I.CHECKCHILD, cls)
            append(I.NULL_T, I.ISNULL_T, I.DROP_I)
            append(I.NULL_OA, I.ISNULL_OA, I.DROP_I)
            append(I.PUSH_1, 1, I.ISUB)
            append(I.JMP); appendIndex(loop)
            placeAnchor(end)
            append(I.DROP_I, I.DROP_O, I.RET)
        }
        kit.confirm()
        val obj = kit.testClass.newInstance()
        val bytes = AllocationMeter.allocatedBytes(iterations = 1, warmup = 20) {
            vm.pushInt(100_000)
            vm.pushObject(obj)
            kit.testClass("loop(I;^test.Test)")
        }
        kit.assertDepths()
        assertSame(obj, obj.getObject(2))
        assertTrue(bytes <= 4096, "allocated $bytes bytes")
    }
}
