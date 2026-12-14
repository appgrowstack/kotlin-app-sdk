# Media

画像・Lottie・動画・音を、アプリの更新なしで替えられるようにする。アプリに入れた画像を戻り先にする。

[English](media.md)

アプリは `home.hero` のような論理の名前で読みます。SDKがカタログを読み、この端末に合う1つのファイル（見た目・グループ・国・言語・幅・形式）を選び、1回だけ取り、SHA-256を照らして端末に置きます。
合う物が無い時と取れない時は、アプリに入れた画像を出します。利用者には何も見せません。

## 機能

- **1つの名前に複数のファイル。** 名前ごとに、ライトとダーク・グループ・国・言語の候補を持てます。当たった条件の重さ（見た目8・グループ4・国2・言語1）の合計が一番大きい候補を選びます。同じなら上に書いた候補です
- **合う大きさと形式。** Android 12以上はAVIF、それより前はWebP。出す幅×画面の密度以上の一番小さい幅を選び、無ければ一番大きい物です
- **2回目の起動から速い。** カタログはETagと一緒に保存します。その起動の間は保存したカタログを使い、新しいカタログは次の起動から使います（入れた最初の起動だけはすぐ使います）。`prefetch` のキーはカタログを取った直後に取ります
- **端末に置く。** ファイルは `cacheDir/appgrowstack-media/` にSHA-256の名前で置きます。200MBを超えたら、カタログに無いファイルから古い順に消します
- **有料の人だけのファイル。** 期限の短い署名付きのURLで取ります。SDKがユーザーのトークンでURLをもらい、切れる直前まで使い回します
- **戻り先。** `MediaImage` は、ファイルが用意できるまでと合う物が無い時に、アプリに入れたdrawableの `media_<名前の . を _ に>`（`media_home_hero`）を出します
- **計測。** `media_failed` を、キー・理由・カタログのバージョンごとに1起動で1回だけアプリの計測に渡します。理由は `unknown_key`・`no_variant`・`download_failed`・`hash_mismatch`・`not_entitled`・`kind_mismatch`

## Quick Start

```kotlin
val media = stack.startMedia(
    cacheDir = context.cacheDir,
    filesDir = context.filesDir,
    avif = androidSupportsAvif,
    userToken = { session.userToken() },
    record = { failure -> analytics.track(failure.name, failure.params) },
)

@Composable
fun Home() {
    LaunchedEffect(Unit) { media.refresh() }
    MediaImage(name = "home.hero", modifier = Modifier.fillMaxWidth())
}

suspend fun playRain() {
    val file = media.file("sound.rain_premium", MediaKind.AUDIO).file ?: return
    player.play(file)
}
```

`refresh()` は起動時と前面に戻った時に呼びます。`MediaImage` は自分の幅を測り、ダークのテーマと画面の密度を読みます。

### Lottie・動画・音

`media.file(name, kind)` はファイルを全部取り、端末の `File` を返します。それをアプリで今使っている再生の仕組みに渡します。動画と音は保存し終えてから再生するので、署名付きのURLが切れても止まりません。

### AppGrowStackを使わない時

`media-core` はどの `MediaCatalogSource`・`MediaDownloader`・`MediaPrivateUrlSource` でも受けます。`MediaPicker.pick(entry, device)` は候補とファイルを選ぶだけの関数です。

## API

| 型 | すること |
|---|---|
| `MediaLibrary` | カタログを読んで保存する（`refresh()`）・先に取る・選ぶ（`pick`）・保存したファイルを返す（`cachedFile`）か取る（`file`）・保存を掃除する（`cleanUp()`）。`MediaLibrary.current` は `startMedia` が置いた物 |
| `MediaImage(name, modifier, fallback, contentDescription, contentScale)`（`media-compose`） | 画像のビュー。`fallback` の既定はdrawableの `MediaBundled.name(name)` |
| `androidSupportsAvif`（`media-compose`） | Android 12以上で `true` |
| `MediaResult` | `Ready(file)` か `Fallback(reason)` |
| `MediaFailure` | `key`・`reason`・`catalogVersion` を持つ `media_failed` |
| `MediaPicker`・`MediaDevice`・`MediaPick` | 候補とファイルの選び方 |
| `MediaCatalog`・`MediaEntry`・`MediaVariant`・`MediaFile` | カタログ |
| `MediaFileStore` | SHA-256の名前のファイルと200MBの上限 |
| `MediaBundled.name(key)` | アプリに入れる戻り先の名前 |
| `stack.startMedia(...)`（`media-appgrowstack`） | AppGrowStackのカタログ・取得・署名付きのURLを使うライブラリ |
