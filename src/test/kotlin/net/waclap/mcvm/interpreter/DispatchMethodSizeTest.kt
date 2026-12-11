// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * インタプリタのパッケージ（main のコンパイル出力）の全クラスの全メソッドのバイトコード長が、HotSpot が JIT コンパイルを
 * 諦める上限（`-XX:-DontCompileHugeMethods` の既定で 8000 バイト）未満であることを確かめる
 * （design の Testing Strategy の `DispatchMethodSizeTest`、Performance & Scalability）。
 *
 * 主ループ（`runLoop`）が上限を超えるとインタープリター実行のままになり、命令の実行が大幅に遅くなる。
 * 読み取りには JDK のクラスファイル API（`java.lang.classfile`）を使う。
 */
class DispatchMethodSizeTest {

    /** 1 個のメソッドのコード長。 */
    private data class MethodSize(val owner: String, val name: String, val descriptor: String, val length: Int) {
        override fun toString(): String = "$owner.$name$descriptor: $length bytes"
    }

    @Test
    fun `every method of the interpreter package is shorter than the JIT limit`() {
        val sizes = interpreterClassFiles().flatMap(::methodSizes)
        // 主ループを実際に検査していること（クラスの探索が空振りしていないこと）
        assertTrue(
            sizes.any { it.owner == EXECUTION_LOOP_CLASS && it.name == RUN_LOOP },
            "$EXECUTION_LOOP_CLASS.$RUN_LOOP が見つからない（検査が空振りしている）",
        )
        val tooLarge = sizes.filter { it.length >= HUGE_METHOD_LIMIT }
        val largest = sizes.sortedByDescending { it.length }.take(5)
        assertTrue(
            tooLarge.isEmpty(),
            "コード長が $HUGE_METHOD_LIMIT バイト以上のメソッド:\n" + tooLarge.joinToString("\n") +
                "\n（上位: ${largest.joinToString()}）",
        )
    }

    /** main のコンパイル出力にある interpreter パッケージの全クラスファイル。1 件も無ければ失敗させる。 */
    private fun interpreterClassFiles(): List<Path> {
        val dir = interpreterClassDir()
        val files = Files.list(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.extension == "class" }.toList()
        }
        if (files.isEmpty()) fail("interpreter パッケージのクラスファイルが 1 つも無い（検査が空振りする）: $dir")
        if (files.none { it.name == "Mcvm.class" }) fail("Mcvm.class が見つからない: $dir")
        return files
    }

    /** [Mcvm] を読み込んだ場所（main のコンパイル出力のディレクトリ）にある interpreter パッケージのディレクトリ。 */
    private fun interpreterClassDir(): Path {
        val resource = "${Mcvm::class.java.name.replace('.', '/')}.class"
        val url = Mcvm::class.java.classLoader.getResource(resource)
            ?: fail("$resource がクラスパスに見つからない")
        if (url.protocol != "file") fail("$resource がディレクトリから読み込まれていない（$url）。main のコンパイル出力を検査できない")
        val dir = Paths.get(url.toURI()).parent
        if (!dir.isDirectory()) fail("interpreter パッケージのクラスのディレクトリが見つからない: $dir")
        return dir
    }

    /** クラスファイル [file] の、コードを持つ全メソッドのコード長。 */
    private fun methodSizes(file: Path): List<MethodSize> {
        val model = ClassFile.of().parse(file.readBytes())
        val owner = model.thisClass().asInternalName().substringAfterLast('/')
        return model.methods().mapNotNull { method ->
            method.findAttribute(Attributes.code()).map { code ->
                MethodSize(owner, method.methodName().stringValue(), method.methodType().stringValue(), code.codeLength())
            }.orElse(null)
        }
    }

    private companion object {
        /** HotSpot の `HugeMethodLimit`（これ以上のメソッドは JIT コンパイルされない）。 */
        const val HUGE_METHOD_LIMIT = 8000

        /** 主ループを持つクラスとメソッドの名前。 */
        const val EXECUTION_LOOP_CLASS = "ExecutionLoopKt"
        const val RUN_LOOP = "runLoop"
    }
}
