// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CharsetEncoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * 中間レコードの列をバイト列（版 1）に符号化する（要件 2.5, 3.1–3.3, 9.1–9.3）。
 *
 * バイト配置は design の BinaryLayout の表に従う。クラスモデルは参照しない。
 */
internal object RecordEncoder {
    /**
     * [classes] を記録順に符号化する。同じレコード列からは常に同じバイト列を生成する（要件 3.3）。
     *
     * @throws McvmBinaryFormatException 文字列が UTF-8 に符号化できないとき（[BinaryFormatError.UNENCODABLE_STRING]、位置 -1）。
     *   どのクラス・関数・項目の文字列かを説明に含める（要件 2.5）。
     */
    fun encode(classes: List<ClassRecord>): ByteArray {
        val sink = ByteSink(StandardCharsets.UTF_8.newEncoder())
        sink.writeBytes(BinaryLayout.MAGIC)
        sink.writeShort(BinaryLayout.VERSION)
        sink.writeInt(classes.size)
        for (record in classes) sink.writeClass(record)
        return sink.toByteArray()
    }

    private fun ByteSink.writeClass(record: ClassRecord) = section(BinaryLayout.SECTION_CLASS) {
        val where = "class '${record.name}'"
        writeString(record.name) { "$where name" }
        writeString(record.parentName.orEmpty()) { "$where parent name" }
        writeInt(record.memberSize)
        writeInt(record.fieldSize)
        writeInt(record.functions.size)
        for (function in record.functions) writeFunction(record.name, function)
        val initializer = record.initializer
        if (initializer == null) {
            writeInt(0)
        } else {
            writeInt(1)
            writeInitializer(record.name, initializer)
        }
    }

    private fun ByteSink.writeFunction(className: String, function: FunctionRecord) {
        val where = "class '$className' function '${function.signature}'"
        when (function) {
            is NormalFunctionRecord -> section(BinaryLayout.SECTION_NORMAL_FUNCTION) {
                writeString(function.signature) { "$where signature" }
                writeBody(function, where)
            }
            is NativeFunctionRecord -> section(BinaryLayout.SECTION_NATIVE_FUNCTION) {
                writeString(function.signature) { "$where signature" }
            }
        }
    }

    private fun ByteSink.writeInitializer(className: String, initializer: FunctionRecord) {
        val where = "class '$className' initializer '${NativeBinder.CLASS_INITIALIZER}'"
        when (initializer) {
            is NormalFunctionRecord -> section(BinaryLayout.SECTION_NORMAL_INITIALIZER) { writeBody(initializer, where) }
            is NativeFunctionRecord -> section(BinaryLayout.SECTION_NATIVE_INITIALIZER) { }
        }
    }

    /** 通常関数と通常の初期化子で共通の関数本体（要件 9.2）。 */
    private fun ByteSink.writeBody(function: NormalFunctionRecord, where: String) {
        for (size in function.sizes) writeInt(size)
        writeInt(function.code.size)
        writeBytes(function.code)
        writeStringList(function.signaturePool) { "$where signaturePool[$it]" }
        writeStringList(function.classPool) { "$where classPool[$it]" }
        writeStringList(function.stringPool) { "$where stringPool[$it]" }
        writeInt(function.longPool.size)
        for (value in function.longPool) writeLong(value)
        writeInt(function.anchors.size)
        for (pc in function.anchors) writeInt(pc)
        writeInt(function.commandArrays.size)
        function.commandArrays.forEachIndexed { index, commands ->
            writeStringList(commands) { "$where commandArrays[$index][$it]" }
        }
        writeInt(function.exceptionTable.size / EXCEPTION_ENTRY_WIDTH)
        for (anchor in function.exceptionTable) writeInt(anchor)
    }

    private inline fun ByteSink.writeStringList(values: List<String>, crossinline where: (Int) -> String) {
        writeInt(values.size)
        values.forEachIndexed { index, value -> writeString(value) { where(index) } }
    }

    private const val EXCEPTION_ENTRY_WIDTH = 3

    /** 伸長するバッファ。区画の長さ欄は仮置きし、内容を書いた後で埋める。 */
    private class ByteSink(private val encoder: CharsetEncoder) {
        private var buffer = ByteArray(256)
        private var size = 0

        init {
            encoder.onMalformedInput(CodingErrorAction.REPORT)
            encoder.onUnmappableCharacter(CodingErrorAction.REPORT)
        }

        fun writeByte(value: Int) {
            ensure(1)
            buffer[size++] = value.toByte()
        }

        fun writeShort(value: Int) {
            writeByte(value ushr 8)
            writeByte(value)
        }

        fun writeInt(value: Int) {
            ensure(4)
            putInt(size, value)
            size += 4
        }

        fun writeLong(value: Long) {
            writeInt((value ushr 32).toInt())
            writeInt(value.toInt())
        }

        fun writeBytes(bytes: ByteArray) {
            ensure(bytes.size)
            bytes.copyInto(buffer, size)
            size += bytes.size
        }

        /** `i32` バイト長 + UTF-8。符号化できなければ [where] の位置づけで書き出し時の誤りにする。 */
        inline fun writeString(value: String, where: () -> String) {
            val encoded = try {
                encoder.reset().encode(CharBuffer.wrap(value))
            } catch (_: CharacterCodingException) {
                throw McvmBinaryFormatException(BinaryFormatError.UNENCODABLE_STRING, -1, "${where()}: cannot encode as UTF-8")
            }
            val bytes = ByteArray(encoded.remaining())
            encoded.get(bytes)
            writeInt(bytes.size)
            writeBytes(bytes)
        }

        /** `u8` 種類 + `i32` 内容の長さ + [content] の区画を書く。 */
        inline fun section(kind: Int, content: ByteSink.() -> Unit) {
            writeByte(kind)
            val lengthAt = size
            writeInt(0)
            content()
            putInt(lengthAt, size - lengthAt - 4)
        }

        fun toByteArray(): ByteArray = buffer.copyOf(size)

        private fun putInt(at: Int, value: Int) {
            buffer[at] = (value ushr 24).toByte()
            buffer[at + 1] = (value ushr 16).toByte()
            buffer[at + 2] = (value ushr 8).toByte()
            buffer[at + 3] = value.toByte()
        }

        private fun ensure(additional: Int) {
            val required = size + additional
            if (required <= buffer.size) return
            var capacity = buffer.size
            while (capacity < required) capacity *= 2
            buffer = buffer.copyOf(capacity)
        }
    }
}
