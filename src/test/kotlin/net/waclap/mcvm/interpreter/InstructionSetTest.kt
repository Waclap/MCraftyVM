// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * opcode 定数と命令の形式表の検査（要件 19.1, 19.2）。
 *
 * 期待値は表を複製せず、リポジトリの `docs/instruction-set.md` の命令表をテスト内で読み取って作る。
 * これにより、定数・命令名・オペランド形式が公開ドキュメントと一致することを直接確かめる。
 */
class InstructionSetTest {
    /** ドキュメントの命令表 1 行分（opcode・命令名・オペランド形式）。 */
    private data class TableEntry(val opcode: Int, val name: String, val format: OperandFormat)

    /** ドキュメントのオペランド表記（バッククォートを除いたもの）をオペランド形式へ写す。 */
    private fun formatOfNotation(notation: String): OperandFormat =
        when (notation.trim()) {
            "" -> OperandFormat.NONE
            "#0" -> OperandFormat.CONST1
            "#0\$2" -> OperandFormat.CONST2
            "#0\$4" -> OperandFormat.CONST4
            "\$0" -> OperandFormat.INDEX
            "\$0 \$1" -> OperandFormat.INDEX2
            "#0 \$1" -> OperandFormat.CONST1_INDEX
            else -> error("命令表に未知のオペランド表記があります: '$notation'")
        }

    /** `docs/instruction-set.md` の命令表（`| 0x.. | `name` | `operand` | action |` の行）を読み取る。 */
    private val tableEntries: List<TableEntry> by lazy {
        val doc = Paths.get(System.getProperty("user.dir"), "docs", "instruction-set.md")
        val row = Regex("""^\|\s*0x([0-9A-Fa-f]{2})\s*\|\s*(\S+)\s*\|([^|]*)\|""")
        Files.readAllLines(doc, Charsets.UTF_8).mapNotNull { line ->
            row.find(line)?.let { match ->
                val (hex, name, operand) = match.destructured
                TableEntry(hex.toInt(16), name.removeSurrounding("`"), formatOfNotation(operand.replace("`", "")))
            }
        }.sortedBy { it.opcode } // ドキュメントは分類ごとに表を分けているので、opcode の順に並べ直す
    }

    /** [McvmPrimitiveInstructions] の opcode 定数（`COUNT` を除く）を名前 → 値で集める。 */
    private fun declaredOpcodeConstants(): Map<String, Int> =
        McvmPrimitiveInstructions::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && Modifier.isFinal(it.modifiers) && it.type == Int::class.javaPrimitiveType }
            .filter { it.name != "COUNT" }
            .associate { it.name to it.getInt(null) }

    @Test
    fun `instruction table has 251 contiguous opcodes from 0x00 to 0xFA`() {
        assertEquals(251, tableEntries.size)
        assertEquals((0x00..0xFA).toList(), tableEntries.map { it.opcode })
        assertEquals(tableEntries.size, tableEntries.map { it.name }.toSet().size, "命令名が重複している")
    }

    @Test
    fun `constants match documented names and opcodes without gaps`() {
        val expected = tableEntries.associate { it.name.uppercase() to it.opcode }
        assertEquals(expected, declaredOpcodeConstants())
        assertEquals(251, McvmPrimitiveInstructions.COUNT)
    }

    @Test
    fun `representative constants have documented values`() {
        assertEquals(0x00, McvmPrimitiveInstructions.PUSH_1)
        assertEquals(0x02, McvmPrimitiveInstructions.PUSH_4)
        assertEquals(0x6C, McvmPrimitiveInstructions.JMP)
        assertEquals(0xB4, McvmPrimitiveInstructions.FUN)
        assertEquals(0xD7, McvmPrimitiveInstructions.STR_EX)
        assertEquals(0xDF, McvmPrimitiveInstructions.RET)
        assertEquals(0xE1, McvmPrimitiveInstructions.TRY)
        assertEquals(0xE2, McvmPrimitiveInstructions.TRYEND)
        assertEquals(0xE7, McvmPrimitiveInstructions.ISNULL_OA)
        assertEquals(0xE8, McvmPrimitiveInstructions.JEQ)
        assertEquals(0xED, McvmPrimitiveInstructions.JLE)
        assertEquals(0xEE, McvmPrimitiveInstructions.INC)
        assertEquals(0xEF, McvmPrimitiveInstructions.DEC)
        assertEquals(0xF0, McvmPrimitiveInstructions.FPOWI)
        assertEquals(0xF1, McvmPrimitiveInstructions.DPOWI)
        assertEquals(0xF2, McvmPrimitiveInstructions.SRC_WITH)
        assertEquals(0xF3, McvmPrimitiveInstructions.SRC_WITHD)
        assertEquals(0xF4, McvmPrimitiveInstructions.SRC_NEXT)
        assertEquals(0xF5, McvmPrimitiveInstructions.SRC_POP)
        assertEquals(0xF6, McvmPrimitiveInstructions.SRUN)
        assertEquals(0xF7, McvmPrimitiveInstructions.SEVAL)
        assertEquals(0xF8, McvmPrimitiveInstructions.SRUND)
        assertEquals(0xF9, McvmPrimitiveInstructions.SEVALD)
        assertEquals(0xFA, McvmPrimitiveInstructions.SRUNALL)
    }

    @Test
    fun `every defined opcode has documented name and operand format`() {
        for (entry in tableEntries) {
            assertTrue(McvmInstructionSet.isDefined(entry.opcode), "0x%02X".format(entry.opcode))
            assertEquals(entry.name, McvmInstructionSet.nameOf(entry.opcode), "0x%02X".format(entry.opcode))
            assertEquals(entry.format, McvmInstructionSet.formatOf(entry.opcode), "0x%02X".format(entry.opcode))
        }
    }

    @Test
    fun `operand formats of notable instructions`() {
        assertEquals(OperandFormat.CONST1, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.PUSH_1))
        assertEquals(OperandFormat.CONST2, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.PUSH_2))
        assertEquals(OperandFormat.CONST4, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.PUSH_4))
        assertEquals(OperandFormat.CONST4, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.STR_EX))
        assertEquals(OperandFormat.CONST4, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.LONG_EX))
        assertEquals(OperandFormat.INDEX, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.TRY))
        assertEquals(OperandFormat.INDEX, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.TRYEND))
        assertEquals(OperandFormat.INDEX, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.METHOD))
        assertEquals(OperandFormat.INDEX2, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.INIT))
        assertEquals(OperandFormat.INDEX2, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.FUN))
        assertEquals(OperandFormat.INDEX2, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.MSET_OA))
        assertEquals(OperandFormat.NONE, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.RET))
        assertEquals(OperandFormat.CONST1_INDEX, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.JGE))
        assertEquals(OperandFormat.CONST1_INDEX, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.INC))
        assertEquals("jle", McvmInstructionSet.nameOf(McvmPrimitiveInstructions.JLE))
        assertEquals("dec", McvmInstructionSet.nameOf(McvmPrimitiveInstructions.DEC))
        assertEquals(OperandFormat.NONE, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.FPOWI))
        assertEquals(OperandFormat.NONE, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.DPOWI))
        assertEquals("fpowi", McvmInstructionSet.nameOf(McvmPrimitiveInstructions.FPOWI))
        assertEquals("dpowi", McvmInstructionSet.nameOf(McvmPrimitiveInstructions.DPOWI))
        assertEquals(OperandFormat.NONE, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.SRC_WITH))
        assertEquals(OperandFormat.INDEX, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.SRC_WITHD))
        assertEquals(OperandFormat.INDEX, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.SRC_NEXT))
        assertEquals(OperandFormat.NONE, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.SRC_POP))
        assertEquals(OperandFormat.NONE, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.SRUN))
        assertEquals(OperandFormat.NONE, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.SEVAL))
        assertEquals(OperandFormat.INDEX, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.SRUND))
        assertEquals(OperandFormat.INDEX, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.SEVALD))
        assertEquals(OperandFormat.INDEX, McvmInstructionSet.formatOf(McvmPrimitiveInstructions.SRUNALL))
        assertEquals("srunall", McvmInstructionSet.nameOf(McvmPrimitiveInstructions.SRUNALL))
        assertEquals("src_withd", McvmInstructionSet.nameOf(McvmPrimitiveInstructions.SRC_WITHD))
        assertEquals("try", McvmInstructionSet.nameOf(McvmPrimitiveInstructions.TRY))
        assertEquals("tryend", McvmInstructionSet.nameOf(McvmPrimitiveInstructions.TRYEND))
    }

    @Test
    fun `opcodes 0xFB to 0xFF are undefined`() {
        for (opcode in 0xFB..0xFF) {
            assertFalse(McvmInstructionSet.isDefined(opcode), "0x%02X".format(opcode))
            assertFailsWith<IllegalArgumentException> { McvmInstructionSet.nameOf(opcode) }
            assertFailsWith<IllegalArgumentException> { McvmInstructionSet.formatOf(opcode) }
        }
    }

    @Test
    fun `values outside a byte are undefined`() {
        for (opcode in listOf(-1, 0x100, Int.MIN_VALUE, Int.MAX_VALUE)) {
            assertFalse(McvmInstructionSet.isDefined(opcode))
            assertFailsWith<IllegalArgumentException> { McvmInstructionSet.nameOf(opcode) }
            assertFailsWith<IllegalArgumentException> { McvmInstructionSet.formatOf(opcode) }
        }
    }
}
