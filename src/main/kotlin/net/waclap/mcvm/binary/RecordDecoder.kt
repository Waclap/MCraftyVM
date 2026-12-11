// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.binary

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * バイト列（版 1）を中間レコードの列に復号し、形式の誤りを検出する（要件 2.5, 3.2, 3.4, 6.1–6.5, 6.8, 9.2, 9.8）。
 *
 * 位置つきのカーソルで読み、各レコードに区画の先頭位置を記録する。クラスモデルは参照せず、
 * 名前・サイズ・シグネチャの文法は検査しない（クラスモデルが登録時に検査する）。
 *
 * 誤りの位置の規則（design）:
 * - 形式の誤りは、読み取ろうとした値の先頭位置（文字列は長さ欄の位置）
 * - [BinaryFormatError.LENGTH_MISMATCH] は区画の先頭（種類のバイト）の位置
 * - [BinaryFormatError.TRAILING_DATA] は余分なバイトの先頭位置
 * - [BinaryFormatError.DUPLICATE_INITIALIZER] は初期化子数の欄の位置
 */
internal object RecordDecoder {
    /**
     * [bytes] 全体を復号し、クラスのレコードを記録順に返す。
     *
     * @throws McvmBinaryFormatException 形式の誤りがあるとき。
     */
    fun decode(bytes: ByteArray): List<ClassRecord> {
        val reader = ByteReader(bytes, StandardCharsets.UTF_8.newDecoder())
        reader.readMagic()
        reader.readVersion()
        val count = reader.readCount(SECTION_HEADER_BYTES, "class count")
        val classes = List(count) { reader.readClass() }
        reader.requireEnd()
        return classes
    }

    private fun ByteReader.readMagic() {
        val magic = BinaryLayout.MAGIC
        val found = readBytes(magic.size)
        if (!(found contentEquals magic)) {
            fail(BinaryFormatError.BAD_MAGIC, 0, "expected 'MCVB', found ${found.toHex()}")
        }
    }

    private fun ByteReader.readVersion() {
        val at = position
        val version = readShort()
        if (version != BinaryLayout.VERSION) {
            fail(BinaryFormatError.UNSUPPORTED_VERSION, at, "version $version (supported: ${BinaryLayout.VERSION})")
        }
    }

    private fun ByteReader.readClass(): ClassRecord = section(CLASS_KINDS, "class") { _, start ->
        val name = readString()
        val parentName = readString()
        val memberSize = readInt()
        val fieldSize = readInt()
        val functions = List(readCount(SECTION_HEADER_BYTES, "function count of class '$name'")) { readFunction() }
        val initializer = when (readInitializerCount(name)) {
            0 -> null
            else -> readInitializer()
        }
        ClassRecord(name, parentName.ifEmpty { null }, memberSize, fieldSize, functions, initializer, start)
    }

    /** 初期化子数（0 または 1）。負なら [BinaryFormatError.NEGATIVE_LENGTH]、2 以上なら [BinaryFormatError.DUPLICATE_INITIALIZER]（要件 9.8）。 */
    private fun ByteReader.readInitializerCount(className: String): Int {
        val at = position
        val count = readInt()
        when {
            count < 0 -> fail(BinaryFormatError.NEGATIVE_LENGTH, at, "initializer count of class '$className' is $count")
            count >= 2 -> fail(BinaryFormatError.DUPLICATE_INITIALIZER, at, "class '$className' has $count initializers")
        }
        requireCountFits(count, SECTION_HEADER_BYTES, at, "initializer count of class '$className'")
        return count
    }

    private fun ByteReader.readFunction(): FunctionRecord = section(FUNCTION_KINDS, "function") { kind, start ->
        val signature = readString()
        when (kind) {
            BinaryLayout.SECTION_NATIVE_FUNCTION -> NativeFunctionRecord(signature, start)
            else -> readBody(signature, start)
        }
    }

    private fun ByteReader.readInitializer(): FunctionRecord = section(INITIALIZER_KINDS, "initializer") { kind, start ->
        when (kind) {
            BinaryLayout.SECTION_NATIVE_INITIALIZER -> NativeFunctionRecord(NativeBinder.CLASS_INITIALIZER, start)
            else -> readBody(NativeBinder.CLASS_INITIALIZER, start)
        }
    }

    /** 通常関数と通常の初期化子で共通の関数本体。 */
    private fun ByteReader.readBody(signature: String, offset: Int): NormalFunctionRecord {
        val sizes = IntArray(FRAME_SIZE_COUNT) { readInt() }
        val code = readBytes(readCount(1, "code length"))
        val signaturePool = readStringList("signature pool")
        val classPool = readStringList("class pool")
        val stringPool = readStringList("string pool")
        val longPool = LongArray(readCount(Long.SIZE_BYTES, "long pool")) { readLong() }
        val anchors = IntArray(readCount(Int.SIZE_BYTES, "anchors")) { readInt() }
        val commandArrays = List(readCount(Int.SIZE_BYTES, "command arrays")) { readStringList("command array") }
        val exceptionTable = IntArray(readCount(EXCEPTION_ENTRY_BYTES, "exception table") * EXCEPTION_ENTRY_WIDTH) { readInt() }
        return NormalFunctionRecord(
            signature, sizes, code, signaturePool, classPool, stringPool, longPool, anchors, commandArrays, exceptionTable, offset,
        )
    }

    private fun ByteReader.readStringList(what: String): List<String> = List(readCount(Int.SIZE_BYTES, what)) { readString() }

    private fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    private val CLASS_KINDS = setOf(BinaryLayout.SECTION_CLASS)
    private val FUNCTION_KINDS = setOf(BinaryLayout.SECTION_NORMAL_FUNCTION, BinaryLayout.SECTION_NATIVE_FUNCTION)
    private val INITIALIZER_KINDS = setOf(BinaryLayout.SECTION_NORMAL_INITIALIZER, BinaryLayout.SECTION_NATIVE_INITIALIZER)

    /** 区画の最小バイト数（種類 1 + 長さ 4）。 */
    private const val SECTION_HEADER_BYTES = 5
    private const val FRAME_SIZE_COUNT = 8
    private const val EXCEPTION_ENTRY_WIDTH = 3
    private const val EXCEPTION_ENTRY_BYTES = EXCEPTION_ENTRY_WIDTH * Int.SIZE_BYTES

    /**
     * 位置つきのカーソル。
     *
     * 区画の内容を読んでいる間は、読み取りの上限が区画の終了位置になる。上限を越える読み取りは、
     * 区画の外なら [BinaryFormatError.TRUNCATED]、区画の中なら区画の先頭位置で [BinaryFormatError.LENGTH_MISMATCH] にする。
     */
    private class ByteReader(private val bytes: ByteArray, private val decoder: CharsetDecoder) {
        var position = 0
            private set

        /** 読み取りの上限（区画の終了位置。区画の外ではバイト列の長さ）。 */
        private var limit = bytes.size

        /** 読んでいる区画の先頭位置。区画の外では -1。 */
        private var sectionStart = -1

        init {
            decoder.onMalformedInput(CodingErrorAction.REPORT)
            decoder.onUnmappableCharacter(CodingErrorAction.REPORT)
        }

        private val remaining: Int get() = bytes.size - position

        fun fail(error: BinaryFormatError, at: Int, detail: String, cause: Throwable? = null): Nothing =
            throw McvmBinaryFormatException(error, at, detail, cause)

        fun readByte(): Int {
            ensureReadable(1)
            return bytes[position++].toInt() and 0xFF
        }

        fun readShort(): Int {
            ensureReadable(2)
            return (readByte() shl 8) or readByte()
        }

        fun readInt(): Int {
            ensureReadable(Int.SIZE_BYTES)
            var value = 0
            repeat(Int.SIZE_BYTES) { value = (value shl 8) or (bytes[position++].toInt() and 0xFF) }
            return value
        }

        fun readLong(): Long = (readInt().toLong() shl 32) or (readInt().toLong() and 0xFFFF_FFFFL)

        fun readBytes(count: Int): ByteArray {
            ensureReadable(count)
            val result = bytes.copyOfRange(position, position + count)
            position += count
            return result
        }

        /**
         * `i32` の個数・長さを読む。1 要素が少なくとも [minBytes] バイトを占めるものとして、
         * 負なら [BinaryFormatError.NEGATIVE_LENGTH]、残りバイト数に収まらなければ [BinaryFormatError.TRUNCATED] にする。
         * 呼び出し側は検査を通った個数だけを確保する。
         */
        fun readCount(minBytes: Int, what: String): Int {
            val at = position
            val count = readInt()
            if (count < 0) fail(BinaryFormatError.NEGATIVE_LENGTH, at, "$what is $count")
            requireCountFits(count, minBytes, at, what)
            return count
        }

        fun requireCountFits(count: Int, minBytes: Int, at: Int, what: String) {
            if (count.toLong() * minBytes > remaining) {
                fail(BinaryFormatError.TRUNCATED, at, "$what $count needs at least ${count.toLong() * minBytes} bytes, $remaining remaining")
            }
        }

        /** `i32` バイト長 + UTF-8 の文字列。不正な並びは文字列の先頭位置で [BinaryFormatError.INVALID_STRING]。 */
        fun readString(): String {
            val at = position
            val length = readCount(1, "string length")
            ensureReadable(length)
            val text = try {
                decoder.decode(ByteBuffer.wrap(bytes, position, length)).toString()
            } catch (exception: CharacterCodingException) {
                fail(BinaryFormatError.INVALID_STRING, at, "string of $length bytes is not valid UTF-8", exception)
            }
            position += length
            return text
        }

        /**
         * `u8` 種類 + `i32` 内容の長さ + 内容の区画を読む。[content] には種類と区画の先頭位置を渡す。
         *
         * 種類が [kinds] に無ければ [BinaryFormatError.UNKNOWN_SECTION]、長さが負なら [BinaryFormatError.NEGATIVE_LENGTH]、
         * 残りバイト数を超えれば [BinaryFormatError.TRUNCATED]、外側の区画を越えるか内容の読み取り長と一致しなければ
         * [BinaryFormatError.LENGTH_MISMATCH]。
         */
        inline fun <T> section(kinds: Set<Int>, what: String, content: ByteReader.(kind: Int, start: Int) -> T): T {
            val start = position
            val kind = readByte()
            if (kind !in kinds) fail(BinaryFormatError.UNKNOWN_SECTION, start, "unknown $what section kind 0x%02X".format(kind))
            val lengthAt = position
            val length = readInt()
            if (length < 0) fail(BinaryFormatError.NEGATIVE_LENGTH, lengthAt, "$what section length is $length")
            if (length > remaining) fail(BinaryFormatError.TRUNCATED, lengthAt, "$what section length $length, $remaining remaining")
            val end = position + length
            if (end > limit) fail(BinaryFormatError.LENGTH_MISMATCH, sectionStart, "$what section ends after its enclosing section")

            val outerLimit = limit
            val outerStart = sectionStart
            limit = end
            sectionStart = start
            val result = content(kind, start)
            if (position != end) {
                fail(BinaryFormatError.LENGTH_MISMATCH, start, "$what section length $length, read ${position - start - SECTION_HEADER_BYTES}")
            }
            limit = outerLimit
            sectionStart = outerStart
            return result
        }

        /** 最後のクラスの後にバイトが残っていれば [BinaryFormatError.TRAILING_DATA]。 */
        fun requireEnd() {
            if (position < bytes.size) fail(BinaryFormatError.TRAILING_DATA, position, "${bytes.size - position} extra bytes")
        }

        private fun ensureReadable(count: Int) {
            if (count <= limit - position) return
            if (sectionStart < 0) {
                fail(BinaryFormatError.TRUNCATED, position, "need $count bytes, ${limit - position} remaining")
            }
            fail(BinaryFormatError.LENGTH_MISMATCH, sectionStart, "content runs past the end of its section")
        }
    }
}
