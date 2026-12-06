# Support

小さなAndroidのアプリの中のサポート。開発者が答えるのに要る文脈を添える問い合わせのフォームと、書く前に探せるヘルプの記事。問い合わせは送り先（transport）へ行く。自分へのメール（`MailSupportTransport`）か、返事もアプリの中に持ってくるサポートのサーバー。

[English](support.md)

[Swiftの問い合わせ](https://github.com/appgrowstack/swift-app-sdk/blob/main/docs/support.ja.md)のKotlinの側。送り先・文脈・記事・検索・9つの言語の文言が同じ。

## できること

- **書く前に答える。** `SupportCenter.suggestions` が、入力の途中の文にもう答えているかもしれない記事を探す（`HelpSearch` は日本語のような空白の無い言葉も探せる）
- **文脈を添える。** アプリのバージョン・ビルド・OS・端末の機種・配布元・購読の状態・フォームを開いた画面・記録したセッション・直近の出来事（型のまま）・出したキャンペーン。アプリのほかの所で利用者が書いた文は入れない
- **単体で動く。** `MailSupportTransport` は本文の下に文脈を読める行で付けたメールを開く。`BundledHelpArticles` はアプリに同梱した記事を読む
- **残りはtransportが決める。** `SupportTransport` はできることを `capabilities` で返す。返事があれば、アプリは自分の問い合わせの一覧を出し、`SupportState.unreadCount` をバッジに使える。画像があれば、フォームはスクリーンショットを4枚まで受ける
- **9つの言語を入れてある。** `SupportStrings` に画面の文言を英語・日本語・韓国語・簡体字・繁体字・スペイン語・ブラジルのポルトガル語・ドイツ語・フランス語で持つ（Swiftの問い合わせと同じ）。`SupportStrings.forLanguage` が1つを選ぶ
- **Androidに依存しない。** `support-core` はKotlin/JVM（coroutinesとkotlinx.serialization）。メールはアプリの `Intent` で開き、端末はアプリが `SupportDevice` で渡し、画面はアプリのComposeが `SupportCenter.state` から表示する。画面はアプリの物なので、入力欄とメッセージに録画のマーク（`sessions-compose`なら `Modifier.sessionMask()`）を付けるのもアプリ

## はじめに

```kotlin
val support = SupportCenter(
    transport = MailSupportTransport("support@example.com") { uri ->
        runCatching { context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(uri))) }.isSuccess
    },
    articles = BundledHelpArticles.fromJson(assets.open("help.json").bufferedReader().use { it.readText() }),
    lang = "ja",
    context = { screen ->
        SupportContext.current(
            appVersion = BuildConfig.VERSION_NAME, build = BuildConfig.VERSION_CODE.toString(),
            device = SupportDevice(Build.VERSION.RELEASE, Build.MODEL),
            environment = AppEnvironment.current(context), isPremium = premium.isPremium, screen = screen,
        )
    },
)
val strings = SupportStrings.forLanguage(support.lang)

// in a composable
val state by support.state.collectAsState()
```

## API

主な型。

| 型 | 役割 |
|---|---|
| `SupportCenter` | アプリの画面が`state`で読む状態。そのインストールの問い合わせ・ヘルプの記事・未読の返事 |
| `SupportTransport` | 問い合わせの送り先。`MailSupportTransport`かコネクタ |
| `HelpArticleSource`・`HelpSearch`・`BundledHelpArticles` | 書く前に探すヘルプの記事 |
| `SupportContext`・`SupportDevice` | どの問い合わせにも付ける情報 |
| `SupportStrings` | 画面の文言。9つの言語 |
| `SupportSeenStore` | 読んだ返事（テストでは`InMemorySupportSeenStore`） |
