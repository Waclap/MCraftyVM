// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import java.lang.classfile.ClassFile
import java.lang.classfile.instruction.InvokeInstruction
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * フェーズの検査（`Mcvm.checkConfirmed`、`McvmModel.requireRegistration`）がインライン化されていることを、
 * main のコンパイル出力のバイトコードで確かめる。
 *
 * どちらも操作名を `() -> String` で受け取る `inline fun` で、正常な経路では操作名の文字列を作らない。
 * インライン化されずに呼び出しが残ると、ラムダのオブジェクトの確保や文字列の組み立てが正常な経路に戻りうる。
 * 読み取りには JDK のクラスファイル API（`java.lang.classfile`）を使う。
 */
class PhaseCheckInliningTest {

    /** 1 個の呼び出し命令の位置と呼び先。 */
    private data class Invocation(val owner: String, val method: String, val target: String) {
        override fun toString(): String = "$owner.$method -> $target"
    }

    @Test
    fun `phase checks are inlined at every call site`() {
        val invocations = mainClassFiles().flatMap(::invocations)
        // internal なメソッドの名前にはモジュール名の接尾辞（`$mcrafty_vm` など）が付くので、`$` より前で比べる
        val remaining = invocations.filter { it.target.substringAfterLast('.').substringBefore('$') in INLINED_CHECKS }
        assertTrue(
            remaining.isEmpty(),
            "インライン化されていないフェーズの検査の呼び出し:\n" + remaining.joinToString("\n"),
        )
    }

    @Test
    fun `inlined phase checks read the phase directly at the entry points`() {
        // 検査が空振りしていないこと: インライン化された本体（isConfirmed の読み出し）が呼び出し側に展開されている
        val invocations = mainClassFiles().flatMap(::invocations)
        for ((owner, method) in EXPECTED_INLINE_SITES) {
            assertTrue(
                invocations.any { it.owner == owner && it.method == method && it.target.endsWith(".$IS_CONFIRMED") },
                "$owner.$method に $IS_CONFIRMED の読み出しが展開されていない",
            )
        }
    }

    /** main のコンパイル出力にある MCrafty VM の全クラスファイル。主要なクラスが無ければ失敗させる。 */
    private fun mainClassFiles(): List<Path> {
        val root = mainClassRoot()
        val files = Files.walk(root).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.extension == "class" }.toList()
        }
        val names = files.map { root.relativize(it).toString().replace('\\', '/') }
        for (required in REQUIRED_CLASSES) {
            if (required !in names) fail("$required が見つからない（検査が空振りする）: $root")
        }
        return files
    }

    /** [Mcvm] を読み込んだ場所から求めた、`net/waclap/mcvm` パッケージのディレクトリ。 */
    private fun mainClassRoot(): Path {
        val resource = "${Mcvm::class.java.name.replace('.', '/')}.class"
        val url = Mcvm::class.java.classLoader.getResource(resource)
            ?: fail("$resource がクラスパスに見つからない")
        if (url.protocol != "file") fail("$resource がディレクトリから読み込まれていない（$url）。main のコンパイル出力を検査できない")
        val root = Paths.get(url.toURI()).parent.parent
        if (!root.isDirectory()) fail("MCrafty VM のクラスのディレクトリが見つからない: $root")
        return root
    }

    /** クラスファイル [file] の全メソッドにある呼び出し命令。 */
    private fun invocations(file: Path): List<Invocation> {
        val model = ClassFile.of().parse(file.readBytes())
        val owner = model.thisClass().asInternalName().substringAfterLast('/')
        return model.methods().flatMap { method ->
            val name = method.methodName().stringValue()
            method.code().map { code ->
                code.elementList().filterIsInstance<InvokeInstruction>().map { invoke ->
                    val target = invoke.owner().asInternalName().substringAfterLast('/') + "." + invoke.name().stringValue()
                    Invocation(owner, name, target)
                }
            }.orElse(emptyList())
        }
    }

    private companion object {
        /** インライン化されるべきフェーズの検査の名前。 */
        val INLINED_CHECKS = setOf("checkConfirmed", "requireRegistration")

        /** 確定済みかを読む getter の名前。 */
        const val IS_CONFIRMED = "isConfirmed"

        /** 検査が展開されているはずの呼び出し側（クラス名, メソッド名）。 */
        val EXPECTED_INLINE_SITES = listOf(
            "Mcvm" to "invokeStatic",
            "Mcvm" to "invokeMethod",
            "McvmModel" to "createClass",
            "McvmClass" to "createNormalFun",
            "FrameImage" to "append",
            "NativeFunction" to "setProcess",
        )

        /** 走査の対象に必ず含まれるクラスファイル（`net/waclap/mcvm` からの相対パス）。 */
        val REQUIRED_CLASSES = listOf(
            "interpreter/Mcvm.class",
            "model/McvmModel.class",
            "model/McvmClass.class",
            "model/FrameImage.class",
            "model/NativeFunction.class",
        )
    }
}
