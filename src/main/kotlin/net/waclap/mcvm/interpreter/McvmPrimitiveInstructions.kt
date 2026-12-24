// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.interpreter

/**
 * MCrafty VM の全 opcode の名前付き定数（要件 19.1）。
 *
 * 定数名は `docs/instruction-set.md` の命令名を大文字にしたもの（`push_1` → [PUSH_1]、`str_ex` → [STR_EX]、`fun` → [FUN]）で、
 * 値は memo の命令表と 1 対 1 に対応する（0x00〜0xFA の全 251 個、欠番なし）。
 * 命令名・オペランド形式は [McvmInstructionSet] から取得する。
 */
object McvmPrimitiveInstructions {
    /** `push_1` （オペランド `#0`） */
    const val PUSH_1 = 0x00
    /** `push_2` （オペランド `#0$2`） */
    const val PUSH_2 = 0x01
    /** `push_4` （オペランド `#0$4`） */
    const val PUSH_4 = 0x02
    /** `long` （オペランド `$0`） */
    const val LONG = 0x03
    /** `string` （オペランド `$0`） */
    const val STRING = 0x04
    /** `pop_l` （オペランド `$0`） */
    const val POP_L = 0x05
    /** `pop_t` （オペランド `$0`） */
    const val POP_T = 0x06
    /** `pop_o` （オペランド `$0`） */
    const val POP_O = 0x07
    /** `pop_ia` （オペランド `$0`） */
    const val POP_IA = 0x08
    /** `pop_la` （オペランド `$0`） */
    const val POP_LA = 0x09
    /** `pop_ta` （オペランド `$0`） */
    const val POP_TA = 0x0A
    /** `pop_oa` （オペランド `$0`） */
    const val POP_OA = 0x0B
    /** `push_l` （オペランド `$0`） */
    const val PUSH_L = 0x0C
    /** `push_t` （オペランド `$0`） */
    const val PUSH_T = 0x0D
    /** `push_o` （オペランド `$0`） */
    const val PUSH_O = 0x0E
    /** `push_ia` （オペランド `$0`） */
    const val PUSH_IA = 0x0F
    /** `push_la` （オペランド `$0`） */
    const val PUSH_LA = 0x10
    /** `push_ta` （オペランド `$0`） */
    const val PUSH_TA = 0x11
    /** `push_oa` （オペランド `$0`） */
    const val PUSH_OA = 0x12
    /** `store` （オペランド `$0`） */
    const val STORE = 0x13
    /** `load` （オペランド `$0`） */
    const val LOAD = 0x14
    /** `z2i` */
    const val Z2I = 0x15
    /** `c2i` */
    const val C2I = 0x16
    /** `b2i` */
    const val B2I = 0x17
    /** `s2i` */
    const val S2I = 0x18
    /** `l2i` */
    const val L2I = 0x19
    /** `i2z` */
    const val I2Z = 0x1A
    /** `i2c` */
    const val I2C = 0x1B
    /** `i2b` */
    const val I2B = 0x1C
    /** `i2s` */
    const val I2S = 0x1D
    /** `i2l` */
    const val I2L = 0x1E
    /** `i2f` */
    const val I2F = 0x1F
    /** `i2d` */
    const val I2D = 0x20
    /** `l2f` */
    const val L2F = 0x21
    /** `l2d` */
    const val L2D = 0x22
    /** `f2i` */
    const val F2I = 0x23
    /** `f2l` */
    const val F2L = 0x24
    /** `f2d` */
    const val F2D = 0x25
    /** `d2i` */
    const val D2I = 0x26
    /** `d2l` */
    const val D2L = 0x27
    /** `d2f` */
    const val D2F = 0x28
    /** `iadd` */
    const val IADD = 0x29
    /** `isub` */
    const val ISUB = 0x2A
    /** `imul` */
    const val IMUL = 0x2B
    /** `idiv` */
    const val IDIV = 0x2C
    /** `ipow` */
    const val IPOW = 0x2D
    /** `imin` */
    const val IMIN = 0x2E
    /** `imax` */
    const val IMAX = 0x2F
    /** `iabs` */
    const val IABS = 0x30
    /** `ineg` */
    const val INEG = 0x31
    /** `icmp` */
    const val ICMP = 0x32
    /** `irem` */
    const val IREM = 0x33
    /** `iand` */
    const val IAND = 0x34
    /** `ior` */
    const val IOR = 0x35
    /** `ixor` */
    const val IXOR = 0x36
    /** `ishl` */
    const val ISHL = 0x37
    /** `ishr` */
    const val ISHR = 0x38
    /** `iinv` */
    const val IINV = 0x39
    /** `ladd` */
    const val LADD = 0x3A
    /** `lsub` */
    const val LSUB = 0x3B
    /** `lmul` */
    const val LMUL = 0x3C
    /** `ldiv` */
    const val LDIV = 0x3D
    /** `lpow` */
    const val LPOW = 0x3E
    /** `lmin` */
    const val LMIN = 0x3F
    /** `lmax` */
    const val LMAX = 0x40
    /** `labs` */
    const val LABS = 0x41
    /** `lneg` */
    const val LNEG = 0x42
    /** `lcmp` */
    const val LCMP = 0x43
    /** `lrem` */
    const val LREM = 0x44
    /** `land` */
    const val LAND = 0x45
    /** `lor` */
    const val LOR = 0x46
    /** `lxor` */
    const val LXOR = 0x47
    /** `lshl` */
    const val LSHL = 0x48
    /** `lshr` */
    const val LSHR = 0x49
    /** `linv` */
    const val LINV = 0x4A
    /** `fadd` */
    const val FADD = 0x4B
    /** `fsub` */
    const val FSUB = 0x4C
    /** `fmul` */
    const val FMUL = 0x4D
    /** `fdiv` */
    const val FDIV = 0x4E
    /** `fpow` */
    const val FPOW = 0x4F
    /** `fmin` */
    const val FMIN = 0x50
    /** `fmax` */
    const val FMAX = 0x51
    /** `fabs` */
    const val FABS = 0x52
    /** `fneg` */
    const val FNEG = 0x53
    /** `fcmp` */
    const val FCMP = 0x54
    /** `fisnan` */
    const val FISNAN = 0x55
    /** `fispinf` */
    const val FISPINF = 0x56
    /** `fisninf` */
    const val FISNINF = 0x57
    /** `dadd` */
    const val DADD = 0x58
    /** `dsub` */
    const val DSUB = 0x59
    /** `dmul` */
    const val DMUL = 0x5A
    /** `ddiv` */
    const val DDIV = 0x5B
    /** `dpow` */
    const val DPOW = 0x5C
    /** `dmin` */
    const val DMIN = 0x5D
    /** `dmax` */
    const val DMAX = 0x5E
    /** `dabs` */
    const val DABS = 0x5F
    /** `dneg` */
    const val DNEG = 0x60
    /** `dcmp` */
    const val DCMP = 0x61
    /** `disnan` */
    const val DISNAN = 0x62
    /** `dispinf` */
    const val DISPINF = 0x63
    /** `disninf` */
    const val DISNINF = 0x64
    /** `fg` */
    const val FG = 0x65
    /** `fge` */
    const val FGE = 0x66
    /** `fe` */
    const val FE = 0x67
    /** `fne` */
    const val FNE = 0x68
    /** `fl` */
    const val FL = 0x69
    /** `fle` */
    const val FLE = 0x6A
    /** `setf` */
    const val SETF = 0x6B
    /** `jmp` （オペランド `$0`） */
    const val JMP = 0x6C
    /** `jif` （オペランド `$0`） */
    const val JIF = 0x6D
    /** `jel` （オペランド `$0`） */
    const val JEL = 0x6E
    /** `anew_z` */
    const val ANEW_Z = 0x6F
    /** `aget_z` */
    const val AGET_Z = 0x70
    /** `aset_z` */
    const val ASET_Z = 0x71
    /** `asize_z` */
    const val ASIZE_Z = 0x72
    /** `anew_c` */
    const val ANEW_C = 0x73
    /** `aget_c` */
    const val AGET_C = 0x74
    /** `aset_c` */
    const val ASET_C = 0x75
    /** `asize_c` */
    const val ASIZE_C = 0x76
    /** `anew_b` */
    const val ANEW_B = 0x77
    /** `aget_b` */
    const val AGET_B = 0x78
    /** `aset_b` */
    const val ASET_B = 0x79
    /** `asize_b` */
    const val ASIZE_B = 0x7A
    /** `anew_s` */
    const val ANEW_S = 0x7B
    /** `aget_s` */
    const val AGET_S = 0x7C
    /** `aset_s` */
    const val ASET_S = 0x7D
    /** `asize_s` */
    const val ASIZE_S = 0x7E
    /** `anew_i` */
    const val ANEW_I = 0x7F
    /** `aget_i` */
    const val AGET_I = 0x80
    /** `aset_i` */
    const val ASET_I = 0x81
    /** `asize_i` */
    const val ASIZE_I = 0x82
    /** `anew_l` */
    const val ANEW_L = 0x83
    /** `aget_l` */
    const val AGET_L = 0x84
    /** `aset_l` */
    const val ASET_L = 0x85
    /** `asize_l` */
    const val ASIZE_L = 0x86
    /** `anew_t` */
    const val ANEW_T = 0x87
    /** `aget_t` */
    const val AGET_T = 0x88
    /** `aset_t` */
    const val ASET_T = 0x89
    /** `asize_t` */
    const val ASIZE_T = 0x8A
    /** `anew_o` */
    const val ANEW_O = 0x8B
    /** `aget_o` */
    const val AGET_O = 0x8C
    /** `aset_o` */
    const val ASET_O = 0x8D
    /** `asize_o` */
    const val ASIZE_O = 0x8E
    /** `dup_i` */
    const val DUP_I = 0x8F
    /** `dup_l` */
    const val DUP_L = 0x90
    /** `dup_t` */
    const val DUP_T = 0x91
    /** `dup_o` */
    const val DUP_O = 0x92
    /** `dup_ia` */
    const val DUP_IA = 0x93
    /** `dup_la` */
    const val DUP_LA = 0x94
    /** `dup_ta` */
    const val DUP_TA = 0x95
    /** `dup_oa` */
    const val DUP_OA = 0x96
    /** `drop_i` */
    const val DROP_I = 0x97
    /** `drop_l` */
    const val DROP_L = 0x98
    /** `drop_t` */
    const val DROP_T = 0x99
    /** `drop_o` */
    const val DROP_O = 0x9A
    /** `drop_ia` */
    const val DROP_IA = 0x9B
    /** `drop_la` */
    const val DROP_LA = 0x9C
    /** `drop_ta` */
    const val DROP_TA = 0x9D
    /** `drop_oa` */
    const val DROP_OA = 0x9E
    /** `init` （オペランド `$0 $1`） */
    const val INIT = 0x9F
    /** `oget_i` （オペランド `$0`） */
    const val OGET_I = 0xA0
    /** `oget_l` （オペランド `$0`） */
    const val OGET_L = 0xA1
    /** `oget_t` （オペランド `$0`） */
    const val OGET_T = 0xA2
    /** `oget_o` （オペランド `$0`） */
    const val OGET_O = 0xA3
    /** `oget_ia` （オペランド `$0`） */
    const val OGET_IA = 0xA4
    /** `oget_la` （オペランド `$0`） */
    const val OGET_LA = 0xA5
    /** `oget_ta` （オペランド `$0`） */
    const val OGET_TA = 0xA6
    /** `oget_oa` （オペランド `$0`） */
    const val OGET_OA = 0xA7
    /** `oset_i` （オペランド `$0`） */
    const val OSET_I = 0xA8
    /** `oset_l` （オペランド `$0`） */
    const val OSET_L = 0xA9
    /** `oset_t` （オペランド `$0`） */
    const val OSET_T = 0xAA
    /** `oset_o` （オペランド `$0`） */
    const val OSET_O = 0xAB
    /** `oset_ia` （オペランド `$0`） */
    const val OSET_IA = 0xAC
    /** `oset_la` （オペランド `$0`） */
    const val OSET_LA = 0xAD
    /** `oset_ta` （オペランド `$0`） */
    const val OSET_TA = 0xAE
    /** `oset_oa` （オペランド `$0`） */
    const val OSET_OA = 0xAF
    /** `method` （オペランド `$0`） */
    const val METHOD = 0xB0
    /** `isnull` */
    const val ISNULL = 0xB1
    /** `isinst` （オペランド `$0`） */
    const val ISINST = 0xB2
    /** `checkchild` （オペランド `$0`） */
    const val CHECKCHILD = 0xB3
    /** `fun` （オペランド `$0 $1`） */
    const val FUN = 0xB4
    /** `mget_i` （オペランド `$0 $1`） */
    const val MGET_I = 0xB5
    /** `mget_l` （オペランド `$0 $1`） */
    const val MGET_L = 0xB6
    /** `mget_t` （オペランド `$0 $1`） */
    const val MGET_T = 0xB7
    /** `mget_o` （オペランド `$0 $1`） */
    const val MGET_O = 0xB8
    /** `mget_ia` （オペランド `$0 $1`） */
    const val MGET_IA = 0xB9
    /** `mget_la` （オペランド `$0 $1`） */
    const val MGET_LA = 0xBA
    /** `mget_ta` （オペランド `$0 $1`） */
    const val MGET_TA = 0xBB
    /** `mget_oa` （オペランド `$0 $1`） */
    const val MGET_OA = 0xBC
    /** `mset_i` （オペランド `$0 $1`） */
    const val MSET_I = 0xBD
    /** `mset_l` （オペランド `$0 $1`） */
    const val MSET_L = 0xBE
    /** `mset_t` （オペランド `$0 $1`） */
    const val MSET_T = 0xBF
    /** `mset_o` （オペランド `$0 $1`） */
    const val MSET_O = 0xC0
    /** `mset_ia` （オペランド `$0 $1`） */
    const val MSET_IA = 0xC1
    /** `mset_la` （オペランド `$0 $1`） */
    const val MSET_LA = 0xC2
    /** `mset_ta` （オペランド `$0 $1`） */
    const val MSET_TA = 0xC3
    /** `mset_oa` （オペランド `$0 $1`） */
    const val MSET_OA = 0xC4
    /** `tadd` */
    const val TADD = 0xC5
    /** `c2t` */
    const val C2T = 0xC6
    /** `i2t` */
    const val I2T = 0xC7
    /** `l2t` */
    const val L2T = 0xC8
    /** `f2t` */
    const val F2T = 0xC9
    /** `d2t` */
    const val D2T = 0xCA
    /** `getc` */
    const val GETC = 0xCB
    /** `substr` */
    const val SUBSTR = 0xCC
    /** `strlen` */
    const val STRLEN = 0xCD
    /** `str2array` */
    const val STR2ARRAY = 0xCE
    /** `array2str` */
    const val ARRAY2STR = 0xCF
    /** `tcmp` */
    const val TCMP = 0xD0
    /** `throw` */
    const val THROW = 0xD1
    /** `run` */
    const val RUN = 0xD2
    /** `eval` */
    const val EVAL = 0xD3
    /** `rund` （オペランド `$0`） */
    const val RUND = 0xD4
    /** `evald` （オペランド `$0`） */
    const val EVALD = 0xD5
    /** `runall` （オペランド `$0`） */
    const val RUNALL = 0xD6
    /** `str_ex` （オペランド `#0$4`） */
    const val STR_EX = 0xD7
    /** `long_ex` （オペランド `#0$4`） */
    const val LONG_EX = 0xD8
    /** `null_t` */
    const val NULL_T = 0xD9
    /** `null_o` */
    const val NULL_O = 0xDA
    /** `null_ia` */
    const val NULL_IA = 0xDB
    /** `null_la` */
    const val NULL_LA = 0xDC
    /** `null_ta` */
    const val NULL_TA = 0xDD
    /** `null_oa` */
    const val NULL_OA = 0xDE
    /** `ret` */
    const val RET = 0xDF
    /** `oeq` */
    const val OEQ = 0xE0
    /** `try` （オペランド `$0`） */
    const val TRY = 0xE1
    /** `tryend` （オペランド `$0`） */
    const val TRYEND = 0xE2
    /** `isnull_t` */
    const val ISNULL_T = 0xE3
    /** `isnull_ia` */
    const val ISNULL_IA = 0xE4
    /** `isnull_la` */
    const val ISNULL_LA = 0xE5
    /** `isnull_ta` */
    const val ISNULL_TA = 0xE6
    /** `isnull_oa` */
    const val ISNULL_OA = 0xE7
    /** `jeq` （オペランド `#0 $1`） */
    const val JEQ = 0xE8
    /** `jne` （オペランド `#0 $1`） */
    const val JNE = 0xE9
    /** `jlt` （オペランド `#0 $1`） */
    const val JLT = 0xEA
    /** `jge` （オペランド `#0 $1`） */
    const val JGE = 0xEB
    /** `jgt` （オペランド `#0 $1`） */
    const val JGT = 0xEC
    /** `jle` （オペランド `#0 $1`） */
    const val JLE = 0xED
    /** `inc` （オペランド `#0 $1`） */
    const val INC = 0xEE
    /** `dec` （オペランド `#0 $1`） */
    const val DEC = 0xEF
    /** `fpowi` */
    const val FPOWI = 0xF0
    /** `dpowi` */
    const val DPOWI = 0xF1
    /** `src_with` */
    const val SRC_WITH = 0xF2
    /** `src_withd` （オペランド `$0`） */
    const val SRC_WITHD = 0xF3
    /** `src_next` （オペランド `$0`） */
    const val SRC_NEXT = 0xF4
    /** `src_pop` */
    const val SRC_POP = 0xF5
    /** `srun` */
    const val SRUN = 0xF6
    /** `seval` */
    const val SEVAL = 0xF7
    /** `srund` （オペランド `$0`） */
    const val SRUND = 0xF8
    /** `sevald` （オペランド `$0`） */
    const val SEVALD = 0xF9
    /** `srunall` （オペランド `$0`） */
    const val SRUNALL = 0xFA

    /** 定義済み opcode の数（251）。定義済み opcode は `0 until COUNT` の範囲を隙間なく占める。 */
    const val COUNT = 0xFB
}
