# 基本の考え方

MCrafty VM でバイトコードを書くために必要な考え方をまとめます。

## 型

MCrafty VM が扱う型と、そのシグネチャは次のとおりです。

| 型           | シグネチャ    | 値を受け渡すスタック | 配列の型シグネチャ | 配列を受け渡すスタック |
|--------------|---------------|----------------------|--------------------|------------------------|
| Boolean      | `Z`           | Int                  | `[Z`               | IntArray               |
| Char         | `C`           | Int                  | `[C`               | IntArray               |
| Byte         | `B`           | Int                  | `[B`               | IntArray               |
| Short        | `S`           | Int                  | `[S`               | IntArray               |
| Int          | `I`           | Int                  | `[I`               | IntArray               |
| Float        | `F`           | Int（ビット列）      | `[F`               | IntArray               |
| Long         | `L`           | Long                 | `[L`               | LongArray              |
| Double       | `D`           | Long（ビット列）     | `[D`               | LongArray              |
| String       | `T`           | String               | `[T`               | StringArray            |
| オブジェクト | `^{クラス名}` | Object               | `[^{クラス名}`     | ObjectArray            |

- Boolean・Char・Byte・Short は Int として扱います。計算するときは Int の命令を使い、必要なら `i2z` などで範囲を切り詰めます。
- Float は `Float.toBits()` のビット列を Int として、Double は `Double.toBits()` のビット列を Long として持ちます。
- 配列は 1 次元だけです。`[[I` のような多次元配列は直接は使えないので、言語側で配列のクラスを用意してください。
- Boolean・Char・Byte・Short の配列は、要素を詰めて `IntArray` に入れる「パック形式」、Float・Double の配列はビット列を入れる「Virtual 配列」で表します（[内部設計](internals.md#配列の表現)）。

## 型別スタック

値の受け渡しには、VM 全体で共有する 8 種類のスタックを使います。

| スタック    | 積む値                                                       |
|-------------|--------------------------------------------------------------|
| Int         | Int・Boolean・Char・Byte・Short・Float                       |
| Long        | Long・Double                                                 |
| String      | `String?`                                                    |
| Object      | `McvmObject?`                                                |
| IntArray    | `IntArray?`（Int・Boolean・Char・Byte・Short・Float の配列） |
| LongArray   | `LongArray?`（Long・Double の配列）                          |
| StringArray | `Array<String?>?`                                            |
| ObjectArray | `Array<McvmObject?>?`                                        |

命令は、型に合ったスタックから値を取り出し、結果を積みます。たとえば `iadd` は Int スタックから 2 つ取り出して和を積み、`tadd` は String スタックから 2 つ取り出して連結した文字列を積みます。

2 つの値を取る命令では、上にある値を `a`、その下（先に積んだ値）を `b` として `b ○ a` を計算します。`isub` なら、先に積んだ値から後に積んだ値を引きます。

## 変数リストとホルダー

関数は、実行中に値を置く領域として、変数リストと 7 種類のホルダーを持てます。

| 領域                 | 置く値               | サイズの指定（`createNormalFun` の引数） |
|----------------------|----------------------|------------------------------------------|
| 変数リスト（Var）    | Int                  | `varSize`                                |
| Long ホルダー        | Long                 | `longHolderSize`                         |
| String ホルダー      | String               | `stringHolderSize`                       |
| Object ホルダー      | Object               | `objectHolderSize`                       |
| IntArray ホルダー    | IntArray             | `intArrayHolderSize`                     |
| LongArray ホルダー   | LongArray            | `longArrayHolderSize`                    |
| StringArray ホルダー | `Array<String?>`     | `stringArrayHolderSize`                  |
| ObjectArray ホルダー | `Array<McvmObject?>` | `objectArrayHolderSize`                  |

変数リストの値は `store` / `load` で直接読み書きします。

Int 以外の値は、ホルダーに置いたうえで、**その番号を変数に入れて**使います。

- `pop_t $0` は String スタックから取り出した値を String ホルダーの `$0` 番に置き、番号 `$0` を Int スタックに積みます。続けて `store` で変数に入れます。
- `push_t $0` は、変数 `$0` に入っている番号のホルダーの値を String スタックに積みます。

```kotlin
// greet(T)T: 文字列を 1 つ受け取り、"Hello, " を前に付けて返す
main.createNormalFun("greet(T)T", varSize = 1, stringHolderSize = 1).apply {
    append(I.POP_T); appendIndex(0)   // 引数を String ホルダーの 0 番に置き、番号 0 を積む
    append(I.STORE); appendIndex(0)   // Var[0] = 0
    append(I.STRING); appendIndex(addStringPool("Hello, "))
    append(I.PUSH_T); appendIndex(0)  // String ホルダーの Var[0] 番を積む
    append(I.TADD)                    // "Hello, " + 引数
    append(I.RET)
}
```

変数に番号を入れる形にしているのは、変数を経由して別のホルダーを指せるようにするためです。言語の参照や、配列の要素を指す変数を実装するときに使えます。

変数リストとホルダーの実体は VM 全体で共有する固定長の配列にあり、関数ごとの領域はその一部です。関数の開始時、参照型のホルダーは null ですが、変数リストと Long ホルダーの値は不定です。必ず書き込んでから読んでください（[内部設計](internals.md#メモリモデル)）。

## 関数の呼び出しと戻り値

引数と戻り値は型別スタックで受け渡します。

- 呼び出す側は、引数を左から順に、それぞれの型のスタックに積んでから呼び出します。
- 呼び出された関数の開始時、引数はスタックに積まれたままです。関数は必要に応じて `store` や `pop_t` などで取り出します。後の引数ほど上にあるので、取り出す順は右からです。
- 関数は戻り値をスタックに積んでから `ret` で戻ります。戻り値は複数でもかまいません。
- 戻り値が複数あるときは、引数と同じく、シグネチャの左から順に、それぞれの型のスタックに積みます。後の戻り値ほど上にあるので、呼び出した側は右から取り出します。たとえば `pos(^example.Entity)I;I;I` なら、x・y・z の順に Int スタックに積み、呼び出した側は z・y・x の順に取り出します。VM は戻り値の順を検査しないので、この約束はバイトコードを生成する側（とネイティブ関数）で守ってください。

```kotlin
// max(I;I)I: 2 つの Int のうち大きいほうを返す
main.createNormalFun("max(I;I)I", varSize = 2).apply {
    val second = createAnchor()
    append(I.STORE); appendIndex(1)   // Var[1] = 2 番目の引数
    append(I.STORE); appendIndex(0)   // Var[0] = 1 番目の引数
    append(I.LOAD); appendIndex(0)
    append(I.LOAD); appendIndex(1)
    append(I.JLT, 0); appendIndex(second) // Var[0] < Var[1] なら second へ
    append(I.LOAD); appendIndex(0)
    append(I.RET)
    placeAnchor(second)
    append(I.LOAD); appendIndex(1)
    append(I.RET)
}
```

## シグネチャ

### クラスシグネチャ

クラスは `^{クラス名}` で表します。クラス `example.List` なら `^example.List` です。
クラス名は 1 文字以上で、`;`・`(`・`)`・`[`・`^` と空白を含められません。

### メソッドシグネチャ

| 種類             | 形式                                | 例                                                   |
|------------------|-------------------------------------|------------------------------------------------------|
| 関数・メソッド   | `{関数名}(t0;t1;...;tn)tr0;tr1;...` | `max(I;I)I`、`pos(^example.Entity)I;I;I`、`main([T)` |
| コンストラクター | `(t0;t1;...;tn)`                    | `()`、`(T;I)`                                        |

- 引数と戻り値は `;` で区切ります。どちらも 0 個でかまいません（`run()`）。
- 戻り値は複数書けます（`pos(^example.Entity)I;I;I` は Int を 3 つ返します）。
- 空白は書けません。

### static 関数とメソッド

関数の実体は 1 種類で、呼び出し方で区別します。

- `fun` 命令は、指定したクラスから親へさかのぼって関数を探して呼びます（static 関数の呼び出し）。
- `method` 命令は、Object スタック上のレシーバー（Object 型の引数の直下にあるオブジェクト）の実行時クラスから親へさかのぼって探します（仮想呼び出し）。子クラスで同じシグネチャの関数を定義すると上書きになります。

メソッドとして呼ぶ関数は、レシーバーを Object スタックの引数の直下で受け取り、自分で取り出します。

## 登録と確定

VM には「登録フェーズ」と「確定フェーズ」があります。

1. VM を作った直後は登録フェーズです。クラス・関数・クラスの初期化関数を登録し、バイトコードやプールを書き込めます。
2. すべての登録が終わったら `vm.confirm()` を呼びます。全クラス・全関数をまとめて検証し（クラス名の解決、アンカーと例外テーブルの検査、ネイティブ関数に処理があるか）、定義を不変にします。
3. 確定後は関数を実行できます。クラスや関数の追加、バイトコードの変更はできません。

- 検証に 1 つでも失敗すると `McvmDefinitionException` を投げ、VM は登録フェーズのまま残ります。問題を直してからもう一度 `confirm()` を呼べます。
- 確定前に関数を実行しようとしたとき、確定後に定義を変えようとしたとき、`confirm()` を 2 回呼んだときは `IllegalStateException` を投げます。
- クラスのメンバーの値、オブジェクトのフィールド、スタック、コマンドの実行文脈などの実行時の状態は、確定後も変えられます。

## クラスとオブジェクト

- クラスは親クラスを 1 つ持てます（単一継承）。
- クラスは **メンバー**（クラスごとに 1 組ある値。static フィールドに相当）と **フィールド**（オブジェクトごとの値）を持ちます。数は `createClass` の `memberSize` と `fieldSize` で指定します。
- オブジェクトのフィールドは、親クラスのフィールドの後に子クラスのフィールドが続きます。番号は親のフィールドから 0, 1, 2, ... と数えます。
- メンバー・フィールドの 1 つの枠には、Int・Long・String・Object・各配列のどれでも置けます。ただし参照型の枠を別の参照型として読むとエラーになります。

## クラスの初期化関数

クラスごとに 1 つ、引数と戻り値のない初期化関数（static 初期化子に相当）を定義できます。

- そのクラスに対する最初の `init`・`fun`・`mget_*`・`mset_*` と、Kotlin からの呼び出しの直前に、1 回だけ自動で実行されます。親クラスの初期化関数が先に実行されます。
- バイトコードから直接呼ぶことはできません。
- 初期化関数から例外が外に出ると、そのクラスは「初期化失敗」の状態になり、以後そのクラスを使うたびに `mcvm.lang.ClassInitializationException` を投げます。
- クラスの初期化の状態（初期化済み・初期化失敗）とメンバーの値は、VM が持ち続けます。Minecraft の `/reload` やサーバーの停止でも、MCrafty VM はこれらを元に戻しません。初期化関数をもう一度実行させたいときや、メンバーを初めの値に戻したいときは、VM を作り直してください。

## 例外

- 例外はオブジェクトで、`throw` 命令で投げます。どのクラスのオブジェクトでも投げられます。
- 関数ごとの例外テーブルに、捕捉する範囲とジャンプ先を登録します。例外テーブルは**すべての例外を捕捉**するので、例外のクラスによる振り分けや `finally` は、言語側が `isinst` と再 `throw` で実装します。
- 範囲外アクセスや 0 除算などは、組み込み例外として投げられます。
- ネイティブ関数（Kotlin で書く関数）からは、`vm.throwException(...)` で例外を投げられます。`throw` 命令と同じく、呼び出し元の例外テーブルで捕捉できます（[Kotlin API ガイドの「例外を投げる」](kotlin-api.md#例外を投げる)）。

詳しくは [Kotlin API ガイドの例外](kotlin-api.md#例外) を見てください。

## 1 tick あたりの命令数の上限

VM は実行した命令の数を数え、上限（`maxInstruction`、既定は 65,536）に達すると `McvmInstructionLimitException` で実行を打ち切ります。この打ち切りは、バイトコードの例外テーブルでは捕捉できません。

数は、同じ tick の中のすべての呼び出しで合算します。Minecraft のサーバー上では tick が変わると 0 に戻ります。tick を判定する手段が無い場合（Minecraft の外で使う場合など）は、Kotlin からの呼び出しのたびに 0 に戻ります。
