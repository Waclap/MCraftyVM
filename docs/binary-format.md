# バイナリ形式

確定した VM のクラス定義をバイト列に書き出し、別の VM に読み込めます。コンパイラの出力をファイルに保存したり、テストで定義を使い回したりするための、簡易な形式です。

> この形式はテストや開発での利用を想定しています。版の移行処理は持たず、版番号が一致するバイト列だけを読み込みます。

## 書き出し

```kotlin
import net.waclap.mcvm.binary.McvmBinaryWriter

vm.confirm()
// 自分が登録したクラスだけを書き出す
val bytes = McvmBinaryWriter.write(vm, listOf(main, shape, circle))
```

| API | 内容 |
|-----|------|
| `McvmBinaryWriter.write(vm, classes)` | クラスを書き出したバイト列を返します |
| `McvmBinaryWriter.write(vm, out, classes)` | `OutputStream` に書きます。`out` は閉じません |

- 確定した VM からだけ書き出せます。確定前なら `IllegalStateException` を投げます。
- `classes` を省略すると VM の全クラスを書き出します。`Mcvm` には組み込み例外クラスが自動で登録されているため、そのまま書き出したものを別の `Mcvm` に読み込むと、名前の重複で失敗します。`Mcvm` から書き出すときは、自分が登録したクラスだけを渡してください。
- 親クラスは、子クラスより前に並べてください。読み込むとき、親クラスはバイト列の中の先に書かれた定義か、読み込み先の VM に登録済みのクラスから探します。
- ネイティブ関数は、シグネチャだけを書き出します。処理は読み込むときに結び付けます。

## 読み込み

```kotlin
import net.waclap.mcvm.binary.McvmBinaryReader
import net.waclap.mcvm.binary.NativeBinder
import net.waclap.mcvm.model.NativeProcess

val vm2 = Mcvm.create()
val natives = NativeBinder.fromMap(
    mapOf(
        ("example.Main" to "max(I;I)I") to NativeProcess { vm ->
            val a = vm.popInt()
            val b = vm.popInt()
            vm.pushInt(maxOf(a, b))
        },
    ),
)
val classes = McvmBinaryReader.read(vm2, bytes, natives)
vm2.confirm()
```

| API | 内容 |
|-----|------|
| `McvmBinaryReader.read(vm, bytes, natives)` | バイト列を読み、クラスを登録して、作ったクラスを記録順に返します |
| `McvmBinaryReader.read(vm, input, natives)` | `InputStream` から読みます。`input` は閉じません |

- 確定していない VM にだけ読み込めます。確定済みなら `IllegalStateException` を投げます。
- 読み込みは VM を確定しません。読み込んだ後で、自分で `confirm()` を呼びます。
- `natives` は省略できます。省略すると `NativeBinder.NONE`（どの問い合わせにも処理を返さない）になるので、ネイティブ関数を含まないバイト列にだけ使えます。
- ネイティブ関数の処理は `NativeBinder` に問い合わせます。`bind(className, signature)` が処理を返さないと失敗します。ネイティブのクラスの初期化関数は、シグネチャ `NativeBinder.CLASS_INITIALIZER`（`<clinit>`）で問い合わせます。
- 誤りがあると `McvmBinaryFormatException` を投げます。`error`（`BinaryFormatError`）で種類がわかります。登録の途中で失敗した場合を除き、VM は変わりません。

| `BinaryFormatError` | 原因 |
|---------------------|------|
| `BAD_MAGIC` | 先頭 4 バイトが識別子と一致しない |
| `UNSUPPORTED_VERSION` | 版番号が 1 以外 |
| `TRUNCATED` | 途中で終わっている、または個数・長さが残りのバイト数を超える |
| `LENGTH_MISMATCH` | 区画の長さと、実際に読んだ長さが一致しない |
| `UNKNOWN_SECTION` | 未知の区画の種類 |
| `NEGATIVE_LENGTH` | 負の個数・長さ |
| `INVALID_STRING` | UTF-8 として読めない文字列 |
| `TRAILING_DATA` | 最後のクラスの後に余分なバイトがある |
| `DUPLICATE_CLASS` | クラス名が重複している（バイト列の中、または読み込み先の VM と） |
| `UNKNOWN_PARENT` | 親クラスが見つからない |
| `UNBOUND_NATIVE` | ネイティブ関数の処理が `NativeBinder` から得られない |
| `DEFINITION_REJECTED` | クラスモデルが登録を拒否した（原因に元の `McvmDefinitionException` を持つ） |
| `FOREIGN_CLASS` | 書き出すクラスが、指定した VM のクラスではない |
| `UNENCODABLE_STRING` | 書き出す文字列を UTF-8 にできない（対になっていないサロゲート） |
| `DUPLICATE_INITIALIZER` | 1 つのクラスに初期化関数が 2 つ以上ある |

## バイト列の構造

整数はすべてビッグエンディアンです。表の型は次のとおりです。

| 型 | 内容 |
|----|------|
| `u8` | 符号なし 1 バイト |
| `u16` | 符号なし 2 バイト |
| `i32` | 符号付き 4 バイト |
| `i64` | 符号付き 8 バイト |
| `string` | `i32` のバイト長と、UTF-8 のバイト列 |
| `string[]` | `i32` の個数と、その数の `string` |

### 全体

| 項目 | 型 | 内容 |
|------|----|------|
| 識別子 | 4 バイト | `MCVB`（`4D 43 56 42`） |
| 版 | `u16` | 1 |
| クラス数 | `i32` | |
| クラス | 区画 × クラス数 | 種類 `0x01` の区画 |

### 区画

クラスと関数は、種類と長さを先頭に持つ区画に入れます。

| 項目 | 型 | 内容 |
|------|----|------|
| 種類 | `u8` | 下表 |
| 長さ | `i32` | 内容のバイト数 |
| 内容 | 長さ分のバイト | 種類ごとの内容 |

| 種類 | 内容 |
|------|------|
| `0x01` | クラス |
| `0x10` | 通常関数 |
| `0x11` | ネイティブ関数 |
| `0x12` | 通常関数のクラスの初期化関数 |
| `0x13` | ネイティブのクラスの初期化関数 |

### クラス（`0x01`）

| 項目 | 型 | 内容 |
|------|----|------|
| クラス名 | `string` | |
| 親クラス名 | `string` | 親が無ければ空文字列 |
| メンバー数 | `i32` | `memberSize` |
| フィールド数 | `i32` | `fieldSize`（このクラスが追加する数） |
| 関数の数 | `i32` | |
| 関数 | 区画 × 関数の数 | `0x10` または `0x11` |
| 初期化関数の数 | `i32` | 0 または 1 |
| 初期化関数 | 区画 × 初期化関数の数 | `0x12` または `0x13` |

### 通常関数（`0x10`）・ネイティブ関数（`0x11`）

| 項目 | 型 | 内容 |
|------|----|------|
| シグネチャ | `string` | 例: `max(I;I)I` |
| 本体 | | 通常関数（`0x10`）だけ。下表 |

通常関数の初期化関数（`0x12`）の内容は本体だけ、ネイティブの初期化関数（`0x13`）の内容は空です。

### 本体

| 項目 | 型 | 内容 |
|------|----|------|
| 領域の大きさ | `i32` × 8 | 変数リスト、Long・String・Object・IntArray・LongArray・StringArray・ObjectArray ホルダーの順 |
| コードの長さ | `i32` | |
| コード | コードの長さ分のバイト | |
| シグネチャのプール | `string[]` | |
| クラスのプール | `string[]` | クラス名（先頭の `^` は付けない） |
| 文字列のプール | `string[]` | |
| Long のプールの数 | `i32` | |
| Long のプール | `i64` × 数 | |
| アンカーの数 | `i32` | |
| アンカー | `i32` × 数 | コード中の位置 |
| コマンド配列の数 | `i32` | |
| コマンド配列 | `string[]` × 数 | |
| 例外テーブルのエントリー数 | `i32` | |
| 例外テーブル | (`i32` × 3) × 数 | 始点・終点・ジャンプ先のアンカー番号 |

同じ定義からは、常に同じバイト列が書き出されます。
