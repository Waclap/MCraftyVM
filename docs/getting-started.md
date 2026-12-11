# 導入方法

## 動作環境

| 項目                   | バージョン           |
|------------------------|----------------------|
| Minecraft              | 26.2                 |
| Fabric Loader          | 0.20.1 以上          |
| Fabric API             | 必須                 |
| Fabric Language Kotlin | 必須（Kotlin 2.5.0） |
| Java                   | 25 以上              |

## 依存関係への追加

現在、MCrafty VM は公開の Maven リポジトリでは配布していません。ソースからビルドして、ローカルの Maven リポジトリに入れて使います。

1. このリポジトリを取得し、ローカルの Maven リポジトリに公開します。

   ```sh
   ./gradlew publishToMavenLocal
   ```

   `net.waclap.mcvm:mcvm:<version>` として `~/.m2/repository` に入ります。`<version>` は `gradle.properties` の `version` です。

2. 自分の mod の `build.gradle` に、リポジトリと依存関係を追加します。

   ```groovy
   repositories {
       mavenLocal()
   }

   dependencies {
       implementation "net.waclap.mcvm:mcvm:1.0.0"
   }
   ```

3. 自分の mod の `fabric.mod.json` の `depends` に `mcvm` を追加します。

   ```json
   "depends": {
       "fabric-language-kotlin": "*",
       "mcvm": "*"
   }
   ```

ゲームを遊ぶ環境では、自分の mod と一緒に MCrafty VM の jar（`./gradlew build` で `build/libs/` にできます）を `mods` フォルダーに入れてください。

## 最初のプログラム

1 から n までの和を求める関数を登録して、Kotlin から呼び出します。

```kotlin
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I

fun main() {
    // 1. VM を作る
    val vm = Mcvm.create()

    // 2. クラスと関数を登録する
    val main = vm.createClass("example.Main")
    // sum(I)I: Int を 1 つ受け取り、Int を 1 つ返す。変数を 2 つ使う
    main.createNormalFun("sum(I)I", varSize = 2).apply {
        val loop = createAnchor()
        val end = createAnchor()
        append(I.STORE); appendIndex(0)             // Var[0] = n（引数）
        append(I.PUSH_1, 0)
        append(I.STORE); appendIndex(1)             // Var[1] = 0（合計）
        placeAnchor(loop)
        append(I.LOAD); appendIndex(0)
        append(I.PUSH_1, 0)
        append(I.JLE, 0); appendIndex(end)          // n <= 0 なら end へ
        append(I.LOAD); appendIndex(1)
        append(I.LOAD); appendIndex(0)
        append(I.IADD)
        append(I.STORE); appendIndex(1)             // 合計 += n
        append(I.DEC, 0); appendIndex(0)            // n -= 1
        append(I.JMP); appendIndex(loop)
        placeAnchor(end)
        append(I.LOAD); appendIndex(1)
        append(I.RET)                               // 合計を返す
    }

    // 3. 登録を確定する
    vm.confirm()

    // 4. 引数を積んで呼び出し、戻り値を取り出す
    vm.pushInt(10)
    vm.invokeStatic("example.Main", "sum(I)I")
    println(vm.popInt()) // 55
}
```

流れは次のとおりです。

1. `Mcvm.create()` で VM を作ります。スタックや変数領域の大きさ、1 tick あたりの命令数の上限を引数で指定できます。
2. `createClass` でクラスを、`createNormalFun` で関数を登録し、`append` などでバイトコードを書き込みます。
3. `confirm()` で登録を確定します。確定すると定義は変更できなくなり、関数を実行できるようになります。
4. 引数を型別のスタックに積んで `invokeStatic` で呼び出します。戻り値はスタックに残るので、取り出します。

`JLE` や `DEC` のように、命令の後に型を表す 1 バイト（`0` は Int）と変数・アンカーの番号を続ける命令もあります。命令ごとのオペランドは [命令セット](instruction-set.md) を見てください。

## 次に読むもの

- [基本の考え方](concepts.md): スタック・変数リスト・ホルダーなど、バイトコードを書くのに必要な考え方
- [Kotlin API ガイド](kotlin-api.md): 登録と呼び出しの API の詳細
- [Minecraft との連携](minecraft.md): ゲーム内のコマンドから VM を呼び出す方法
