# MCrafty VM

MCrafty VM（mod id: `mcvm`）は、Minecraft（Fabric）上で動く、JVM に似たスタック型の仮想マシンを提供する **API mod** です。

Minecraft 上で動く独自の言語を作る「言語実装者」向けの基盤で、コンパイラが生成したバイトコードを Kotlin から登録し、実行できます。
この mod 単体では、プレイヤーが使うコマンドやアイテムなどは追加しません。

## 特徴

- **バイトコードの実行**: 1 バイトの opcode を持つ 251 個の命令（Int / Long / Float / Double / String / Object とその配列、演算、分岐、呼び出し、例外）を実行します。
- **JVM に近いモデル**: クラス・継承・仮想呼び出し・シグネチャ・型別スタック・例外テーブルを持ち、コンパイラを設計しやすくしています。
- **Kotlin のビルダー API**: クラス・通常関数・ネイティブ関数（Kotlin で書く関数）を登録できます。呼び出し側からは、通常関数とネイティブ関数の区別がつきません。
- **Minecraft のコマンドとの連携**: バイトコードから Minecraft のコマンドを実行し、その結果を受け取れます。対象が見つからないなどの実行時の失敗を、例外にせずに続ける命令もあります。固定のコマンド文字列は解析結果を再利用します。`execute` の修飾（`as @a at @s` など）で文脈を切り替えながら、同じ関数の中で本体をくり返せます。
- **省メモリな呼び出し**: 変数領域とスタックを VM 全体で共有し、関数呼び出し 1 回で確保するメモリを 100 バイト以内に抑えています。
- **安全な打ち切り**: 1 tick あたりの命令数に上限を設け、無限ループでサーバーが止まるのを防ぎます。

## 動作環境

| 項目 | バージョン |
|------|------------|
| Minecraft | 26.2 |
| Fabric Loader | 0.20.1 以上 |
| Fabric API | 必須 |
| Fabric Language Kotlin | 必須（Kotlin 2.5.0） |
| Java | 25 以上 |

## 簡単な例

```kotlin
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

// VM を作り、クラスと関数を登録する
val vm = Mcvm.create(maxInstruction = 8192)
val main = vm.createClass("example.Main")
main.createNormalFun("add(I;I)I").apply {
    append(I.IADD, I.RET) // 引数の 2 つの Int を足して返す
}
vm.confirm() // 登録を確定する。これ以降は関数を実行できる

// 引数を積んで呼び出し、戻り値を取り出す
vm.pushInt(2)
vm.pushInt(3)
vm.invokeStatic("example.Main", "add(I;I)I")
println(vm.popInt()) // 5
```

Minecraft のコマンドの文脈で実行する例は [Minecraft との連携](docs/minecraft.md) を見てください。

## ドキュメント

詳しい説明は [docs/](docs/README.md) にあります。

- [導入方法](docs/getting-started.md): 依存関係への追加と、最初のプログラム
- [基本の考え方](docs/concepts.md): スタック・変数リスト・ホルダー・シグネチャ・登録と確定
- [Kotlin API ガイド](docs/kotlin-api.md): クラス・関数の登録、呼び出し、オブジェクト、例外、命令数の上限
- [Minecraft との連携](docs/minecraft.md): コマンドの実行文脈、コマンドを実行する命令、文脈を切り替えてくり返す命令
- [命令セット](docs/instruction-set.md): 全命令のリファレンス
- [バイナリ形式](docs/binary-format.md): クラス定義の書き出しと読み込み
- [内部設計](docs/internals.md): メモリモデル・フレーム・配列の表現・例外処理の仕組み

## ソースからのビルド

```sh
./gradlew build
```

`build/libs/` に mod の jar ができます。単体テストは `./gradlew test` で実行できます。

## ライセンス

[Apache License 2.0](LICENSE)
