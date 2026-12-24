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
| `vm.popSource()` | 一番上の文脈を取り除いて返します。積まれていないときと、一番上が[反復要素](#文脈を切り替えてくり返す)のときは `IllegalStateException` |
| `vm.withSource(source) { ... }` | 文脈を積んで処理を実行し、例外で終わっても必ず取り除きます |
| `vm.currentSource` | 一番上の文脈。積まれていなければ null。一番上が反復要素なら、その現在の文脈 |
| `vm.sourceDepth` | 積まれている文脈の数。反復要素は、対象の件数によらず 1 つと数えます |

- 最初に `pushSource` したときに、Minecraft のコマンドを実行する実行器と、サーバーの tick を返す `tickClock` が VM に設定されます（`tickClock` が未設定の場合だけ）。
- `pushSource` と `popSource` は、`confirm()` の前でも後でも使えます。
- 文脈はスタックなので、VM の関数から呼んだコマンドがさらに VM を呼ぶ（再入する）場合も、内側の文脈が使われ、終わると外側に戻ります。
- VM からのコマンドの実行の入れ子は 32 段まで（`McvmSourceStack.MAX_COMMAND_NESTING`）です。超えると、そのコマンドは実行されず、`mcvm.lang.CommandException`（`command nesting too deep (32): <コマンド>`）を投げます。この例外もバイトコードの例外テーブルで捕捉できます。
- VM の実行中に例外が起きると、積まれた文脈は自動で元の深さに戻ります（[例外と文脈の巻き戻し](#例外と文脈の巻き戻し)）。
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
- 成功が無くエラーが報告された場合や、文脈が積まれていない場合は、`mcvm.lang.CommandException` を投げます。メッセージには Minecraft のエラーメッセージが入ります。`runall` は失敗した時点で残りのコマンドを実行しません。失敗しても続けたいときは、[失敗しても続ける命令](#失敗しても続ける命令)を使います。
- 実行者・位置・権限・出力の抑止は、積まれた文脈のものをそのまま使います。チャットへの表示などは通常のコマンドと同じ規則に従います。
- VM の中で実行したコマンドの結果は、VM を呼び出した外側のコマンド（`execute store` など）には届きません。
- `runall` は、いくつのコマンドを実行しても 1 命令として数えます。

Kotlin から直接コマンドを実行することもできます。

```kotlin
val result = vm.run("time query daytime")
```

`vm.run` は失敗すると `McvmRuntimeException` を投げます。命令の数には数えません。

## 失敗しても続ける命令

「対象が見つからない」のように、正しいコマンドがその時の状況で失敗しても処理を続けたいときは、名前が `s`（safe）で始まる命令を使います。`try` やジャンプ先を書かずに、失敗を無視して次へ進めます。

| 命令 | 対応する既存の命令 | 実行時に失敗したとき |
|------|--------------------|----------------------|
| `srun` | `run` | 何もせず次へ進む |
| `seval` | `eval` | Int スタックに `0` を積む |
| `srund $0` | `rund $0` | 何もせず次へ進む |
| `sevald $0` | `evald $0` | Int スタックに `0` を積む |
| `srunall $0` | `runall $0` | 残りのコマンドも続けて実行する |

```kotlin
// 対象がいないコマンドがあっても、最後まで実行する
main.createNormalFun("cleanUp()").apply {
    append(I.SRUNALL)
    appendIndex(addCommandArray("kill @e[tag=old]", "tag @e[tag=new] add old", "say done"))
    append(I.RET)
}
```

オペランド、実行に使う文脈、成功したときの結果は、対応する既存の命令と同じです。`srunall` も、いくつのコマンドを実行しても 1 命令として数えます。

### 保護する失敗と保護しない失敗

失敗を例外にせずに続けることを「保護する」と呼びます。保護するのは、コマンドを実行し始めてからの失敗だけです。コードや設定の間違いと、暴走を止める仕組みは隠しません。次の 2 つの表は、`pushSource` が設定する標準の実行器での扱いです。

保護する失敗:

| 起きたこと | 補足 |
|------------|------|
| コマンドが、1 つも成功せずにエラーを報告した | 対象が見つからないなど。既存の命令が失敗とみなす条件と同じです |
| 存在しない目的（`scoreboard players get @s <目的>`）や、存在しない関数（`function <関数>`）を指定した | Minecraft が名前を実行時に調べるため、実行の失敗になります |
| コマンドの処理から、予期しない Kotlin / Java の例外が出た | 他の mod のコマンドの不具合など。下の表にあるものを除きます |
| コマンドの中から呼んだ別の VM の例外や、別の VM の命令数の上限による打ち切りが出てきた | |

保護しない失敗（対応する既存の命令と同じ例外になります）:

| 起きたこと | 結果 |
|------------|------|
| 解析の失敗: 構文の間違い、存在しないコマンド、権限の不足、途中で終わっているコマンド（`time query`、`execute as @s` など） | `mcvm.lang.CommandException` |
| コマンドの入れ子が 32 段を超えた | `mcvm.lang.CommandException` |
| 文脈が積まれていない、実行器が設定されていない | `mcvm.lang.CommandException` |
| コマンドの中で VM の使い方を誤った（確定前の VM の実行、確定後の登録など） | `mcvm.lang.CommandException` |
| コマンドの文字列が null | `mcvm.lang.NullPointerException` |
| `$0` が文字列プールやコマンド配列の範囲外 | `mcvm.lang.InvalidCodeException` |
| コマンドの中から同じ VM の関数を呼び、そこで捕捉されなかった例外が出てきた | 元の例外のまま伝わる |
| 同じ VM の命令数の上限による打ち切り、JVM の `Error` | そのまま Kotlin まで伝わる（例外テーブルでは捕捉できない） |

`srunall` の途中で保護しない失敗が起きると、その時点で例外を投げ、残りのコマンドを実行しません。それより前のコマンドは実行済みです。

### 保護した後の状態

- 8 種類のスタックの深さは、同じ命令が成功したときと同じになります。変数リスト・ホルダー・呼び出しの深さは変わりません。
- 失敗したコマンドの処理が VM のスタックに残した値と、`pushSource` などで積んだまま残した文脈は、取り除かれます。
- 失敗したコマンドの処理が、もとからあった値や文脈を取り出していた場合、それらは元に戻りません。スタックの深さだけを、`0`（Int / Long）または null で補って合わせます。文脈は補いません。

### 使うときの注意

- **`seval` / `sevald` の `0` だけでは、失敗したのか、結果が `0` だったのかを区別できません。** 区別が必要なときは、`eval` / `evald` と `try` を使ってください。
- **権限の不足は、保護されずに例外になります。** Minecraft の解析では、権限が足りないコマンドは存在しないコマンドと区別できず、メッセージも同じになるためです。
- **失敗はチャットに表示されることがあります。** 保護しても、表示の規則は既存の命令と同じです。
- **失敗するまでに起きた変化は、元に戻りません。** 保護するのは VM の処理の続行だけで、コマンドがワールドに加えた変更は残ります。
- **独自の実行器では、解析の失敗も保護されます。** `pushSource` が設定した実行器を `vm.commandExecutor` に代入し直した場合も同じです（[独自の実行器](#独自の実行器)）。
- 目的や関数の名前の書き間違いも保護されるため、例外では気付けません。

### 既存の命令との使い分け

| したいこと | 使う命令 |
|------------|----------|
| 失敗してもよいコマンドを実行し、結果によらず次へ進む | `srun` / `srund` / `srunall` |
| 失敗を `0` とみなして結果を使う（条件に合う対象の数など） | `seval` / `sevald` |
| 失敗したときだけ別の処理をする、失敗のメッセージを使う、失敗と結果の `0` を区別する | 既存の命令と [`try`](kotlin-api.md#バイトコードで例外を投げる捕捉する) |
| 動的に組み立てたコマンドの、構文の間違いにも備える | 既存の命令または `s` の付く命令と `try` |
| 途中で失敗したら、残りのコマンドを実行しない | `runall` |

## 文脈を切り替えてくり返す

`src_*` の命令を使うと、`as("@a"):` や `at("@s"):` のように、コマンドの文脈（source）を切り替えて本体をくり返すブロックを、同じ関数の中のループとしてコンパイルできます。本体を別の関数に分けないので、本体から外側の変数や `break` / `return` を普通に使えます。

| 命令 | 動作 |
|------|------|
| `src_with` | String スタックから取り出した修飾を展開し、反復要素を積む |
| `src_withd $0` | 文字列プールの `$0` 番の修飾を展開し、反復要素を積む |
| `src_next $0` | 次の文脈へ切り替える。無ければ反復要素を取り除き、アンカー `$0` へ分岐する |
| `src_pop` | 反復要素を取り除く（途中で抜けるとき用） |

- **修飾**は、`execute` に続けて書く部分の文字列です（例: `as @a at @s`）。先頭の `execute` と、`run` 以降は書きません。先頭の `/` も付けられません。
- **展開**は、いまの文脈から修飾を左から順に適用して、文脈の一覧を作ることです。一覧の内容と順序は、同じ修飾を付けた `execute` が `run` 以降を実行するときと同じです。
- **反復要素**は、展開した一覧と、いまの位置を持つ要素です。`pushSource` で積んだ文脈と同じスタックに 1 つだけ積まれます。
- `if` / `unless` も使えます（`if function` / `unless function` を除く）。条件が成り立たなければ 0 件になり、本体は 1 回も実行されません。

### as のブロック

```kotlin
// as("@a"): run("say hello")
main.createNormalFun("greetAll()").apply {
    val loop = createAnchor()
    val end = createAnchor()

    append(I.SRC_WITHD); appendIndex(addStringPool("as @a"))
    placeAnchor(loop)
    append(I.SRC_NEXT); appendIndex(end)   // 次の対象へ。無ければ反復要素を取り除いて end へ
    append(I.RUND); appendIndex(addStringPool("say hello"))
    append(I.JMP); appendIndex(loop)
    placeAnchor(end)
    append(I.RET)
}
```

`at` のブロックは、修飾を `at @s` などに変えるだけで、形は同じです。

### break

途中で抜けるときは、`src_pop` で反復要素を取り除いてからジャンプします。`continue` は、そのまま `src_next` へジャンプします。

```kotlin
// greetSome(I): 最初の limit 人だけに実行する
// as("@a"): if (count >= limit) break; run("say hello"); count++
main.createNormalFun("greetSome(I)", varSize = 2).apply {
    val loop = createAnchor()
    val body = createAnchor()
    val end = createAnchor()

    append(I.STORE); appendIndex(0)        // Var[0] = limit
    append(I.PUSH_1, 0)
    append(I.STORE); appendIndex(1)        // Var[1] = count = 0

    append(I.SRC_WITHD); appendIndex(addStringPool("as @a"))
    placeAnchor(loop)
    append(I.SRC_NEXT); appendIndex(end)
    append(I.LOAD); appendIndex(1)
    append(I.LOAD); appendIndex(0)
    append(I.JLT, 0); appendIndex(body)    // count < limit なら続ける
    append(I.SRC_POP)                      // break: 反復要素を取り除いてから
    append(I.JMP); appendIndex(end)        //        ループの外へ
    placeAnchor(body)
    append(I.RUND); appendIndex(addStringPool("say hello"))
    append(I.INC, 0); appendIndex(1)       // count++
    append(I.JMP); appendIndex(loop)
    placeAnchor(end)
    append(I.RET)
}
```

### 入れ子と return

ブロックの中のブロックは、そのまま入れ子のループにします。内側の修飾は、外側のいまの文脈から展開されます。内側の反復が終わると、外側の文脈に戻ります。

ブロックの中から `return` するときは、抜けるブロックの数だけ `src_pop` を実行してから `ret` します。

```kotlin
// markCows(I)I: プレイヤーの近くの牛に、合計で limit 頭までタグを付け、付けた数を返す
// as("@a"):
//   at("@s"):
//     as("@e[type=minecraft:cow,tag=!marked,distance=..5]"):
//       if (count >= limit) return count
//       run("tag @s add marked"); count++
// return count
main.createNormalFun("markCows(I)I", varSize = 2).apply {
    val players = createAnchor()
    val positions = createAnchor()
    val cows = createAnchor()
    val body = createAnchor()
    val end = createAnchor()

    append(I.STORE); appendIndex(0)        // Var[0] = limit
    append(I.PUSH_1, 0)
    append(I.STORE); appendIndex(1)        // Var[1] = count = 0

    append(I.SRC_WITHD); appendIndex(addStringPool("as @a"))
    placeAnchor(players)
    append(I.SRC_NEXT); appendIndex(end)

    append(I.SRC_WITHD); appendIndex(addStringPool("at @s"))
    placeAnchor(positions)
    append(I.SRC_NEXT); appendIndex(players)   // at が終わったら、次のプレイヤーへ

    append(I.SRC_WITHD); appendIndex(addStringPool("as @e[type=minecraft:cow,tag=!marked,distance=..5]"))
    placeAnchor(cows)
    append(I.SRC_NEXT); appendIndex(positions) // 牛が終わったら、at の次へ

    append(I.LOAD); appendIndex(1)
    append(I.LOAD); appendIndex(0)
    append(I.JLT, 0); appendIndex(body)
    append(I.SRC_POP, I.SRC_POP, I.SRC_POP)    // return: 3 つのブロックを抜ける
    append(I.LOAD); appendIndex(1)
    append(I.RET)

    placeAnchor(body)
    append(I.RUND); appendIndex(addStringPool("tag @s add marked"))
    append(I.INC, 0); appendIndex(1)
    append(I.JMP); appendIndex(cows)

    placeAnchor(end)
    append(I.LOAD); appendIndex(1)
    append(I.RET)
}
```

戻り値の式がコマンドを実行するときは、`src_pop` より前に計算してください。`src_pop` の後は、外側の文脈で実行されます。

### 使うときの注意

- **抜けるときは `src_pop` が必要です。** `ret` で VM の関数へ戻るときは、反復要素は自動では取り除かれません。残したまま戻ると、呼び出し元の以後のコマンドが、残った反復の文脈で実行されます。Kotlin からの呼び出しが正常に終わるときには、残った反復要素だけが取り除かれます（`pushSource` で積んだ文脈は残ります）。
- **対象の一覧は、展開したときに決まります。** 本体の実行中に対象が増えても加わりません。まだ順番が来ていないエンティティが取り除かれても一覧からは消えず、その分の本体も実行されます。
- **1 回で展開する場合と、入れ子にする場合では、結果が変わることがあります。** `as @a at @s` を 1 回で展開すると、全員の位置が本体の前に決まります。`as @a` の中に `at @s` を入れ子にすると、位置は、その対象の順番が来たときに決まります。本体が後の対象を動かす場合などに違いが出ます。1 つの `execute` コマンドと同じ動きになるのは、1 回で展開する場合です。
- **`src_with` の修飾に、外部の値をそのまま埋め込まないでください。** プレイヤーの入力などをつなげると、余分な修飾を差し込まれるおそれがあります。たとえば `"as " + name` の `name` が `@a summon minecraft:tnt` なら、展開しただけで TNT が出ます。`run` は拒否されますが、`summon` のような修飾は通ります。埋め込む前に、名前に使える文字だけかどうかなどを確かめてください。
- **展開だけで起きた変化は、失敗しても元に戻りません。** `summon` は展開のときに実行されます。その後の修飾や本体が失敗しても、出したエンティティは残ります。
- 内側の呼び出しからは、外側の反復を変えられません。反復の途中のコマンドやネイティブ関数から同じ VM を呼び出した場合、その中の `src_next` / `src_pop` の対象は、その呼び出しの間に積まれた反復要素だけです。
- 反復の途中のネイティブ関数では、`vm.currentSource` で現在の対象の文脈を取れます。`vm.withSource` も使え、終わると反復の文脈に戻ります。反復要素を `vm.popSource()` で取り除くことはできません。
- 1 回の展開は、件数によらず 1 命令として数えます。

### 展開の失敗

展開に失敗すると、反復要素を積まずに `mcvm.lang.CommandException` を投げます。バイトコードの例外テーブルで捕捉できます。失敗がチャットなどに自動で表示されることはありません。

| 失敗する場合 | メッセージに入る原因 |
|--------------|----------------------|
| 構文の誤り（`positioned 1 2` のように、引数の途中で終わる場合を含む）、権限の不足 | Minecraft のエラーメッセージ |
| 修飾が空、または空白だけ | `empty source modifiers` |
| 修飾が途中で終わっている（`as @a at` など）、または末尾に空白がある（`as @a` の後に空白） | `incomplete source modifiers` |
| `run` を含む | `source modifiers must not contain 'run'` |
| `store`・`if function`・`unless function` など、対応していない修飾を含む | `unsupported source modifier` |
| 修飾の適用に失敗した | Minecraft のエラーメッセージ |
| 展開の途中か結果の件数が、ゲームルール `max_command_forks` の値に達した | `too many command sources (limit: <上限>)` |
| 文脈が積まれていない | `no command source` |
| 実行器が設定されていない | `no command executor` |
| 実行器が展開に対応していない（[独自の実行器](#独自の実行器)） | `command executor does not support source modifiers` |

- `run`・途中で終わる修飾・対応していない修飾は、展開の前に調べます。これらで拒否したときは、どの修飾も実行されません。
- `execute` では、対象が分かれた後の個別の失敗は飛ばして残りを続けます。`src_with` / `src_withd` では、1 つの対象で修飾の適用が失敗すると、展開全体が失敗します。
- 件数の上限は `execute` と同じ判定で、上限とちょうど同じ件数でも失敗します。入れ子にした場合は、展開ごとに判定します。

### 例外と文脈の巻き戻し

例外が起きると、型別スタックと同じように、積まれた文脈も元の深さに戻ります。

- 例外テーブルで捕捉したときは、対応する `try` を実行した時点の深さまで取り除いてから、ジャンプ先へ移ります。
- 捕捉されずに Kotlin へ届くときと、命令数の上限で打ち切られたときは、`invokeStatic` などを呼んだ時点の深さまで取り除きます。
- 取り除くのは、反復要素だけではありません。**その間にネイティブ関数が `pushSource` で積んだままにした文脈も取り除かれます。** 呼び出しや `try` の前に積んだ文脈は残ります。
- 深さが `try` の時点より浅くなっていた場合、取り除いた文脈は元に戻りません。`try` の範囲の中で `try` より前の反復要素を取り除くときは、先に `tryend` を実行してください。

本体の中に `try` を置くと、例外を捕捉した後も反復を続けられます。反復要素は `try` より前に積まれているので、位置を保ったまま残ります。

```kotlin
// as("@a"): try { risky() } catch { }
main.createNormalFun("tryAll()").apply {
    val loop = createAnchor()
    val end = createAnchor()
    val tryStart = createAnchor()
    val tryEnd = createAnchor()
    val handler = createAnchor()
    val entry = addExceptionHandler(tryStart, tryEnd, handler)

    append(I.SRC_WITHD); appendIndex(addStringPool("as @a"))
    placeAnchor(loop)
    append(I.SRC_NEXT); appendIndex(end)
    append(I.TRY); appendIndex(entry)
    placeAnchor(tryStart)
    append(I.FUN); appendIndex(addClassPool("^example.Main")); appendIndex(addSignaturePool("risky()"))
    append(I.TRYEND); appendIndex(entry)
    placeAnchor(tryEnd)
    append(I.JMP); appendIndex(loop)
    placeAnchor(handler)                   // 反復要素は残っている
    append(I.DROP_O)
    append(I.JMP); appendIndex(loop)       // 次の対象へ進む
    placeAnchor(end)
    append(I.RET)
}
```

反対に、`src_with` より前の `try` で捕捉したときは、反復要素はもう取り除かれています。ジャンプ先で `src_pop` を実行しないでください。

## 固定のコマンドの解析結果の再利用

`rund`・`evald`・`runall` と `srund`・`sevald`・`srunall` のように、コマンドの文字列がバイトコードに固定されている命令では、コマンドの解析結果を保持して、次からは解析を省きます。

- 解析は、データパックの関数と同じく、実行者に依存しない文脈で 1 回だけ行います。権限の条件は、実行するたびに実行時の文脈で確かめます。
- 保持している解析結果は、`/reload` とサーバーの停止で破棄されます。件数には上限があり、超えると長く使われていないものから捨てます。
- `/reload` で破棄するのは、この解析結果だけです。クラスの初期化の状態とメンバーの値は残ります（[基本の考え方](concepts.md#クラスの初期化関数)）。
- `run`・`eval`・`srun`・`seval`・`vm.run` は、毎回解析します。
- `srund`・`sevald`・`srunall` で実行の失敗を保護しても、保持している解析結果は破棄しません。解析結果を再利用するかどうかで、保護するかどうかは変わりません。
- `src_withd` の修飾の解析結果も、同じ規則で保持します。保持する場所はコマンドとは別なので、互いの結果を追い出しません。再利用するのは解析の結果だけで、対象の選択と修飾の適用は、そのときの文脈とワールドで毎回行います。
- `src_with` は、毎回解析し、解析結果を保持しません。変わらない修飾には `src_withd` を使ってください。

次の場合は、毎回解析するときと動きが変わることがあります。いずれも、データパックの関数の中で同じコマンドを使ったときと同じ動きです。

1. 他の mod のコマンドや修飾の引数が、解析するときに権限以外の文脈の情報を読む場合
2. 同じ文字列が 2 通りに解釈でき、権限以外の条件で解釈が分かれる場合
3. 解析結果のオブジェクトを、実行中に書き換えるコマンド
4. コマンドツリーを置き換えずに、コマンドを登録し直す mod

動きが変わって困る場合は、`run` / `eval` / `srun` / `seval`（修飾なら `src_with`）で実行してください。

## 独自の実行器

`vm.commandExecutor` に `McvmCommandExecutor` を設定すると、コマンドの実行方法を置き換えられます。Minecraft の外でテストするときなどに使えます。

```kotlin
vm.commandExecutor = McvmCommandExecutor { command ->
    println("command: $command")
    1
}
```

失敗は `McvmCommandException` で知らせます。独自の実行器を設定した VM に `pushSource` すると、`IllegalStateException` を投げます。

[失敗しても続ける命令](#失敗しても続ける命令)は、独自の実行器が `McvmCommandException` で知らせた失敗を、原因によらずすべて保護します。VM からは、解析の失敗と実行の失敗を区別できないためです。それ以外の例外の扱いは、標準の実行器と同じです。

独自の実行器は、修飾の展開に対応していません。`src_with` / `src_withd` は `mcvm.lang.CommandException`（`command executor does not support source modifiers: <修飾>`）になります。

`pushSource` が設定した実行器を `vm.commandExecutor` から取り出しておき、別の実行器に替えた後で元に戻した場合も、展開には対応しなくなります。コマンドの実行は続けられますが、`src_with` / `src_withd` は失敗し、[例外時の文脈の巻き戻し](#例外と文脈の巻き戻し)も行われません。もう一度対応させるには、`vm.commandExecutor` を null にしてから `pushSource` してください。それまでに積んでいた文脈は引き継がれません。

このように代入し直した実行器は、失敗の保護でも独自の実行器と同じ扱いになります。`srun` などは、解析の失敗のほか、文脈が積まれていない場合、入れ子の上限を超えた場合、コマンドの中で VM の使い方を誤った場合も保護し、例外にしません。また、失敗したコマンドの処理が積んだまま残した文脈は、保護しても取り除かれません。
