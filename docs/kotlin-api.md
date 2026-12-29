# Kotlin API ガイド

Kotlin から VM を作り、クラスと関数を登録して実行するための API をまとめます。
スタック・変数リスト・シグネチャなどの考え方は [基本の考え方](concepts.md) を先に読んでください。

以下のコード例では、次の import を前提にしています。

```kotlin
import net.waclap.mcvm.interpreter.Mcvm
import net.waclap.mcvm.interpreter.McvmPrimitiveInstructions as I
import net.waclap.mcvm.memory.*   // pushBoolean などの拡張関数、配列の型
import net.waclap.mcvm.model.*    // McvmObject の拡張関数（obj[0] = ...、invoke など）
```

## VM の作成と設定

```kotlin
val vm = Mcvm.create(maxInstruction = 8192, intStackSize = 2048)
```

`Mcvm.create` は次の名前付き引数を取ります。すべて省略でき、省略すると既定値になります。`McvmConfig` を作って `Mcvm.create(config)` に渡すこともできます。

| 引数 | 既定値 | 内容 |
|------|--------|------|
| `maxInstruction` | 65,536 | 1 tick あたりに実行できる命令の数。1 以上 |
| `intStackSize` 〜 `objectArrayStackSize` | 各 1,024 | 8 種類の型別スタックの大きさ |
| `varListSize` | 65,536 | VM 全体の変数リストの大きさ |
| `longHolderSize` | 8,192 | VM 全体の Long ホルダーの大きさ |
| `stringHolderSize` 〜 `objectArrayHolderSize` | 各 4,096 | VM 全体のその他 6 種類のホルダーの大きさ |
| `maxFrameDepth` | 1,024 | 関数呼び出しの深さの上限。1 以上 |
| `maxStackMarks` | 1,024 | 同時に有効にできる `try` の記録の数 |

スタック・変数リスト・ホルダーは、作成時に指定した大きさで確保され、すべての関数で共有されます。各関数の変数リスト・ホルダーは、この中から呼び出しのたびに割り当てられます。

## クラスの登録

```kotlin
val shape = vm.createClass("example.Shape", memberSize = 1, fieldSize = 2)
val circle = vm.createClass("example.Circle", parent = shape, fieldSize = 1)
// 親はクラス名でも指定できる
val square = vm.createClass("example.Square", parent = "example.Shape", fieldSize = 1)
```

| 引数 | 内容 |
|------|------|
| `name` | クラス名。VM 内で重複できません |
| `parent` | 親クラス（`McvmClass` かクラス名）。省略するとルートのクラス |
| `memberSize` | クラスのメンバー（static フィールドに相当）の数 |
| `fieldSize` | このクラスが追加するフィールドの数。親のフィールドは含めません |

登録済みのクラスは `vm.findClass(name)` で取り出せます。`vm.classes` は登録順の一覧です。

`mcvm.lang.` で始まる組み込み例外のクラスは、VM の作成時に登録されています。同じ名前のクラスは登録できません。

## 通常関数の登録

```kotlin
val fn = main.createNormalFun(
    "greet(T)T",
    varSize = 1,
    stringHolderSize = 1,
)
```

`createNormalFun` はバイトコードで書く関数を登録し、組み立て用の `FrameImage` を返します。シグネチャのほかに、変数リストと 7 種類のホルダーの大きさ（`varSize`・`longHolderSize`・`stringHolderSize`・`objectHolderSize`・`intArrayHolderSize`・`longArrayHolderSize`・`stringArrayHolderSize`・`objectArrayHolderSize`）を指定できます。省略すると 0 です。

親クラスと同じシグネチャの関数も登録できます（上書き）。同じクラスに同じシグネチャの関数を 2 つは登録できません。

### バイトコードの書き込み

| メソッド | 内容 |
|----------|------|
| `append(vararg bytes: Int)` | 0〜255 の値を 1 バイトずつ追加します。opcode と 1 バイトの定数に使います |
| `append(bytes: ByteArray)` | バイト列をそのまま追加します |
| `appendIndex(value: Int)` | 可変長インデックス（`$n`）を追加します。0〜0x7F は 1 バイト、0x80〜0x7FFF は 2 バイトになります |
| `appendConst2(value: Int)` | 2 バイトの定数（0〜0xFFFF）を追加します |
| `appendConst4(value: Int)` | 4 バイトの定数（任意の Int）を追加します |
| `trimCode()` | 確保している領域をコードの長さちょうどに縮めます。`confirm()` でも自動で行います |

opcode の定数は `McvmPrimitiveInstructions` にあります。名前は [命令セット](instruction-set.md) の命令名を大文字にしたものです（`push_1` → `PUSH_1`、`fun` → `FUN`）。

```kotlin
fn.append(I.PUSH_1, 42)                  // push_1 #42
fn.append(I.PUSH_4); fn.appendConst4(-1) // push_4 #-1
fn.append(I.LOAD); fn.appendIndex(3)     // load $3
```

### 定数プール

命令から参照する値は、関数ごとのプールに追加し、返された番号をオペランドに使います。

| メソッド | プール | 使う命令 |
|----------|--------|----------|
| `addSignaturePool(text)` / `addSignaturePools(vararg)` | メソッドシグネチャ | `fun`・`method`・`init` |
| `addClassPool("^name")` / `addClassPools(vararg)` | クラスシグネチャ | `fun`・`init`・`isinst`・`checkchild`・`mget_*`・`mset_*` |
| `addStringPool(value)` / `addStringPools(vararg)` | 文字列 | `string`・`str_ex`・`rund`・`evald`・`srund`・`sevald`・`src_withd` |
| `addLongPool(value)` / `addLongPools(vararg)` | Long | `long`・`long_ex` |
| `addCommandArray(vararg commands)` | コマンド配列 | `runall`・`srunall` |

- 複数追加する版は、最初の要素の番号を返します。
- クラスシグネチャのプールには、まだ登録していないクラスも追加できます。クラスへの解決は `confirm()` のときに行います。
- シグネチャ・クラス・コマンド配列のプールは、可変長インデックスで参照するため 0x8000 個までです。文字列と Long のプールは、4 バイトの定数で参照する `str_ex`・`long_ex` を使えば、Int の範囲まで使えます。

```kotlin
val hello = fn.addStringPool("Hello")
fn.append(I.STRING); fn.appendIndex(hello)
```

### アンカー（ジャンプ先）

ジャンプ命令（反復の終わりに分岐する `src_next` を含む）は、コードの位置を直接ではなく、アンカーの番号で指定します。

| メソッド | 内容 |
|----------|------|
| `createAnchor()` | 位置が未定のアンカーを作り、番号を返します |
| `placeAnchor(anchor)` | アンカーの位置を、いまのコードの末尾にします |
| `addAnchor(pc)` | 位置 `pc` のアンカーを作り、番号を返します |
| `setAnchor(anchor, pc)` | アンカーの位置を `pc` にします |

前方へのジャンプは、`createAnchor()` で先に番号を取ってから、ジャンプ先まで書いたところで `placeAnchor` します。

```kotlin
val end = fn.createAnchor()
fn.append(I.JMP); fn.appendIndex(end)
// ...
fn.placeAnchor(end)
```

アンカーは 0x8000 個まで作れます。位置が未定のアンカーや、コードの長さを超える位置のアンカーがあると、`confirm()` が失敗します。

### 例外テーブル

`addExceptionHandler(startAnchor, endAnchor, handlerAnchor)` で、捕捉する範囲（始点以上・終点未満）とジャンプ先を登録します。戻り値はエントリーの番号で、`try` / `tryend` 命令のオペランドに使います。使い方は [例外](#例外) を見てください。

## ネイティブ関数

処理を Kotlin で書く関数です。呼び出す側からは通常関数と区別できません。

```kotlin
main.createNativeFun("max(I;I)I").setProcess { vm ->
    val a = vm.popInt()
    val b = vm.popInt()
    vm.pushInt(maxOf(a, b))
}
```

- 引数は型別スタックから取り出し、戻り値はスタックに積みます。変数リスト・ホルダーは使えません。
- `setProcess` で処理を設定していないネイティブ関数があると、`confirm()` が失敗します。
- 処理の中から、同じ VM の別の関数を呼び出せます。
- 処理から Kotlin の例外が出ると、`mcvm.lang.NativeException`（範囲外アクセスなど VM の異常にあたるものは、対応する組み込み例外）に変換され、バイトコードの例外テーブルで捕捉できます。処理の中で呼んだ同じ VM の関数から出た `McvmRuntimeException` は、元の例外オブジェクトに戻ります。
- 決まった例外を投げるには、次の `throwException` を使います。

### 例外を投げる

処理の中で `throwException` を呼ぶと、VM の例外を投げられます。処理が受け取った `vm`（型は `McvmModel`）に、型を変換せずにそのまま呼べます。

```kotlin
import net.waclap.mcvm.interpreter.BuiltinExceptionKind
import net.waclap.mcvm.interpreter.throwException
```

| 形 | 投げるもの |
|----|------------|
| `vm.throwException(exception)` | 作成済みの例外オブジェクト（`McvmObject`）をそのまま投げます。クラスは問いません（`throw` 命令と同じ） |
| `vm.throwException(kind, message)` | `kind`（`BuiltinExceptionKind`）の組み込み例外を新しく作り、フィールド 0 に `message` を入れて投げます。基底の `BuiltinExceptionKind.BASE` も指定できます |
| `vm.throwException(clazz, message)` | `clazz`（`McvmClass`）の例外を、`clazz` 自身のコンストラクターで作って投げます |

`message` は省略できます（既定値は null）。戻り値の型は `Nothing` なので、エルビス演算子の右辺など、式の中でも使えます。

```kotlin
// 組み込み例外を種類とメッセージで投げる
main.createNativeFun("div(I;I)I").setProcess { vm ->
    val b = vm.popInt()
    val a = vm.popInt()
    if (b == 0) vm.throwException(BuiltinExceptionKind.ARITHMETIC, "division by zero")
    vm.pushInt(a / b)
}

// 式の中で使う（null なら NullPointerException を投げる）
main.createNativeFun("length(T)I").setProcess { vm ->
    val text = vm.popString() ?: vm.throwException(BuiltinExceptionKind.NULL_POINTER, "text is null")
    vm.pushInt(text.length)
}
```

独自の例外クラスを指定する形では、クラスを組み込み例外の基底（`vm.builtins.base`）の子孫にし、使う形のコンストラクターをそのクラス自身に登録しておきます。`message` を渡すとメッセージを取る `(T)`、省略すると（null なら）メッセージなしの `()` を使います。コンストラクターは親から継承しません（`init` 命令と同じ）。組み込み例外のクラスにあるコンストラクターは、子クラスでは使えません。

```kotlin
// 登録時: 独自の例外クラスと、そのクラス自身のコンストラクター
val parseError = vm.createClass("example.ParseError", parent = vm.builtins.base, fieldSize = 1)
parseError.createNativeFun("(T)").setProcess { vm ->
    val message = vm.popString()
    vm.popObject()?.set(0, message)   // レシーバーのフィールド 0 にメッセージを入れる
}
parseError.createNativeFun("()").setProcess { vm ->
    vm.popObject()                    // レシーバーを取り除く
}

// クラスとメッセージで投げる（(T) で作られる）
main.createNativeFun("parse(T)I").setProcess { vm ->
    val source = vm.popString() ?: vm.throwException(BuiltinExceptionKind.NULL_POINTER, "source is null")
    if (source.isEmpty()) vm.throwException(parseError, "empty source")
    vm.pushInt(source.length)
}

// 作成済みのオブジェクトを投げる（フィールドを自分で設定したいときなど）
main.createNativeFun("fail(I)").setProcess { vm ->
    val code = vm.popInt()
    val error = parseError.newInstance()   // コンストラクターを呼ばずに作る
    error[0] = "bad token"
    error[1] = code                        // parseError が追加したフィールド
    vm.throwException(error)
}
```

- **発生位置**: 投げた例外は、このネイティブ関数を呼んだ命令で起きた例外として扱われます。`McvmRuntimeException` の `originFunction` / `originPc` は、呼び出し命令のある関数とその位置になります。Kotlin の入口（`invokeStatic` など）から直接呼ばれたネイティブ関数で投げたときは、発生位置は不明（`originFunction` が null、`originPc` が -1）です。
- **捕捉の規則**: `throw` 命令と同じく、呼び出し元の関数の例外テーブルで捕捉できます。捕捉されなければ外側の呼び出し元へ伝わり、どこでも捕捉されなければ Kotlin の入口から `McvmRuntimeException` として出ます。`exception` / `exceptionClassName` / `exceptionMessage` には、投げた例外の内容が入ります。スタックは、ほかの例外と同じ規則で戻されます。
- `throwException` は処理を抜けるので、その後のコードは実行されません。Kotlin の `finally` は実行されます。`throwException` を Kotlin の `try` の中で呼ぶときは、`catch (e: Exception)` などで送出を捕まえないでください。
- 処理の中で入れ子に呼んだ関数の `McvmRuntimeException` を catch してから、`vm.throwException(parseError, "failed: ${e.exceptionMessage}")` のように別の例外に差し替えて投げられます。catch した `e.exception` をオブジェクトの形で投げ直すと、新しい送出として扱われ、発生位置はこのネイティブ関数の呼び出し命令になります（元の発生位置のまま伝えたいときは、`e` をそのまま投げ直します）。
- クラスを指定する形で、コンストラクターから VM の例外が出たときは、指定したクラスの例外の代わりにその例外が、その発生位置のまま投げられます。
- 実行中でないとき（ネイティブ関数の処理の外から呼んだとき）は、投げた例外オブジェクトを持つ `McvmRuntimeException` を直接投げます。発生位置は不明です。

次の場合、`throwException` は送出せずに拒否します。拒否するときはスタックを変えません。処理の中で拒否の例外を捕まえなければ、ほかの Kotlin の例外と同じく `mcvm.lang.NativeException` に変換されます。

| 例外 | 場合 |
|------|------|
| `IllegalArgumentException` | `vm` が MCrafty VM でない（実行機能を持たない）とき |
| `IllegalArgumentException` | 別の VM に登録されたクラスのオブジェクト、または別の VM のクラスを指定したとき |
| `IllegalArgumentException` | 指定したクラスが組み込み例外の基底の子孫でないとき |
| `IllegalArgumentException` | 使う形のコンストラクター（`(T)` / `()`）が、指定したクラス自身に無いとき |
| `IllegalStateException` | クラスを指定する形を、VM の確定前に呼んだとき |

#### 発生位置を残して投げ直す

`throw` 命令と `throwException` は、発生位置を投げ直した場所で上書きします。例外テーブルで捕捉した例外を、元の発生位置のまま投げ直すには、捕捉した直後に `Mcvm` の `originFunction` と `originPc` を読み取って保存し、その値を持つ `McvmRuntimeException` をネイティブ関数から投げます。

```kotlin
import net.waclap.mcvm.interpreter.McvmRuntimeException

// vm は Mcvm.create で作った VM（型は Mcvm）
class Origin(val function: McvmFunction?, val pc: Int)
val origins = ArrayDeque<Origin>()

// ジャンプ先の最初で呼ぶ
main.createNativeFun("saveOrigin()").setProcess {
    origins.addLast(Origin(vm.originFunction, vm.originPc))
}

// 捕捉した例外オブジェクトを Object スタックに積んで呼ぶ
main.createNativeFun("rethrow(^mcvm.lang.Exception)").setProcess {
    val exception = it.popObject()
    val origin = origins.removeLast()
    throw McvmRuntimeException(
        message = "rethrow", exception = exception, exceptionClassName = null, exceptionMessage = null,
        originFunction = origin.function, originPc = origin.pc, vm = vm,
    )
}
```

この例は、保存と投げ直しが必ず対になる場合の要点だけを示しています。投げ直さずに処理を終えるときは、保存した値を取り除いてください。

- `originFunction` と `originPc` は、最後に投げられた例外の発生位置です。次の例外が投げられるまで残るので、例外を捕捉していないときに読み取った値は、以前の例外のものかもしれません。
- 読み取る前に別の例外が起きると、その例外が捕捉されても、値は上書きされたままです。読み取るネイティブ関数を `fun` で呼ぶと、所属クラスの初期化関数が先に実行されることがあります。読み取る関数は、初期化関数を持たないクラスか、初期化が済んでいるクラスに登録してください。
- `vm` と `exception` は必ず渡します。`vm` を省略するか `exception` が null だと、元の例外ではなく `mcvm.lang.NativeException` になります。
- `originFunction` に null を渡すと、発生位置は投げ直したネイティブ関数の呼び出し命令になります。
- `message` / `exceptionClassName` / `exceptionMessage` に渡した値は使われません。Kotlin の入口から出る例外の内容は、例外オブジェクトから作り直されます。

## クラスの初期化関数

```kotlin
// バイトコードで書く
main.createClassInitializer().apply {
    append(I.PUSH_1, 10)
    append(I.MSET_I); appendIndex(addClassPool("^example.Main")); appendIndex(0)
    append(I.RET)
}

// Kotlin で書く
other.createNativeClassInitializer().setProcess { vm -> /* ... */ }
```

クラスごとに 1 つまで定義できます。実行される時期は [基本の考え方](concepts.md#クラスの初期化関数) を見てください。

## 確定

```kotlin
vm.confirm()
```

すべての登録が終わったら呼びます。失敗すると `McvmDefinitionException` を投げ、VM は登録フェーズのまま残ります。`error` プロパティ（`DefinitionError`）で原因の種類がわかります。

| `DefinitionError` | 原因 |
|-------------------|------|
| `UNRESOLVED_CLASS` | クラスシグネチャのプールに、登録されていないクラスがある |
| `UNSET_ANCHOR` | 位置が未定のアンカーがある |
| `ANCHOR_OUT_OF_RANGE` | アンカーの位置がコードの長さを超えている |
| `INVALID_HANDLER` | 例外テーブルが存在しないアンカーを指している、または始点が終点より後 |
| `MISSING_PROCESS` | 処理を設定していないネイティブ関数がある |

登録中の API も、引数が不正なときは `McvmDefinitionException` を投げます（`INVALID_SIGNATURE`・`DUPLICATE_CLASS`・`DUPLICATE_FUNCTION` など）。

## 関数の呼び出し

確定した VM の関数は、次の方法で呼び出します。どれも同期的に実行し、関数が戻るまで返りません。

| 方法 | 呼び出す関数 |
|------|--------------|
| `vm.invokeStatic(className, signature)` | クラス `className` から親へさかのぼって探した関数 |
| `vm.invokeStatic(signature)` | そのシグネチャの関数を宣言しているクラスがちょうど 1 つなら、その関数（エントリーポイント向け） |
| `vm.invokeStatic(clazz, methodSignature)` | 解析済みのシグネチャを使う版 |
| `vm.invokeMethod(signature)` | Object スタック上のレシーバーの実行時クラスから探した関数（`method` 命令と同じ） |
| `clazz.init(signature)` | インスタンスを作ってコンストラクターを呼び、作ったインスタンスを返す |

```kotlin
// static 関数を呼ぶ
vm.pushInt(2)
vm.pushInt(3)
vm.invokeStatic("example.Main", "max(I;I)I")
val result = vm.popInt()

// インスタンスを作る（コンストラクター (T;I) の引数だけを積む）
vm.pushString("circle")
vm.pushInt(5)
val obj = circle.init("(T;I)")

// メソッドを呼ぶ（レシーバーを Object 型の引数より下に積む）
vm.pushObject(obj)
vm.invokeMethod("area()D")
val area = vm.popDouble()
```

- 引数は呼び出す前にスタックに積み、戻り値は呼び出した後にスタックから取り出します。
- 同じシグネチャを何度も呼ぶなら、`vm.signature(text)` で解析した `MethodSignature` を使うと、毎回の解析を省けます。
- 呼び出した関数の中で例外が捕捉されなかったときは `McvmRuntimeException` を投げます。このとき、その呼び出しで積まれたスタックの値（引数を含む）は取り除かれます。VM はそのまま次の呼び出しに使えます。
- コマンドの文脈（source）も同じように、呼び出した時点の深さに戻ります。その間に `pushSource` で積んだままの文脈も取り除かれます。正常に終わったときは、残った反復要素だけが取り除かれます（[例外と文脈の巻き戻し](minecraft.md#例外と文脈の巻き戻し)）。

`McvmClass` の `invoke`（`clazz("foo()")`）と `McvmObject` の `invoke`（`obj("foo()")`）でも呼び出せます。これらは関数が見つからないときに `McvmModelException` を投げます。

## スタックの操作

`Mcvm` は型ごとの `push*` / `pop*` / `peek*` を持ちます。

| 型 | 積む | 取り出す | 取り出さずに読む |
|----|------|----------|------------------|
| Int | `pushInt` | `popInt` | `peekInt` |
| Long | `pushLong` | `popLong` | `peekLong` |
| String | `pushString` | `popString` | `peekString` |
| Object | `pushObject` | `popObject` | `peekObject` |
| IntArray | `pushIntArray` | `popIntArray` | `peekIntArray` |
| LongArray | `pushLongArray` | `popLongArray` | `peekLongArray` |
| StringArray | `pushStringArray` | `popStringArray` | `peekStringArray` |
| ObjectArray | `pushObjectArray` | `popObjectArray` | `peekObjectArray` |

`net.waclap.mcvm.memory` の拡張関数で、Int / Long スタックを経由する型も扱えます。

| 型 | 積む | 取り出す |
|----|------|----------|
| Boolean | `pushBoolean` | `popBoolean` |
| Char | `pushChar` | `popChar` |
| Byte | `pushByte` | `popByte` |
| Short | `pushShort` | `popShort` |
| Float | `pushFloat` | `popFloat` |
| Double | `pushDouble` | `popDouble` |
| Boolean 配列 | `pushBooleanArray` | `popBooleanArray` |
| Char 配列 | `pushCharArray` | `popCharArray` |
| Byte 配列 | `pushByteArray` | `popByteArray` |
| Short 配列 | `pushShortArray` | `popShortArray` |
| Float 配列 | `pushFloatArray` | `popFloatArray` |
| Double 配列 | `pushDoubleArray` | `popDoubleArray` |

`duplicate(StackType)` は一番上の値を複製し、`drop(StackType)` は一番上の値を捨てます。`stackDepth(StackType)` で積まれている値の数がわかります。

### 配列の作成

`createIntArray(size)`・`createStringArray(size)` などで、VM と同じ表現の配列を作れます。作った配列はスタックには積まれないので、引数に渡すときは自分で積みます。

```kotlin
val args = vm.createStringArray(2)
args[0] = "hello"
args[1] = "world"
vm.pushStringArray(args)
vm.invokeStatic("main([T)")
```

| 作成する関数 | 返す型 | 備考 |
|--------------|--------|------|
| `createBooleanArray` | `PackedBooleanArray` | パック形式。`array[2] = true` で読み書き |
| `createCharArray` | `PackedCharArray` | パック形式 |
| `createByteArray` | `PackedByteArray` | パック形式 |
| `createShortArray` | `PackedShortArray` | パック形式 |
| `createIntArray` | `IntArray` | |
| `createFloatArray` | `VirtualFloatArray` | ビット列で保持。`array[2] = 1.5F` で読み書き |
| `createLongArray` | `LongArray` | |
| `createDoubleArray` | `VirtualDoubleArray` | ビット列で保持 |
| `createStringArray` | `Array<String?>` | |
| `createObjectArray` | `Array<McvmObject?>` | |

パック形式・Virtual 配列は `size` プロパティと、添字による読み書きを持ちます。中身の `IntArray` / `LongArray` は `raw` プロパティで取れます。

## オブジェクトとメンバー

```kotlin
val obj = circle.newInstance()   // コンストラクターを呼ばずに作る
obj[0] = "circle"                // フィールド 0 に String を書く
obj[2] = 5                       // フィールド 2 に Int を書く
val name = obj.getString(0)
val radius = obj.getInt(2)

obj isinst shape                 // true（Circle は Shape の子）
obj.checkCast(shape)             // キャストできなければ McvmModelException
obj.mcvmClass                    // 実行時クラス

shape[0] = 100                   // クラス shape のメンバー 0 に書く
val count = shape.getInt(0)
```

- フィールド・メンバーの読み書きは、スタックには何も積みません。
- 読み出しは `getInt`・`getLong`・`getString`・`getObject`・`getIntArray`・`getLongArray`・`getStringArray`・`getObjectArray` です。
- null を書くときは、どの型か分かるように書きます（`obj[0] = null as String?`）。
- 範囲外の番号や、参照型の枠を別の参照型として読んだときは `McvmModelException` を投げます。

## 例外

### 組み込み例外

VM の作成時に、次の組み込み例外クラスが登録されます。`mcvm.lang.Exception` 以外はすべて `mcvm.lang.Exception` の子です。

| クラス名 | 投げられる場面 |
|----------|----------------|
| `mcvm.lang.Exception` | すべての組み込み例外の基底。フィールド 0 にメッセージを持つ |
| `mcvm.lang.ArithmeticException` | 0 除算など |
| `mcvm.lang.IndexOutOfBoundsException` | 配列・文字列の添字の範囲外アクセス |
| `mcvm.lang.NullPointerException` | null の参照 |
| `mcvm.lang.ClassCastException` | `checkchild` の失敗 |
| `mcvm.lang.MethodNotFoundException` | 呼び出す関数が見つからない |
| `mcvm.lang.NegativeArraySizeException` | 負の大きさの配列の作成 |
| `mcvm.lang.StackOverflowException` | スタック・呼び出しの深さ・変数領域の上限を超えた |
| `mcvm.lang.InvalidCodeException` | 不正なバイトコード（未定義の opcode、変数・ホルダー・プール・アンカー・フィールド・メンバーの番号の範囲外、関数の末尾を越えた実行、反復要素が無い `src_next` / `src_pop` など） |
| `mcvm.lang.CommandException` | コマンドの実行、または `src_with` / `src_withd` の[修飾の展開](minecraft.md#展開の失敗)に失敗した（`srun` などが[保護した失敗](minecraft.md#失敗しても続ける命令)を除く） |
| `mcvm.lang.NativeException` | ネイティブ関数から予期しない例外が出た |
| `mcvm.lang.ClassInitializationException` | クラスの初期化関数が失敗した。フィールド 1 に原因の例外を持つ |

組み込み例外クラスには、メッセージなしの `()` と、メッセージを取る `(T)` のコンストラクターがあります。
`vm.builtins.base` で基底クラスを、`vm.builtins[BuiltinExceptionKind.ARITHMETIC]` で各クラスを取れます。言語独自の例外は、基底クラスを親にして作ると、メッセージの扱いを引き継げます。

```kotlin
val myError = vm.createClass("example.MyError", parent = vm.builtins.base)
```

### バイトコードで例外を投げる・捕捉する

```kotlin
// safeDiv(I;I)I: 0 除算なら -1 を返す
main.createNormalFun("safeDiv(I;I)I", varSize = 2).apply {
    val start = createAnchor()
    val end = createAnchor()
    val handler = createAnchor()
    val entry = addExceptionHandler(start, end, handler)

    append(I.STORE); appendIndex(1)      // 引数は try の前に変数へ移しておく
    append(I.STORE); appendIndex(0)
    append(I.TRY); appendIndex(entry)    // この時点のスタックの位置を記録する
    placeAnchor(start)
    append(I.LOAD); appendIndex(0)
    append(I.LOAD); appendIndex(1)
    append(I.IDIV)                       // 0 除算なら ArithmeticException
    append(I.TRYEND); appendIndex(entry) // 記録を捨てる
    placeAnchor(end)
    append(I.RET)

    placeAnchor(handler)                 // 捕捉した例外が Object スタックに積まれている
    append(I.DROP_O)
    append(I.PUSH_4); appendConst4(-1)
    append(I.RET)
}
```

- `try $n` は、例外テーブルの `$n` 番のエントリーについて、8 種類のスタックの位置と、コマンドの文脈（source）の深さを記録します。範囲の前で実行してください。記録が無い状態でそのエントリーが例外を捕捉すると、不正コードになります。
- 範囲を抜けるとき（ジャンプで抜ける場合を含む）は `tryend $n` で記録を捨てます。関数から戻るときは、その関数の記録は自動で捨てられます。
- 例外を捕捉すると、スタックの位置を記録した時点まで戻し、例外オブジェクトを Object スタックに積んで、ジャンプ先へ移ります。
- コマンドの文脈も、記録した深さまで取り除きます。反復要素だけでなく、`pushSource` で積んだ文脈も対象です。反復の中の `try` の使い方は [例外と文脈の巻き戻し](minecraft.md#例外と文脈の巻き戻し) を見てください。
- 位置が重なるエントリーがある場合は、先に登録したエントリーが優先されます。内側の `try` から先に登録してください。
- 例外テーブルはすべての例外を捕捉します。クラスで振り分けるには、ジャンプ先で `isinst` を使い、対象でなければ `throw` で投げ直します。`throw` は発生位置を上書きするので、元の発生位置を残したいときは [発生位置を残して投げ直す](#発生位置を残して投げ直す) を見てください。
- 戻すのはスタックの位置だけで、値は戻りません。`try` の時点より下の値を範囲の中で取り出してから捕捉すると、その枠は参照型なら null、Int / Long なら不定になります。範囲の中では、`try` の時点より下の値を取り出さないでください。上の例では、引数を `try` の前に変数へ移しています。

例外を投げるには、例外オブジェクトを Object スタックに積んで `throw` を実行します。

```kotlin
// throw new mcvm.lang.Exception("something wrong")
append(I.STRING); appendIndex(addStringPool("something wrong"))
append(I.INIT)
appendIndex(addClassPool("^mcvm.lang.Exception"))
appendIndex(addSignaturePool("(T)"))
append(I.THROW)
```

### Kotlin で受け取る

関数の中で捕捉されなかった例外は、`McvmRuntimeException` として Kotlin に届きます。

```kotlin
try {
    vm.invokeStatic("main([T)")
} catch (e: McvmInstructionLimitException) {
    // 命令数の上限で打ち切られた
} catch (e: McvmRuntimeException) {
    println(e.message) // 例: "mcvm.lang.ArithmeticException: division by zero (at example.Main.div(I;I)I pc=0)"
}
```

| プロパティ | 内容 |
|------------|------|
| `message` | `<クラス名>: <メッセージ> (at <クラス名>.<シグネチャ> pc=<位置>)` の形の説明 |
| `exception` | 捕捉されなかった例外オブジェクト |
| `exceptionClassName` | 例外オブジェクトのクラス名 |
| `exceptionMessage` | 組み込み例外の基底の子孫ならメッセージ（フィールド 0） |
| `originFunction` / `originPc` | 例外が最初に起きた関数と命令の位置 |

## 命令数の上限

- `vm.instructionCount` は、いまの tick で実行した命令の数です。`vm.resetInstructionCount()` で 0 に戻せます。
- 上限に達すると `McvmInstructionLimitException`（`McvmRuntimeException` の子）を投げます。例外テーブルでは捕捉できず、Kotlin からの呼び出しまで戻ります。
- `vm.tickClock` に `McvmTickClock`（いまの tick 番号を返す関数）を設定すると、tick が変わったときに数を 0 に戻します。Minecraft のコマンドの文脈を積むと（[Minecraft との連携](minecraft.md)）、サーバーの tick を返すものが自動で設定されます。設定していないときは、Kotlin からの呼び出しのたびに 0 に戻ります。

## Kotlin から投げられる例外の一覧

| 例外 | 投げられる場面 |
|------|----------------|
| `IllegalStateException` | フェーズに合わない操作（確定前の実行、確定後の登録、2 回目の `confirm()`、確定前にクラスを指定する形の `throwException`）。文脈が積まれていない、または一番上が反復要素のときの `popSource` |
| `IllegalArgumentException` | `McvmConfig` の値が不正。`throwException` の拒否（MCrafty VM でない、別の VM のオブジェクト・クラス、組み込み例外の基底の子孫でないクラス、コンストラクターが無い。[例外を投げる](#例外を投げる) を参照） |
| `McvmDefinitionException` | 登録・確定での定義の誤り（`error` で種類がわかる）。`IllegalArgumentException` の子 |
| `McvmRuntimeException` | 実行中に捕捉されなかった例外、呼び出す関数が見つからないなど。実行中でないときの `throwException`（発生位置は不明） |
| `McvmInstructionLimitException` | 命令数の上限による打ち切り |
| `McvmModelException` | `McvmObject`・`McvmClass` の直接の操作（フィールドの範囲外、キャストの失敗など） |
| `McvmMemoryException` | スタックの直接の操作（空のスタックからの取り出し、溢れなど） |
