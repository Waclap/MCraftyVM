# Minecraft との連携

バイトコードから Minecraft のコマンドを実行するには、コマンドを実行する文脈（`CommandSourceStack`）を VM に渡します。
この章の API は `net.waclap.mcvm.minecraft` パッケージにあります。

## コマンドの文脈を渡す

VM はコマンドの文脈をスタックとして持ちます。コマンドは、一番上に積まれた文脈で実行されます。

```kotlin
import net.minecraft.network.chat.Component
import net.waclap.mcvm.interpreter.McvmRuntimeException
import net.waclap.mcvm.minecraft.withSource

// source: 自分の mod のコマンドなどから受け取った CommandSourceStack
try {
    vm.withSource(source) {
        invokeStatic("main()")
    }
} catch (e: McvmRuntimeException) {
    source.sendFailure(Component.literal(e.message ?: "error"))
}
```

| API | 内容 |
|-----|------|
| `vm.pushSource(source)` | 文脈を積みます |
| `vm.popSource()` | 一番上の文脈を取り除いて返します。積まれていなければ `IllegalStateException` |
| `vm.withSource(source) { ... }` | 文脈を積んで処理を実行し、例外で終わっても必ず取り除きます |
| `vm.currentSource` | 一番上の文脈。積まれていなければ null |
| `vm.sourceDepth` | 積まれている文脈の数 |

- 最初に `pushSource` したときに、Minecraft のコマンドを実行する実行器と、サーバーの tick を返す `tickClock` が VM に設定されます（`tickClock` が未設定の場合だけ）。
- `pushSource` と `popSource` は、`confirm()` の前でも後でも使えます。
- 文脈はスタックなので、VM の関数から呼んだコマンドがさらに VM を呼ぶ（再入する）場合も、内側の文脈が使われ、終わると外側に戻ります。
- VM からのコマンドの実行の入れ子は 32 段まで（`McvmSourceStack.MAX_COMMAND_NESTING`）です。超えると、そのコマンドは実行されず、`mcvm.lang.CommandException`（`command nesting too deep (32): <コマンド>`）を投げます。この例外もバイトコードの例外テーブルで捕捉できます。
- サーバースレッドから呼んでください。

### 文脈を積むときの例

コマンドの引数を `main([T)` に渡す例です。

```kotlin
vm.withSource(source) {
    val array = createStringArray(args.size)
    for ((index, arg) in args.withIndex()) array[index] = arg
    pushStringArray(array)
    invokeStatic("main([T)")
}
```

## バイトコードからコマンドを実行する

| 命令 | 実行するコマンド | 結果 |
|------|------------------|------|
| `run` | String スタックから取り出した文字列 | 捨てる |
| `eval` | String スタックから取り出した文字列 | Int スタックに積む |
| `rund $0` | 文字列プールの `$0` 番 | 捨てる |
| `evald $0` | 文字列プールの `$0` 番 | Int スタックに積む |
| `runall $0` | コマンド配列の `$0` 番のコマンドを先頭から順に | 捨てる |

```kotlin
main.createNormalFun("hello()").apply {
    append(I.RUND); appendIndex(addStringPool("say Hello from MCrafty VM"))
    append(I.RET)
}

main.createNormalFun("countPlayers()I").apply {
    append(I.EVALD); appendIndex(addStringPool("execute if entity @a"))
    append(I.RET)
}
```

- コマンドの先頭の `/` は付けても付けなくてもかまいません。
- コマンドはその場で同期的に実行し、終わってから次の命令に進みます。データパックの関数の中から VM を呼んだ場合も、外側の実行キューには積まれません。
- 結果は、成功したコマンド（`execute as @a ...` のように複数に分かれたものはそれぞれ）の値の合計です。成功が 1 つも無ければ 0 です。
- 成功が無くエラーが報告された場合や、文脈が積まれていない場合は、`mcvm.lang.CommandException` を投げます。メッセージには Minecraft のエラーメッセージが入ります。`runall` は失敗した時点で残りのコマンドを実行しません。
- 実行者・位置・権限・出力の抑止は、積まれた文脈のものをそのまま使います。チャットへの表示などは通常のコマンドと同じ規則に従います。
- VM の中で実行したコマンドの結果は、VM を呼び出した外側のコマンド（`execute store` など）には届きません。
- `runall` は、いくつのコマンドを実行しても 1 命令として数えます。

Kotlin から直接コマンドを実行することもできます。

```kotlin
val result = vm.run("time query daytime")
```

`vm.run` は失敗すると `McvmRuntimeException` を投げます。命令の数には数えません。

## 固定のコマンドの解析結果の再利用

`rund`・`evald`・`runall` のように、コマンドの文字列がバイトコードに固定されている命令では、コマンドの解析結果を保持して、次からは解析を省きます。

- 解析は、データパックの関数と同じく、実行者に依存しない文脈で 1 回だけ行います。権限の条件は、実行するたびに実行時の文脈で確かめます。
- 保持している解析結果は、`/reload` とサーバーの停止で破棄されます。件数には上限があり、超えると長く使われていないものから捨てます。
- `/reload` で破棄するのは、この解析結果だけです。クラスの初期化の状態とメンバーの値は残ります（[基本の考え方](concepts.md#クラスの初期化関数)）。
- `run`・`eval`・`vm.run` は、毎回解析します。

次の場合は、毎回解析するときと動きが変わることがあります。いずれも、データパックの関数の中で同じコマンドを使ったときと同じ動きです。

1. 他の mod のコマンドの引数が、解析するときに権限以外の文脈の情報を読む場合
2. 同じ文字列が 2 通りに解釈でき、権限以外の条件で解釈が分かれる場合
3. 解析結果のオブジェクトを、実行中に書き換えるコマンド
4. コマンドツリーを置き換えずに、コマンドを登録し直す mod

動きが変わって困る場合は、`run` / `eval` で実行してください。

## 独自の実行器

`vm.commandExecutor` に `McvmCommandExecutor` を設定すると、コマンドの実行方法を置き換えられます。Minecraft の外でテストするときなどに使えます。

```kotlin
vm.commandExecutor = McvmCommandExecutor { command ->
    println("command: $command")
    1
}
```

失敗は `McvmCommandException` で知らせます。独自の実行器を設定した VM に `pushSource` すると、`IllegalStateException` を投げます。
