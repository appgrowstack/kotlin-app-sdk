# AppGrowStackのコネクタ

SDKの機能をAppGrowStackのサーバーにつなぐ。使う機能のコネクタのモジュールだけを足す。

[English](appgrowstack.md)

SDKの機能はどれも単体で動きます。コネクタはAppGrowStackのサーバーとやり取りする所だけを足します。`appgrowstack-core` の値の `AppGrowStack` が1つと、機能ごとのコネクタのモジュールです。

## 機能

- **つなぐ値は1つ。** `AppGrowStack` に公開キー・環境・install id・アプリの時計を1回渡すと、どのコネクタのモジュールもそこから読みます
- **機能ごとにモジュールが1つ。** 使う機能のコネクタのモジュールだけを足します。どのモジュールも自分の機能のモジュールだけを取り込みます
- **共通の情報。** install idの小文字への揃えは1か所で行い、初回の日付は知っている中で一番早い物にします。`storage` は必ず渡します。`FileAppGrowStackStorage(context.filesDir)` を渡すと、初回の日付・端末のid・本人が起動をまたいで残ります（一時のファイルに書いてから古いファイルに置き換えます）。`clock` の既定は端末のタイムゾーンで、キャンペーンと設定が日と時刻を数えるのに使います
- **環境。** `AppGrowStackServer.Production`・`Staging`・`Local(baseUrl)`。どのリクエストにも公開キーと `AppGrowStack-Client` のヘッダーを付けます
- **本人の端末。**どのリクエストにも`AppGrowStack-Device`（`stack.deviceHash`）と`AppGrowStack-Install`（install id）のヘッダーも付けます。appgrowstackはこれで本人の端末を数から外し、利用者だけを数えます。`deviceId`に`Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID)`を渡します。同じ署名のキーで入れ直しても、アカウントを作り直しても変わりません。送るのは`sha256(公開キー+ ":" +端末のid)`だけで、端末のidそのものは端末の外に出ません。本人は、appgrowstackのconsoleの本人のリンク（`https://<製品のドメイン>/app/owner-claim/<token>`）をその端末で開き、端末に1回だけマークを付けます。アプリはApp Linksで受けたURLを`stack.claimOwner(url)`（suspend）に渡します。tokenを1回送り、サーバーが受けたら`true`を返します。本人のリンクとアプリのリンクの見分けは`AppGrowStackOwnerClaim.token(url)`でします。`deviceId`を渡さなければ、乱数を`AppGrowStackStorage.deviceId`に置きます（そのときは入れ直すと変わります）
- **答えの読み方は1つの表。** `AppGrowStackAnswer` がどのコネクタでも同じに読みます。2xxは終わり、401・403・408・429・5xxは後で再送し、ほかの4xxは捨てます
- **署名した組。** `AppGrowStack(signingKeys = …)`はEd25519の公開キーを2つまで受けます。`stack.setVerifier`をキャンペーンと設定の`verify`に渡すと、`signature`の合わない組は使いません
- **群れと値段の段階。** `stack.segments.refreshIfStale()`が`GET /v1/people/me/segments`を1時間に1回まで読みます。`ids()`はキャンペーンと設定の`segments = …`に、`priceTier()`は組の`pricing`からOfferingを選ぶのに使います。値段の段階が実験で決まったとき（`price_experiment`）、`priceExposure(setVersion)`が`experiment_exposed`（surface `price`・key `pricing.tier`）を起動ごとに1回返します。`remoteScreens`は、その値段のペイウォールを出した時に送ります
- **Kotlin/JVMだけ。** Androidに依存しないので、headlessのテストからJVMでコネクタを動かせます

### コネクタ

| モジュール | 機能 | 足す物 |
|---|---|---|
| `appgrowstack-core` | なし | `AppGrowStack`・`AppGrowStackApp`・`AppGrowStackServer`・`AppGrowStackStorage`・`FileAppGrowStackStorage` |
| `campaign-appgrowstack` | キャンペーン | `stack.campaignSource(fallback)`: 組をサーバーから取る（ETag・304）。最初の取得が通るまでは同梱した組を使う。`stack.campaignContext`: 初めて見た日を入れたエンジンの文脈。`config.campaignParams()`: エンジンの`params`。キャンペーンの`{ "param": "<key>" }`を設定から読む |
| `links-appgrowstack` | リンク | `stack.attributionResolver()`: 入れた人の流入元をサーバーで決める（`POST /v1/links/attributions`）。`stack.attributionReporter(storage, installReferrer)`: install id・バージョン・`firstSeenAt` を渡した `AttributionReporter`。sandboxのビルドでは `null` |
| `media-appgrowstack` | メディア | `stack.startMedia(cacheDir, filesDir, avif, ...)`: カタログを読み（`GET /v1/media/catalogs/:key`。ETag・環境・答えの頭 `AppGrowStack-Country`）、公開の物はカタログの `base_url` から、有料の物は署名付きのURL（`POST /v1/media/private-urls`。ユーザーのトークンは頭 `AppGrowStack-User`）で取る `MediaLibrary`。stackの `signingKeys` と署名が合わないカタログを捨てる |
| `notices-appgrowstack` | お知らせ | `stack.noticeSource()`: このインストールの言語・OS・アプリのバージョンに合うお知らせを取り（`GET /v1/notices`）、既読にする（`POST /v1/notices/read`） |
| `notifications-appgrowstack` | 通知 | `stack.notificationOpens(store)`: 開いたプッシュの `send_id` を知らせ（`POST /v1/notify/opened`）、サーバーが後でと答えた物を残す。`stack.notificationOpenReporter()` は1件を送る |
| `support-appgrowstack` | 問い合わせ | `stack.supportTransport(uid, tokens)`: 問い合わせ・スクリーンショット・オーナーのトークンで読む返事・ヘルプの記事（`/v1/support/*`）と、アンケートや意見の画面で書いた文を送る `sendFeedback(text, campaign, choice, context, lang)`（`POST /v1/support/feedback`）。`stack.supportContext(device)`: つなぐ型の直近の記録を添えた文脈 |
| `sessions-appgrowstack` | 行動の記録 | `stack.sessionSink()`: 軽い記録のバッチを送る `SessionSink`（`POST /v1/sessions/batches`）。サーバーが決めたリプレイの要否・残すプロパティ・`upload_token`・ライブの誘いを返す。`stack.sessionReplaySink()`: 録画の塊を送る `SessionReplaySink`（`PUT /v1/sessions/<session_id>/segments/<seq>`）。`sessionEventProps(sessions)`: 計測の出来事のpropsに足す `session_id` と `screen`。サーバーが出来事とセッションをつなぐ |
| `config-appgrowstack` | リモートの設定 | `stack.configSource()`: 設定の組をサーバーから取る（`GET /v1/config/sets/<public key>`・ETag・304）。`stack.configFacts()`: 規則に使う端末の値。`stack.configAssignment()`: 案を決めるid（ANDROID_ID、無ければインストールのid）とその元 |
| `screens-appgrowstack` | キャンペーン・リモートの画面 | `stack.remoteScreens(engine, placements, store, directory, record, actions, urlHosts, onAction, config)`: `screen`のキャンペーンで決める遠隔の画面。組の`pricing`がその人の値段の段階に当てたOfferingを売る。`screen_shown`の前に、画面のパラメーターと値段の段階の露出を送る。`screens.prefetch(engine, stack.screenBundleSource())`: 組のバンドルをsha256で先に取る（`GET /v1/screens/bundles/<public key>/<sha256>`） |

## はじめに

```kotlin
import android.provider.Settings
import com.appgrowstack.campaign.BundledCampaignSetFetcher
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.environment.android.current
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.campaign.campaignSource
import com.appgrowstack.stack.config.configSource
import com.appgrowstack.stack.sessions.sessionReplaySink
import com.appgrowstack.stack.sessions.sessionSink

val stack = AppGrowStack(
    publicKey = "pk_…",
    server = AppGrowStackServer.Production,
    installId = installId,                // the id your analytics uses for this install
    deviceId = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID),
    storage = FileAppGrowStackStorage(filesDir),
    app = AppGrowStackApp(
        version = BuildConfig.VERSION_NAME,
        build = BuildConfig.VERSION_CODE.toString(),
        environment = AppEnvironment.current(this, playTest = BuildConfig.PLAY_TEST),
        lang = "en",
    ),
)

// campaign-appgrowstack: pass it as CampaignEngine(fetcher = …)
val fetcher = stack.campaignSource(
    fallback = BundledCampaignSetFetcher { assets.open("campaigns.json").bufferedReader().use { it.readText() } },
)

// sessions-appgrowstack: pass it as AppSessions(sink = …), and the recording's as SessionReplayRecorder(sink = …)
val sink = stack.sessionSink()
val replaySink = stack.sessionReplaySink()

// config-appgrowstack: pass it as RemoteConfigValues(source = …)
val source = stack.configSource()
```

## API

主な型。

| 型 | 役割 |
|---|---|
| `AppGrowStack` | どのコネクタのモジュールも読む1つの値。公開キー・環境・install id・時計・端末のハッシュ・`segments`・`setVerifier` |
| `AppGrowStackServer`・`AppGrowStackApp` | どのサーバーとやり取りするかと、コネクタが伝えるビルド |
| `AppGrowStackStorage` | 起動をまたいで持つ物。`FileAppGrowStackStorage`はファイルに持つ。`MemoryAppGrowStackStorage`はテスト用 |
| `AppGrowStackHttp` | コネクタの要求を送る（既定は`UrlConnectionAppGrowStackHttp`）。テストではフェイクを渡す |
| `AppGrowStackAnswer` | どのコネクタも答えの状態をこの表で読む |
| コネクタの型 | `AppGrowStackCampaignSetFetcher`・`AppGrowStackConfigSetSource`・`AppGrowStackAttributionResolver`・`AppGrowStackSessionSink`・`AppGrowStackReplaySink`・`AppGrowStackSupportTransport`・`AppGrowStackScreenBundleSource`・`AppGrowStackNotificationOpenReporter`。上の表の`stack.…`で作る |
