// Copyright 2026 Waclap
// SPDX-License-Identifier: Apache-2.0

package net.waclap.mcvm.minecraft

import net.minecraft.commands.CommandSourceStack
import net.waclap.mcvm.interpreter.Mcvm

/*
 * 利用者向けのコマンド実行文脈の API（要件 1.1–1.7, 1.10, 5.1–5.3, 5.6）。
 *
 * どの関数も VM の実行器と文脈スタックだけを扱い、VM の確定状態は参照・変更しないため、
 * `vm.confirm()` の前でも後でも同じに動く（1.10）。確定前の VM に `invokeStatic` / `run` を呼んだときの
 * `IllegalStateException` は捕捉・変換しない（5.6）。コマンドの実行には VM の既存の `Mcvm.run` を使う。
 *
 * 使用例（事前にクラス・関数を登録し、`vm.confirm()` で確定しておく）:
 * ```kotlin
 * vm.pushSource(source)
 * try {
 *     vm.invokeStatic("main([T)")
 * } catch (e: McvmRuntimeException) {
 *     source.sendFailure(Component.literal(e.message ?: "error"))
 * } finally {
 *     vm.popSource()
 * }
 * ```
 */

/**
 * [source] をこの VM の文脈スタックの一番上に積み、以後のコマンド実行に使う（要件 1.1, 1.3, 1.7）。
 *
 * 実行器が未設定なら、初回に [MinecraftCommandExecutor] を設置し、tick 取得手段も未設定なら設定する（1.7）。
 *
 * 固定コマンドの解析結果の再利用（vm-command-parse-cache 要件 7.1, 7.2）:
 * `rund` / `evald` / `runall` の固定のコマンド文字列は、解析結果を権限レベルごとに保持して再利用する。
 * 解析はバニラのデータパックの関数と同じく実行者に依存しない文脈で 1 回だけ行い、再利用のときは
 * 各コマンドの権限の条件を実行時の文脈で確かめ直す。保持は `/reload` とサーバーの停止で破棄され、件数には上限がある。
 * `run` / `eval` と Kotlin からの実行は毎回解析する。段階的な権限レベルを持たない文脈（mod の権限システムなど）と、
 * 実行者に依存しない文脈では解析できないコマンドも、毎回解析する。
 * 次の場合は毎回解析するときと挙動が変わりうるが、いずれもバニラのデータパックの関数の中で
 * 同じコマンドを使ったときと同じ扱いである。
 * 1. mod の引数が、解析時に権限以外の文脈の情報を読む場合（実行者に依存しないコンパイル用の文脈で解析される）。
 * 2. 同じ文字列が 2 通りに解釈でき、mod の権限以外の条件で枝が分かれる場合。
 * 3. 解析結果のオブジェクトを実行中に書き換える mod のコマンド（解析結果は実行の間で共有される）。
 * 4. コマンドツリーを置き換えずにコマンドを登録し直す mod（置き換え前の解析結果が残りうる）。
 *
 * @param source 積む文脈。
 * @throws IllegalStateException [MinecraftCommandExecutor] 以外の実行器が設定済みのとき。状態は変わらない（1.8）。
 */
fun Mcvm.pushSource(source: CommandSourceStack) {
    installSourceStack { MinecraftCommandExecutor() }.push(source)
}

/**
 * この VM の文脈スタックの一番上の文脈を取り除いて返す（要件 1.2）。
 *
 * 実行器は設置しない。
 *
 * @return 取り除いた文脈。
 * @throws IllegalStateException 文脈が 1 つも積まれていないとき（実行器が未設置・別の実行器のときを含む）。
 *   メッセージは空の文脈スタックの [McvmSourceStack.pop] と同じ。状態は変わらない（1.5）。
 */
fun Mcvm.popSource(): CommandSourceStack =
    // 未設置なら、設置せずに空の実行器で pop して同じ例外を投げる。
    (installedSourceStack<MinecraftCommandExecutor>() ?: MinecraftCommandExecutor()).pop()

/**
 * この VM の文脈スタックの一番上の文脈（要件 1.3, 1.4）。積まれていなければ null。実行器は設置しない。
 */
val Mcvm.currentSource: CommandSourceStack?
    get() = installedSourceStack<MinecraftCommandExecutor>()?.peek()

/**
 * この VM の文脈スタックに積まれている文脈の数（要件 1.4）。実行器が未設置なら 0。実行器は設置しない。
 */
val Mcvm.sourceDepth: Int
    get() = installedSourceStack<MinecraftCommandExecutor>()?.size ?: 0

/**
 * [source] を積んで [block] を実行し、例外で終わっても必ず取り除く（要件 1.6, 5.3, 5.6）。
 *
 * [block] から送出された例外（確定前の呼び出しの `IllegalStateException` を含む）は変換せずにそのまま届く。
 *
 * @param source 処理の間だけ積む文脈。
 * @param block この VM を受け取りとして実行する処理。
 * @return [block] の結果。
 * @throws IllegalStateException [MinecraftCommandExecutor] 以外の実行器が設定済みのとき（[block] は実行しない）。
 */
inline fun <R> Mcvm.withSource(source: CommandSourceStack, block: Mcvm.() -> R): R {
    pushSource(source)
    try {
        return block()
    } finally {
        popSource()
    }
}
