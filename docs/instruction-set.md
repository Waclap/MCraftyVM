# 命令セット

MCrafty VM の全 251 命令（opcode 0x00〜0xFA）のリファレンスです。Kotlin では `McvmPrimitiveInstructions` の定数（命令名を大文字にしたもの。`push_1` → `PUSH_1`）で書けます。

## 表記

### オペランド

| 表記   | 意味                                           | 書き込む API   |
|--------|------------------------------------------------|----------------|
| `$n`   | n 番目の可変長インデックス（下記）             | `appendIndex`  |
| `#n`   | n 番目の 1 バイト定数（0〜255）                | `append`       |
| `#n$2` | 2 バイトの定数（ビッグエンディアン、0〜65535） | `appendConst2` |
| `#n$4` | 4 バイトの定数（ビッグエンディアン、符号付き） | `appendConst4` |

オペランドは表の左から順に読みます。`$0 $1` なら可変長インデックスを 2 つ続けて書きます。負の整数を書けるのは 4 バイトの定数だけです。

**可変長インデックス**は、最初の 1 バイトの最上位ビットが 0 ならその値（0〜0x7F）、1 ならそのビットを 0 にして次の 1 バイトと合わせた 2 バイトのビッグエンディアンの値（0〜0x7FFF）です。

### 動作

| 表記                                  | 意味                                                                                                                                                                                      |
|---------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `pop_i()` / `push_i(v)` / `peek_i()`  | Int スタックから取り出す / 積む / 取り出さずに読む。`_l`（Long）、`_t`（String）、`_o`（Object）、`_ia`（IntArray）、`_la`（LongArray）、`_ta`（StringArray）、`_oa`（ObjectArray）も同様 |
| `Var[n]`                              | 変数リストの n 番                                                                                                                                                                         |
| `lH[n]` など                          | Long ホルダーの n 番。`tH`（String）、`oH`（Object）、`iaH`、`laH`、`taH`、`oaH` も同様                                                                                                   |
| `sP[n]` / `cP[n]` / `tP[n]` / `lP[n]` | シグネチャ / クラス / 文字列 / Long のプールの n 番                                                                                                                                       |
| `Anchor[n]`                           | n 番のアンカーの位置                                                                                                                                                                      |
| `vm.f`                                | `setf` / `jif` / `jel` が使うフラグ                                                                                                                                                       |

2 つの値を取る命令では、上にある値（後に積んだ値）が `a`、その下が `b` です。`isub` は `b - a` を積みます。

プールやアンカーの番号が範囲外のとき、未定義の opcode を実行したとき、関数の末尾を越えて実行したときは `InvalidCodeException`、スタックが溢れたときは `StackOverflowException` になります。

## 目次

- [定数](#定数)
- [変数とホルダー](#変数とホルダー)
- [型の変換](#型の変換)
- [Int の演算](#int-の演算)
- [Long の演算](#long-の演算)
- [Float の演算](#float-の演算)
- [Double の演算](#double-の演算)
- [比較と分岐](#比較と分岐)
- [配列](#配列)
- [スタック操作](#スタック操作)
- [オブジェクトとクラス](#オブジェクトとクラス)
- [文字列](#文字列)
- [コマンド](#コマンド)
- [source の反復](#source-の反復)
- [例外と制御](#例外と制御)
- [補足](#補足)

## 定数

値をスタックに積む命令です。

| opcode | 命令      | オペランド | 動作                |
|--------|-----------|------------|---------------------|
| 0x00   | `push_1`  | `#0`       | `push_i(#0);`       |
| 0x01   | `push_2`  | `#0$2`     | `push_i(#0$2);`     |
| 0x02   | `push_4`  | `#0$4`     | `push_i(#0$4);`     |
| 0x03   | `long`    | `$0`       | `push_l(lP[$0]);`   |
| 0x04   | `string`  | `$0`       | `push_t(tP[$0]);`   |
| 0xD7   | `str_ex`  | `#0$4`     | `push_t(tP[#0$4]);` |
| 0xD8   | `long_ex` | `#0$4`     | `push_l(lP[#0$4]);` |
| 0xD9   | `null_t`  |            | `push_t(null);`     |
| 0xDA   | `null_o`  |            | `push_o(null);`     |
| 0xDB   | `null_ia` |            | `push_ia(null);`    |
| 0xDC   | `null_la` |            | `push_la(null);`    |
| 0xDD   | `null_ta` |            | `push_ta(null);`    |
| 0xDE   | `null_oa` |            | `push_oa(null);`    |

## 変数とホルダー

変数リストとホルダーを読み書きする命令です。`pop_*` はホルダーに置いた番号を Int スタックに積み、`push_*` は変数に入っている番号のホルダーを読みます（[基本の考え方](concepts.md#変数リストとホルダー)）。

| opcode | 命令      | オペランド | 動作                            |
|--------|-----------|------------|---------------------------------|
| 0x05   | `pop_l`   | `$0`       | `lH[$0]=pop_l(); push_i($0);`   |
| 0x06   | `pop_t`   | `$0`       | `tH[$0]=pop_t(); push_i($0);`   |
| 0x07   | `pop_o`   | `$0`       | `oH[$0]=pop_o(); push_i($0);`   |
| 0x08   | `pop_ia`  | `$0`       | `iaH[$0]=pop_ia(); push_i($0);` |
| 0x09   | `pop_la`  | `$0`       | `laH[$0]=pop_la(); push_i($0);` |
| 0x0A   | `pop_ta`  | `$0`       | `taH[$0]=pop_ta(); push_i($0);` |
| 0x0B   | `pop_oa`  | `$0`       | `oaH[$0]=pop_oa(); push_i($0);` |
| 0x0C   | `push_l`  | `$0`       | `push_l(lH[Var[$0]]);`          |
| 0x0D   | `push_t`  | `$0`       | `push_t(tH[Var[$0]]);`          |
| 0x0E   | `push_o`  | `$0`       | `push_o(oH[Var[$0]]);`          |
| 0x0F   | `push_ia` | `$0`       | `push_ia(iaH[Var[$0]]);`        |
| 0x10   | `push_la` | `$0`       | `push_la(laH[Var[$0]]);`        |
| 0x11   | `push_ta` | `$0`       | `push_ta(taH[Var[$0]]);`        |
| 0x12   | `push_oa` | `$0`       | `push_oa(oaH[Var[$0]]);`        |
| 0x13   | `store`   | `$0`       | `Var[$0]=pop_i();`              |
| 0x14   | `load`    | `$0`       | `push_i(Var[$0]);`              |
| 0xEE   | `inc`     | `#0 $1`    | `var_T[$1] = var_T[$1] + 1;`    |
| 0xEF   | `dec`     | `#0 $1`    | `var_T[$1] = var_T[$1] - 1;`    |

## 型の変換

| opcode | 命令  | オペランド | 動作                                                   |
|--------|-------|------------|--------------------------------------------------------|
| 0x15   | `z2i` |            | 何もしない（Int スタックの値をそのまま使う）           |
| 0x16   | `c2i` |            | 何もしない                                             |
| 0x17   | `b2i` |            | 何もしない                                             |
| 0x18   | `s2i` |            | 何もしない                                             |
| 0x19   | `l2i` |            | `push_i(pop_l().toInt());`                             |
| 0x1A   | `i2z` |            | `push_i(pop_i() and 1);`                               |
| 0x1B   | `i2c` |            | `push_i(pop_i() and 0xFFFF);`                          |
| 0x1C   | `i2b` |            | `push_i(pop_i().toByte().toInt());`                    |
| 0x1D   | `i2s` |            | `push_i(pop_i().toShort().toInt());`                   |
| 0x1E   | `i2l` |            | `push_l(pop_i().toLong());`                            |
| 0x1F   | `i2f` |            | `push_i(pop_i().toFloat().toBits());`                  |
| 0x20   | `i2d` |            | `push_l(pop_i().toDouble().toBits());`                 |
| 0x21   | `l2f` |            | `push_i(pop_l().toFloat().toBits());`                  |
| 0x22   | `l2d` |            | `push_l(pop_l().toDouble().toBits());`                 |
| 0x23   | `f2i` |            | `push_i(Float.fromBits(pop_i()).toInt());`             |
| 0x24   | `f2l` |            | `push_l(Float.fromBits(pop_i()).toLong());`            |
| 0x25   | `f2d` |            | `push_l(Float.fromBits(pop_i()).toDouble().toBits());` |
| 0x26   | `d2i` |            | `push_i(Double.fromBits(pop_l()).toInt());`            |
| 0x27   | `d2l` |            | `push_l(Double.fromBits(pop_l()).toLong());`           |
| 0x28   | `d2f` |            | `push_i(Double.fromBits(pop_l()).toFloat().toBits());` |

## Int の演算

`idiv`・`irem` は、除数が 0 なら `ArithmeticException` を投げます。`ipow` は、底が 0 で指数が負なら `ArithmeticException` を投げ、それ以外の負の指数では 1・-1 以外の底の結果を 0 とします。桁あふれは循環します。

| opcode | 命令   | オペランド | 動作                                                        |
|--------|--------|------------|-------------------------------------------------------------|
| 0x29   | `iadd` |            | `a = pop_i(); b = pop_i(); push_i(b + a);`                  |
| 0x2A   | `isub` |            | `a = pop_i(); b = pop_i(); push_i(b - a);`                  |
| 0x2B   | `imul` |            | `a = pop_i(); b = pop_i(); push_i(b * a);`                  |
| 0x2C   | `idiv` |            | `a = pop_i(); b = pop_i(); push_i(b / a);`                  |
| 0x2D   | `ipow` |            | `a = pop_i(); b = pop_i(); push_i(pow(b, a));`（b の a 乗） |
| 0x2E   | `imin` |            | `a = pop_i(); b = pop_i(); push_i(min(b, a));`              |
| 0x2F   | `imax` |            | `a = pop_i(); b = pop_i(); push_i(max(b, a));`              |
| 0x30   | `iabs` |            | `a = pop_i(); push_i(a.absoluteValue);`                     |
| 0x31   | `ineg` |            | `a = pop_i(); push_i(-a);`                                  |
| 0x32   | `icmp` |            | `a = pop_i(); b = pop_i(); push_i(b.compareTo(a));`         |
| 0x33   | `irem` |            | `a = pop_i(); b = pop_i(); push_i(b % a);`                  |
| 0x34   | `iand` |            | `a = pop_i(); b = pop_i(); push_i(b and a);`                |
| 0x35   | `ior`  |            | `a = pop_i(); b = pop_i(); push_i(b or a);`                 |
| 0x36   | `ixor` |            | `a = pop_i(); b = pop_i(); push_i(b xor a);`                |
| 0x37   | `ishl` |            | `a = pop_i(); b = pop_i(); push_i(b shl a);`                |
| 0x38   | `ishr` |            | `a = pop_i(); b = pop_i(); push_i(b shr a);`                |
| 0x39   | `iinv` |            | `a = pop_i(); push_i(a.inv());`                             |

## Long の演算

Int の演算と同じ規則です。`lshl`・`lshr` のシフト量は Int スタックから取ります。

| opcode | 命令   | オペランド  | 動作                                                        |
|--------|--------|-------------|-------------------------------------------------------------|
| 0x3A   | `ladd` |             | `a = pop_l(); b = pop_l(); push_l(b + a);`                  |
| 0x3B   | `lsub` |             | `a = pop_l(); b = pop_l(); push_l(b - a);`                  |
| 0x3C   | `lmul` |             | `a = pop_l(); b = pop_l(); push_l(b * a);`                  |
| 0x3D   | `ldiv` |             | `a = pop_l(); b = pop_l(); push_l(b / a);`                  |
| 0x3E   | `lpow` |             | `a = pop_l(); b = pop_l(); push_l(pow(b, a));`（b の a 乗） |
| 0x3F   | `lmin` |             | `a = pop_l(); b = pop_l(); push_l(min(b, a));`              |
| 0x40   | `lmax` |             | `a = pop_l(); b = pop_l(); push_l(max(b, a));`              |
| 0x41   | `labs` |             | `a = pop_l(); push_l(a.absoluteValue);`                     |
| 0x42   | `lneg` |             | `a = pop_l(); push_l(-a);`                                  |
| 0x43   | `lcmp` |             | `a = pop_l(); b = pop_l(); push_i(b.compareTo(a));`         |
| 0x44   | `lrem` |             | `a = pop_l(); b = pop_l(); push_l(b % a);`                  |
| 0x45   | `land` |             | `a = pop_l(); b = pop_l(); push_l(b and a);`                |
| 0x46   | `lor`  |             | `a = pop_l(); b = pop_l(); push_l(b or a);`                 |
| 0x47   | `lxor` |             | `a = pop_l(); b = pop_l(); push_l(b xor a);`                |
| 0x48   | `lshl` |             | `a = pop_i(); b = pop_l(); push_l(b shl a);`                |
| 0x49   | `lshr` |             | `a = pop_i(); b = pop_l(); push_l(b shr a);`                |
| 0x4A   | `linv` |             | `a = pop_l(); push_l(a.inv());`                             |

## Float の演算

Float は Int スタック上のビット列として扱います。`fcmp` は、どちらかが NaN なら `UNORDERED`（`Int.MIN_VALUE`）を積みます。`fpowi` は整数の指数 `a` を底 `b` の上に積んで使います。`ipow` と同じ繰り返し二乗法で `b` の `|a|` 乗を Float の乗算だけで計算し、`a` が負ならその逆数（`1 / b^|a|`）を積みます。`a` が 0 なら `b` にかかわらず 1 で、例外は投げません（0 の負の乗は ±無限大）。途中の値も Float なので、`Math.pow`（`fpow`）とは丸め誤差や桁あふれで結果が異なることがあります（例: `fpowi(1e20, -2)` は 1e20 の 2 乗が無限大になるので 0）。

| opcode | 命令      | オペランド | 動作                                                                                    |
|--------|-----------|------------|-----------------------------------------------------------------------------------------|
| 0x4B   | `fadd`    |            | `a = Float.fromBits(pop_i()); b = Float.fromBits(pop_i()); push_i((b + a).toBits());`   |
| 0x4C   | `fsub`    |            | `a = Float.fromBits(pop_i()); b = Float.fromBits(pop_i()); push_i((b - a).toBits());`   |
| 0x4D   | `fmul`    |            | `a = Float.fromBits(pop_i()); b = Float.fromBits(pop_i()); push_i((b * a).toBits());`   |
| 0x4E   | `fdiv`    |            | `a = Float.fromBits(pop_i()); b = Float.fromBits(pop_i()); push_i((b / a).toBits());`   |
| 0x4F   | `fpow`    |            | `a = Float.fromBits(pop_i()); b = Float.fromBits(pop_i()); push_i((b pow a).toBits());` |
| 0x50   | `fmin`    |            | `a = Float.fromBits(pop_i()); b = Float.fromBits(pop_i()); push_i(min(b, a).toBits());` |
| 0x51   | `fmax`    |            | `a = Float.fromBits(pop_i()); b = Float.fromBits(pop_i()); push_i(max(b, a).toBits());` |
| 0x52   | `fabs`    |            | `a = Float.fromBits(pop_i()); push_i(a.absoluteValue.toBits());`                        |
| 0x53   | `fneg`    |            | `a = Float.fromBits(pop_i()); push_i((-a).toBits());`                                   |
| 0x54   | `fcmp`    |            | `a = Float.fromBits(pop_i()); b = Float.fromBits(pop_i()); push_i(floatcmp(b, a));`     |
| 0x55   | `fisnan`  |            | `a = Float.fromBits(pop_i()); push_i(if (a.isNan()) 1 else 0);`                         |
| 0x56   | `fispinf` |            | `a = Float.fromBits(pop_i()); push_i(if (a == Float.POSITIVE_INFINITY) 1 else 0);`      |
| 0x57   | `fisninf` |            | `a = Float.fromBits(pop_i()); push_i(if (a == Float.NEGATIVE_INFINITY) 1 else 0);`      |
| 0xF0   | `fpowi`   |            | `a = pop_i(); b = Float.fromBits(pop_i()); push_i(powi(b, a).toBits());`（b の a 乗）    |

## Double の演算

Double は Long スタック上のビット列として扱います。`dcmp` は、どちらかが NaN なら `UNORDERED`（`Int.MIN_VALUE`）を積みます。`dpowi` は整数の指数 `a` を Int スタックから取り出し、`fpowi` と同じ繰り返し二乗法を Double の乗算だけで行います。`a` が 0 なら `b` にかかわらず 1 で、例外は投げません。

| opcode | 命令      | オペランド | 動作                                                                                      |
|--------|-----------|------------|-------------------------------------------------------------------------------------------|
| 0x58   | `dadd`    |            | `a = Double.fromBits(pop_l()); b = Double.fromBits(pop_l()); push_l((b + a).toBits());`   |
| 0x59   | `dsub`    |            | `a = Double.fromBits(pop_l()); b = Double.fromBits(pop_l()); push_l((b - a).toBits());`   |
| 0x5A   | `dmul`    |            | `a = Double.fromBits(pop_l()); b = Double.fromBits(pop_l()); push_l((b * a).toBits());`   |
| 0x5B   | `ddiv`    |            | `a = Double.fromBits(pop_l()); b = Double.fromBits(pop_l()); push_l((b / a).toBits());`   |
| 0x5C   | `dpow`    |            | `a = Double.fromBits(pop_l()); b = Double.fromBits(pop_l()); push_l((b pow a).toBits());` |
| 0x5D   | `dmin`    |            | `a = Double.fromBits(pop_l()); b = Double.fromBits(pop_l()); push_l(min(b, a).toBits());` |
| 0x5E   | `dmax`    |            | `a = Double.fromBits(pop_l()); b = Double.fromBits(pop_l()); push_l(max(b, a).toBits());` |
| 0x5F   | `dabs`    |            | `a = Double.fromBits(pop_l()); push_l(a.absoluteValue.toBits());`                         |
| 0x60   | `dneg`    |            | `a = Double.fromBits(pop_l()); push_l((-a).toBits());`                                    |
| 0x61   | `dcmp`    |            | `a = Double.fromBits(pop_l()); b = Double.fromBits(pop_l()); push_i(doublecmp(b, a));`    |
| 0x62   | `disnan`  |            | `a = Double.fromBits(pop_l()); push_i(if (a.isNan()) 1 else 0);`                          |
| 0x63   | `dispinf` |            | `a = Double.fromBits(pop_l()); push_i(if (a == Double.POSITIVE_INFINITY) 1 else 0);`      |
| 0x64   | `disninf` |            | `a = Double.fromBits(pop_l()); push_i(if (a == Double.NEGATIVE_INFINITY) 1 else 0);`      |
| 0xF1   | `dpowi`   |            | `a = pop_i(); b = Double.fromBits(pop_l()); push_l(powi(b, a).toBits());`（b の a 乗）     |

## 比較と分岐

`fg`〜`fle` は、`icmp`・`fcmp` などの比較結果を 0 / 1 に変えます。`setf` でフラグを立て、`jif` / `jel` で分岐します。`jeq`〜`jle` は、比較と分岐を 1 命令で行います（下記参照）。

| opcode | 命令   | オペランド | 動作                                                                        |
|--------|--------|------------|-----------------------------------------------------------------------------|
| 0x65   | `fg`   |            | `a = pop_i(); push_i(if (if (a == UNORDERED) false else a > 0) 1 else 0);`  |
| 0x66   | `fge`  |            | `a = pop_i(); push_i(if (if (a == UNORDERED) false else a >= 0) 1 else 0);` |
| 0x67   | `fe`   |            | `a = pop_i(); push_i(if (if (a == UNORDERED) false else a == 0) 1 else 0);` |
| 0x68   | `fne`  |            | `a = pop_i(); push_i(if (if (a == UNORDERED) true else a != 0) 1 else 0);`  |
| 0x69   | `fl`   |            | `a = pop_i(); push_i(if (if (a == UNORDERED) false else a < 0) 1 else 0);`  |
| 0x6A   | `fle`  |            | `a = pop_i(); push_i(if (if (a == UNORDERED) false else a <= 0) 1 else 0);` |
| 0x6B   | `setf` |            | `a = pop_i(); vm.f = a != 0;`                                               |
| 0x6C   | `jmp`  | `$0`       | `frame.pc = Anchor[$0];`                                                    |
| 0x6D   | `jif`  | `$0`       | `if (vm.f) frame.pc = Anchor[$0];`                                          |
| 0x6E   | `jel`  | `$0`       | `if (!vm.f) frame.pc = Anchor[$0];`                                         |
| 0xE8   | `jeq`  | `#0 $1`    | `a = pop_T(); b = pop_T(); if (b == a) frame.pc = Anchor[$1];`              |
| 0xE9   | `jne`  | `#0 $1`    | `a = pop_T(); b = pop_T(); if (b != a) frame.pc = Anchor[$1];`              |
| 0xEA   | `jlt`  | `#0 $1`    | `a = pop_T(); b = pop_T(); if (b < a) frame.pc = Anchor[$1];`               |
| 0xEB   | `jge`  | `#0 $1`    | `a = pop_T(); b = pop_T(); if (b >= a) frame.pc = Anchor[$1];`              |
| 0xEC   | `jgt`  | `#0 $1`    | `a = pop_T(); b = pop_T(); if (b > a) frame.pc = Anchor[$1];`               |
| 0xED   | `jle`  | `#0 $1`    | `a = pop_T(); b = pop_T(); if (b <= a) frame.pc = Anchor[$1];`              |

## 配列

範囲外の添字は `IndexOutOfBoundsException`、負の大きさは `NegativeArraySizeException`、null の配列は `NullPointerException` になります。

| opcode | 命令      | オペランド | 動作                                                                                       |
|--------|-----------|------------|--------------------------------------------------------------------------------------------|
| 0x6F   | `anew_z`  |            | `size = pop_i(); push_ia(createBoolArray(size));`                                          |
| 0x70   | `aget_z`  |            | `index = pop_i(); array = pop_ia(); push_i(getBoolArray(array, index));`                   |
| 0x71   | `aset_z`  |            | `index = pop_i(); array = pop_ia(); value = pop_i(); setBoolArray(array, index, value);`   |
| 0x72   | `asize_z` |            | `array = pop_ia(); push_i(sizeBoolArray(array));`                                          |
| 0x73   | `anew_c`  |            | `size = pop_i(); push_ia(createCharArray(size));`                                          |
| 0x74   | `aget_c`  |            | `index = pop_i(); array = pop_ia(); push_i(getCharArray(array, index));`                   |
| 0x75   | `aset_c`  |            | `index = pop_i(); array = pop_ia(); value = pop_i(); setCharArray(array, index, value);`   |
| 0x76   | `asize_c` |            | `array = pop_ia(); push_i(sizeCharArray(array));`                                          |
| 0x77   | `anew_b`  |            | `size = pop_i(); push_ia(createByteArray(size));`                                          |
| 0x78   | `aget_b`  |            | `index = pop_i(); array = pop_ia(); push_i(getByteArray(array, index));`                   |
| 0x79   | `aset_b`  |            | `index = pop_i(); array = pop_ia(); value = pop_i(); setByteArray(array, index, value);`   |
| 0x7A   | `asize_b` |            | `array = pop_ia(); push_i(sizeByteArray(array));`                                          |
| 0x7B   | `anew_s`  |            | `size = pop_i(); push_ia(createShortArray(size));`                                         |
| 0x7C   | `aget_s`  |            | `index = pop_i(); array = pop_ia(); push_i(getShortArray(array, index));`                  |
| 0x7D   | `aset_s`  |            | `index = pop_i(); array = pop_ia(); value = pop_i(); setShortArray(array, index, value);`  |
| 0x7E   | `asize_s` |            | `array = pop_ia(); push_i(sizeShortArray(array));`                                         |
| 0x7F   | `anew_i`  |            | `size = pop_i(); push_ia(createIntArray(size));`                                           |
| 0x80   | `aget_i`  |            | `index = pop_i(); array = pop_ia(); push_i(getIntArray(array, index));`                    |
| 0x81   | `aset_i`  |            | `index = pop_i(); array = pop_ia(); value = pop_i(); setIntArray(array, index, value);`    |
| 0x82   | `asize_i` |            | `array = pop_ia(); push_i(sizeIntArray(array));`                                           |
| 0x83   | `anew_l`  |            | `size = pop_i(); push_la(createLongArray(size));`                                          |
| 0x84   | `aget_l`  |            | `index = pop_i(); array = pop_la(); push_l(getLongArray(array, index));`                   |
| 0x85   | `aset_l`  |            | `index = pop_i(); array = pop_la(); value = pop_l(); setLongArray(array, index, value);`   |
| 0x86   | `asize_l` |            | `array = pop_la(); push_i(sizeLongArray(array));`                                          |
| 0x87   | `anew_t`  |            | `size = pop_i(); push_ta(createStringArray(size));`                                        |
| 0x88   | `aget_t`  |            | `index = pop_i(); array = pop_ta(); push_t(getStringArray(array, index));`                 |
| 0x89   | `aset_t`  |            | `index = pop_i(); array = pop_ta(); value = pop_t(); setStringArray(array, index, value);` |
| 0x8A   | `asize_t` |            | `array = pop_ta(); push_i(sizeStringArray(array));`                                        |
| 0x8B   | `anew_o`  |            | `size = pop_i(); push_oa(createObjectArray(size));`                                        |
| 0x8C   | `aget_o`  |            | `index = pop_i(); array = pop_oa(); push_o(getObjectArray(array, index));`                 |
| 0x8D   | `aset_o`  |            | `index = pop_i(); array = pop_oa(); value = pop_o(); setObjectArray(array, index, value);` |
| 0x8E   | `asize_o` |            | `array = pop_oa(); push_i(sizeObjectArray(array));`                                        |

## スタック操作

| opcode | 命令      | オペランド | 動作                  |
|--------|-----------|------------|-----------------------|
| 0x8F   | `dup_i`   |            | `push_i(peek_i());`   |
| 0x90   | `dup_l`   |            | `push_l(peek_l());`   |
| 0x91   | `dup_t`   |            | `push_t(peek_t());`   |
| 0x92   | `dup_o`   |            | `push_o(peek_o());`   |
| 0x93   | `dup_ia`  |            | `push_ia(peek_ia());` |
| 0x94   | `dup_la`  |            | `push_la(peek_la());` |
| 0x95   | `dup_ta`  |            | `push_ta(peek_ta());` |
| 0x96   | `dup_oa`  |            | `push_oa(peek_oa());` |
| 0x97   | `drop_i`  |            | `pop_i();`            |
| 0x98   | `drop_l`  |            | `pop_l();`            |
| 0x99   | `drop_t`  |            | `pop_t();`            |
| 0x9A   | `drop_o`  |            | `pop_o();`            |
| 0x9B   | `drop_ia` |            | `pop_ia();`           |
| 0x9C   | `drop_la` |            | `pop_la();`           |
| 0x9D   | `drop_ta` |            | `pop_ta();`           |
| 0x9E   | `drop_oa` |            | `pop_oa();`           |

## オブジェクトとクラス

`o*` はオブジェクトのフィールド、`m*` はクラスのメンバーを読み書きします。null のオブジェクトのフィールドを読み書きすると `NullPointerException` になります。

| opcode | 命令         | オペランド | 動作                                                                                                              |
|--------|--------------|------------|-------------------------------------------------------------------------------------------------------------------|
| 0x9F   | `init`       | `$0 $1`    | `cP[$0]` のインスタンスを作り、コンストラクター `sP[$1]` を呼ぶ（下記参照）。インスタンスが Object スタックに残る |
| 0xA0   | `oget_i`     | `$0`       | `obj = pop_o(); push_i(obj.field[$0] as Int);`                                                                    |
| 0xA1   | `oget_l`     | `$0`       | `obj = pop_o(); push_l(obj.field[$0] as Long);`                                                                   |
| 0xA2   | `oget_t`     | `$0`       | `obj = pop_o(); push_t(obj.field[$0] as String);`                                                                 |
| 0xA3   | `oget_o`     | `$0`       | `obj = pop_o(); push_o(obj.field[$0] as McvmObject);`                                                             |
| 0xA4   | `oget_ia`    | `$0`       | `obj = pop_o(); push_ia(obj.field[$0] as IntArray);`                                                              |
| 0xA5   | `oget_la`    | `$0`       | `obj = pop_o(); push_la(obj.field[$0] as LongArray);`                                                             |
| 0xA6   | `oget_ta`    | `$0`       | `obj = pop_o(); push_ta(obj.field[$0] as Array<String?>);`                                                        |
| 0xA7   | `oget_oa`    | `$0`       | `obj = pop_o(); push_oa(obj.field[$0] as Array<McvmObject?>);`                                                    |
| 0xA8   | `oset_i`     | `$0`       | `obj = pop_o(); obj.field[$0] = pop_i();`                                                                         |
| 0xA9   | `oset_l`     | `$0`       | `obj = pop_o(); obj.field[$0] = pop_l();`                                                                         |
| 0xAA   | `oset_t`     | `$0`       | `obj = pop_o(); obj.field[$0] = pop_t();`                                                                         |
| 0xAB   | `oset_o`     | `$0`       | `obj = pop_o(); obj.field[$0] = pop_o();`                                                                         |
| 0xAC   | `oset_ia`    | `$0`       | `obj = pop_o(); obj.field[$0] = pop_ia();`                                                                        |
| 0xAD   | `oset_la`    | `$0`       | `obj = pop_o(); obj.field[$0] = pop_la();`                                                                        |
| 0xAE   | `oset_ta`    | `$0`       | `obj = pop_o(); obj.field[$0] = pop_ta();`                                                                        |
| 0xAF   | `oset_oa`    | `$0`       | `obj = pop_o(); obj.field[$0] = pop_oa();`                                                                        |
| 0xB0   | `method`     | `$0`       | レシーバーの実行時クラスから `sP[$0]` を探して呼ぶ（仮想呼び出し）                                                |
| 0xB1   | `isnull`     |            | `obj = pop_o(); push_i(if (obj == null) 1 else 0);`                                                               |
| 0xB2   | `isinst`     | `$0`       | `obj = pop_o(); push_i(if (obj != null && obj.clazz.isChildOf(cP[$0])) 1 else 0);`                                |
| 0xB3   | `checkchild` | `$0`       | `obj = pop_o(); if (obj != null && !obj.clazz.isChildOf(cP[$0])) throw ClassCastException;`                       |
| 0xB4   | `fun`        | `$0 $1`    | `cP[$0]` から親へさかのぼって `sP[$1]` を探して呼ぶ                                                               |
| 0xB5   | `mget_i`     | `$0 $1`    | `push_i(cP[$0].field[$1] as Int);`                                                                                |
| 0xB6   | `mget_l`     | `$0 $1`    | `push_l(cP[$0].field[$1] as Long);`                                                                               |
| 0xB7   | `mget_t`     | `$0 $1`    | `push_t(cP[$0].field[$1] as String);`                                                                             |
| 0xB8   | `mget_o`     | `$0 $1`    | `push_o(cP[$0].field[$1] as McvmObject);`                                                                         |
| 0xB9   | `mget_ia`    | `$0 $1`    | `push_ia(cP[$0].field[$1] as IntArray);`                                                                          |
| 0xBA   | `mget_la`    | `$0 $1`    | `push_la(cP[$0].field[$1] as LongArray);`                                                                         |
| 0xBB   | `mget_ta`    | `$0 $1`    | `push_ta(cP[$0].field[$1] as Array<String?>);`                                                                    |
| 0xBC   | `mget_oa`    | `$0 $1`    | `push_oa(cP[$0].field[$1] as Array<McvmObject?>);`                                                                |
| 0xBD   | `mset_i`     | `$0 $1`    | `cP[$0].field[$1] = pop_i();`                                                                                     |
| 0xBE   | `mset_l`     | `$0 $1`    | `cP[$0].field[$1] = pop_l();`                                                                                     |
| 0xBF   | `mset_t`     | `$0 $1`    | `cP[$0].field[$1] = pop_t();`                                                                                     |
| 0xC0   | `mset_o`     | `$0 $1`    | `cP[$0].field[$1] = pop_o();`                                                                                     |
| 0xC1   | `mset_ia`    | `$0 $1`    | `cP[$0].field[$1] = pop_ia();`                                                                                    |
| 0xC2   | `mset_la`    | `$0 $1`    | `cP[$0].field[$1] = pop_la();`                                                                                    |
| 0xC3   | `mset_ta`    | `$0 $1`    | `cP[$0].field[$1] = pop_ta();`                                                                                    |
| 0xC4   | `mset_oa`    | `$0 $1`    | `cP[$0].field[$1] = pop_oa();`                                                                                    |
| 0xE0   | `oeq`        |            | `a = pop_o(); b = pop_o(); push_i(if (a === b) 1 else 0);`                                                        |
| 0xE3   | `isnull_t`   |            | `a = pop_t(); push_i(if (a == null) 1 else 0);`                                                                   |
| 0xE4   | `isnull_ia`  |            | `a = pop_ia(); push_i(if (a == null) 1 else 0);`                                                                  |
| 0xE5   | `isnull_la`  |            | `a = pop_la(); push_i(if (a == null) 1 else 0);`                                                                  |
| 0xE6   | `isnull_ta`  |            | `a = pop_ta(); push_i(if (a == null) 1 else 0);`                                                                  |
| 0xE7   | `isnull_oa`  |            | `a = pop_oa(); push_i(if (a == null) 1 else 0);`                                                                  |

## 文字列

| opcode | 命令        | オペランド | 動作                                                                                   |
|--------|-------------|------------|----------------------------------------------------------------------------------------|
| 0xC5   | `tadd`      |            | `a = pop_t(); b = pop_t(); push_t(b + a);`                                             |
| 0xC6   | `c2t`       |            | `push_t(Char(pop_i()).toString());`                                                    |
| 0xC7   | `i2t`       |            | `push_t(pop_i().toString());`                                                          |
| 0xC8   | `l2t`       |            | `push_t(pop_l().toString());`                                                          |
| 0xC9   | `f2t`       |            | `push_t(Float.fromBits(pop_i()).toString());`                                          |
| 0xCA   | `d2t`       |            | `push_t(Double.fromBits(pop_l()).toString());`                                         |
| 0xCB   | `getc`      |            | `str = pop_t(); index = pop_i(); push_i(str[index].code);`                             |
| 0xCC   | `substr`    |            | `str = pop_t(); to = pop_i(); from = pop_i(); push_t(str.substring(from, to));`        |
| 0xCD   | `strlen`    |            | `str = pop_t(); push_i(str.length);`                                                   |
| 0xCE   | `str2array` |            | `str = pop_t(); push_ia(/* str を UTF-8 のバイト列にしたパック形式の Byte 配列 */);`   |
| 0xCF   | `array2str` |            | `array = pop_ia(); push_t(/* パック形式の Byte 配列を UTF-8 として復号した文字列 */);` |
| 0xD0   | `tcmp`      |            | `a = pop_t(); b = pop_t(); push_i(b.compareTo(a));`                                    |

## コマンド

Minecraft のコマンドを実行します（[Minecraft との連携](minecraft.md)）。`execute` は積まれている文脈でのコマンドの実行を表します。
名前が `s` で始まる 5 命令は、実行時の失敗を例外にせずに続ける版です。失敗の条件は [補足](#srunsevalsrundsevaldsrunall) を見てください。

| opcode | 命令      | オペランド | 動作                                                                             |
|--------|-----------|------------|----------------------------------------------------------------------------------|
| 0xD2   | `run`     |            | `execute(pop_t());`                                                              |
| 0xD3   | `eval`    |            | `push_i(execute(pop_t()));`                                                      |
| 0xD4   | `rund`    | `$0`       | `execute(tP[$0]);`                                                               |
| 0xD5   | `evald`   | `$0`       | `push_i(execute(tP[$0]));`                                                       |
| 0xD6   | `runall`  | `$0`       | `for (cmd in commandArrays[$0]) execute(cmd);`                                   |
| 0xF6   | `srun`    |            | `execute(pop_t());`（実行時に失敗しても次へ進む）                                |
| 0xF7   | `seval`   |            | `push_i(execute(pop_t()));`（実行時に失敗したら `0` を積む）                     |
| 0xF8   | `srund`   | `$0`       | `execute(tP[$0]);`（実行時に失敗しても次へ進む）                                 |
| 0xF9   | `sevald`  | `$0`       | `push_i(execute(tP[$0]));`（実行時に失敗したら `0` を積む）                      |
| 0xFA   | `srunall` | `$0`       | `for (cmd in commandArrays[$0]) execute(cmd);`（実行時に失敗しても残りを続ける） |

## source の反復

コマンドの実行文脈（source）を切り替えながら、同じ関数の中のループとして本体をくり返す命令です。`execute` の修飾（例: `as @a at @s`）を展開した source の一覧を、反復要素として source スタックに積み、順に切り替えます。
失敗の条件は [補足](#src_withsrc_withdsrc_nextsrc_pop)、`as` / `at` のブロックのコンパイル例と注意点は [Minecraft との連携](minecraft.md#文脈を切り替えてくり返す) を見てください。

| opcode | 命令        | オペランド | 動作                                                                                                        |
|--------|-------------|------------|-------------------------------------------------------------------------------------------------------------|
| 0xF2   | `src_with`  |            | `pop_t()` を修飾として現在の source から展開し、反復要素を積む                                              |
| 0xF3   | `src_withd` | `$0`       | `tP[$0]` を修飾として現在の source から展開し、反復要素を積む                                               |
| 0xF4   | `src_next`  | `$0`       | 一番上の反復要素の次の source へ切り替える。次が無ければ、反復要素を取り除いて `Anchor[$0]` へ分岐する      |
| 0xF5   | `src_pop`   |            | 一番上の反復要素を、残りの source の有無によらず取り除く                                                    |

## 例外と制御

| opcode | 命令     | オペランド | 動作                                                                                                 |
|--------|----------|------------|------------------------------------------------------------------------------------------------------|
| 0xD1   | `throw`  |            | `throw(pop_o());`                                                                                    |
| 0xDF   | `ret`    |            | フレームを破棄して呼び出し元へ戻る                                                                   |
| 0xE1   | `try`    | `$0`       | 例外テーブルの `$0` 番のエントリーについて、8 種類のスタックの位置と source スタックの深さを記録する |
| 0xE2   | `tryend` | `$0`       | 例外テーブルの `$0` 番のエントリーの記録（とそれより後に記録されたもの）を捨てる                     |

## 補足

### init

コンストラクターの引数を積んでから `init $0 $1` を実行します。`init` は次の順に処理します。

1. `cP[$0]` のインスタンス `obj` を作ります。
2. Object スタックから、コンストラクターの Object 型の引数 k 個をいったん取り除きます。
3. `obj` を 2 回積み、取り除いた引数を元の順に戻します。
4. コンストラクター `sP[$1]` を呼びます。コンストラクターはレシーバー（`obj` 1 つ）と引数を取り出します。

```
Object スタック（下→上）
  init の前   : [..., oarg1, oarg2]
  呼び出し時 : [..., obj, obj, oarg1, oarg2]
  戻った後   : [..., obj]
```

Object 以外の型の引数は、それぞれのスタックに積まれたまま動きません。
コンストラクターは継承されません（`init` は `cP[$0]` 自身のコンストラクターだけを探します）。子クラスのコンストラクターから親のコンストラクターを呼ぶときは、`dup_o`（レシーバー）→ 引数を積む → `fun cP[親クラス] sP["(...)"]` とします。

### method

`method $0` は、Object スタック上で Object 型の引数の個数だけ下にあるレシーバーの実行時クラスから `sP[$0]` を探し、見つからなければ親クラスへさかのぼります。最後まで見つからなければ `MethodNotFoundException`、レシーバーが null なら `NullPointerException` を投げます。

### 比較分岐と変数の増減（jeq〜jle、inc、dec）

ループや条件分岐でよく使う「比較 → 判定（`fge` など）→ `setf` → `jif`」の 4 命令と、「読み出し → 定数 → 加算 → 書き込み」の 4 命令を、それぞれ 1 命令にしたものです。

最初の 1 バイト `#0` で型を選び、続く可変長インデックス `$1` でアンカー（`jeq`〜`jle`）または変数（`inc` / `dec`）を指定します。

| `#0` | T | `pop_T()` | `var_T[$1]` |
|------|---|-----------|-------------|
| 0 | Int | `pop_i()` | `Var[$1]` |
| 1 | Long | `pop_l()` | `lH[Var[$1]]`（`push_l` と同じ参照） |
| 2 | Float | `Float.fromBits(pop_i())` | `Var[$1]` のビット列を Float とした値 |
| 3 | Double | `Double.fromBits(pop_l())` | `lH[Var[$1]]` のビット列を Double とした値 |

- `jeq`〜`jle` は、上の値を `a`、その下を `b` として、`b` と `a` の比較が成り立てば `Anchor[$1]` へ分岐します。
- Float / Double でどちらかが NaN なら、`jne` だけが成り立ちます。-0.0 と 0.0 は等しいとみなします。
- フラグ（`vm.f`）は読み書きしません。
- `inc` / `dec` はスタックを使わず、変数を直接 1 増減します。Int / Long の桁あふれは循環します。
- 型の番号が 0〜3 以外なら `InvalidCodeException` です。

```kotlin
append(I.JLT, 0); appendIndex(loopEnd) // Int の b < a なら loopEnd へ
append(I.INC, 0); appendIndex(2)       // Var[2] += 1
```

### Float・Double の比較の判定

`fcmp` / `dcmp` の結果を `fg`〜`fle` で判定するとき、NaN を含む比較（`UNORDERED`）は `fne` だけが 1、それ以外は 0 になります。`icmp` / `lcmp` / `tcmp` の結果にも `fg`〜`fle` を使えます。

### srun・seval・srund・sevald・srunall

`run`・`eval`・`rund`・`evald`・`runall` と同じようにコマンドを実行し、実行時の失敗（対象が見つからないなど）だけを保護します。保護した失敗は、例外になりません。

| 命令 | 失敗を保護したとき |
|------|--------------------|
| `srun`・`srund` | 何も積まずに次の命令へ進む |
| `seval`・`sevald` | Int スタックに `0` を積んで次の命令へ進む |
| `srunall` | 残りのコマンドを続けて順に実行する |

次の失敗は保護せず、対応する既存の命令（先頭の `s` を除いた命令）と同じ例外を投げます。

| 命令 | 失敗の条件 | 例外 |
|------|------------|------|
| `srun`・`seval` | 取り出した文字列が null | `NullPointerException` |
| `srund`・`sevald` | `$0` が文字列プールの範囲外 | `InvalidCodeException` |
| `srunall` | `$0` がコマンド配列の範囲外 | `InvalidCodeException` |
| 5 命令すべて | 解析の失敗（構文の間違い、存在しないコマンド、権限の不足）、コマンドの入れ子の上限、文脈が積まれていない、実行器が無い、コマンドの中で起きた VM の誤用 | `CommandException` |
| 5 命令すべて | コマンドの中から呼んだ同じ VM の関数で、例外が捕捉されなかった | 元の例外 |

- 保護する失敗と保護しない失敗の一覧と、使うときの注意は [Minecraft との連携](minecraft.md#失敗しても続ける命令) を見てください。[独自の実行器](minecraft.md#独自の実行器) では、解析の失敗なども保護されます。
- `srunall` の途中で保護しない失敗が起きると、その時点で例外を投げ、残りのコマンドを実行しません。
- 例外はすべて例外テーブルで捕捉できます。同じ VM の命令数の上限による打ち切りは、保護も捕捉もできません。
- コマンドの数と失敗の有無によらず、1 命令として数えます。
- `srund`・`sevald`・`srunall` は、`rund` などと同じく解析結果を再利用します。`srun`・`seval` は毎回解析します（[解析結果の再利用](minecraft.md#固定のコマンドの解析結果の再利用)）。

### src_with・src_withd・src_next・src_pop

- `src_with` / `src_withd` は、いまの source を起点に修飾を 1 回だけ展開し、反復要素を 1 つ積みます。最初の `src_next` までは、展開の起点にした source のままです。対象が 0 件でも失敗にはならず、最初の `src_next` で分岐します。
- `src_next` は、次の source があれば切り替えて次の命令へ進みます。無ければ、反復要素を取り除いてから分岐します。そのため、分岐した先で `src_pop` は要りません。
- `src_pop` は、反復の途中で抜けるときに使います。
- どの命令も、展開の件数によらず 1 命令として数えます。`src_with` が String スタックから 1 つ取り出すほかは、8 種類のスタック・変数リスト・ホルダー・呼び出しの深さを変えません。
- `src_withd` は修飾の解析結果を再利用します。`src_with` は毎回解析します（[解析結果の再利用](minecraft.md#固定のコマンドの解析結果の再利用)）。

| 命令 | 失敗の条件 | 例外 |
|------|------------|------|
| `src_with` | 取り出した文字列が null | `NullPointerException` |
| `src_withd` | `$0` が文字列プールの範囲外 | `InvalidCodeException` |
| `src_with`・`src_withd` | 修飾の誤り、展開の失敗、件数の上限、source が積まれていない、実行器が無い・展開に対応していない（[一覧](minecraft.md#展開の失敗)） | `CommandException` |
| `src_next` | `$0` がアンカーの範囲外（分岐するかどうかにかかわらず検査する） | `InvalidCodeException` |
| `src_next`・`src_pop` | source スタックの一番上が反復要素でない、または Kotlin からの呼び出しの入口より前に積まれた反復要素である | `InvalidCodeException` |

どの失敗でも、source スタックは命令の実行前のままです（例外の捕捉による巻き戻しは、その後に行われます）。例外はすべて例外テーブルで捕捉できます。

### try と tryend

使い方は [Kotlin API ガイドの例外](kotlin-api.md#バイトコードで例外を投げる捕捉する) を見てください。

### パック形式の Byte 配列と文字列

`str2array` は文字列を UTF-8 のバイト列にし、Byte のパック形式配列（`asize_b`・`aget_b` で読める）として積みます。`array2str` はその逆です。
