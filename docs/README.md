# MCrafty VM ドキュメント

MCrafty VM は、Minecraft（Fabric）上で動く、JVM に似たスタック型の仮想マシンを提供する API mod です。
このドキュメントは、MCrafty VM を使って Minecraft 上で動く言語を作る「言語実装者」に向けて書いています。

## 目次

1. [導入方法](getting-started.md)
   - 依存関係への追加、`fabric.mod.json` の設定、最初のプログラム
2. [基本の考え方](concepts.md)
   - 型別スタック、変数リストとホルダー、フレーム、シグネチャ、登録と確定
3. [Kotlin API ガイド](kotlin-api.md)
   - VM の作成と設定、クラスと関数の登録、バイトコードの組み立て、ネイティブ関数、呼び出し、オブジェクト、例外、命令数の上限
4. [Minecraft との連携](minecraft.md)
   - コマンドの実行文脈（`CommandSourceStack`）の受け渡し、コマンドを実行する命令、文脈を切り替えてくり返す命令
5. [命令セット](instruction-set.md)
   - 全 251 命令のリファレンス
6. [バイナリ形式](binary-format.md)
   - クラス定義をバイト列に書き出し、別の VM に読み込む形式
7. [内部設計](internals.md)
   - メモリモデル、フレーム、配列の表現、例外処理の仕組み

## パッケージの構成

| パッケージ | 内容 |
|------------|------|
| `net.waclap.mcvm.interpreter` | VM 本体（`Mcvm`）、命令の定数（`McvmPrimitiveInstructions`）、実行時の例外 |
| `net.waclap.mcvm.model` | クラス（`McvmClass`）、関数（`FrameImage`・`NativeFunction`）、シグネチャ、定義エラー |
| `net.waclap.mcvm.memory` | スタックと変数領域（`McvmMemory`）、設定（`McvmConfig`）、配列の型 |
| `net.waclap.mcvm.minecraft` | Minecraft のコマンドとの連携（`pushSource` / `withSource` など） |
| `net.waclap.mcvm.binary` | バイナリ形式の書き出し（`McvmBinaryWriter`）と読み込み（`McvmBinaryReader`） |

`minecraft` 以外のパッケージは Minecraft のクラスに依存しません。VM 本体だけなら、JUnit などの通常のテストで動かせます。
