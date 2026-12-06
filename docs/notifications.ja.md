# 通知

通知の許可を求め、サインインしたアカウントに端末のプッシュのトークンを登録し、端末の中の通知を予約し、
開いたプッシュを知らせる。

[English](notifications.md)

## できること

- **許可。** `AndroidNotificationPermission`（`notifications-android`）は`not_determined`・`denied`・
  `authorized`を読み、Android 13から`POST_NOTIFICATIONS`を求める。`onCreate`で`attach(activity)`を呼ぶ
- **端末の登録。** `NotificationRegistration`は`DeviceRegistration`（トークン・時間帯・言語・アプリの
  バージョン・許可）を、渡した`send`で送る。送るのは何か変わった時だけで、サインインしている時だけ。
  `signOut()`はトークンの登録を外す。送れなかった時は次の`refresh()`でもう一度送る。トークンは渡した
  `fetchToken`（Firebase Messagingなど）と`didReceiveToken(token)`から受ける。JSON（`NotificationCodec.json`）は
  `"platform": "android"`を持ち、サーバーがFCMのトークンとAPNsのトークンを見分けられる
- **Firebase Cloud Messaging。** `FirebasePush`（`notifications-firebase`）は`FirebasePush.token()`でFCMの
  トークンを返す。`FirebasePush.install(...)`は`push`のチャンネルを作り、新しいトークンを
  `NotificationRegistration.didReceiveToken`に渡す。`FirebasePushService`は、アプリを開いている時に届いた
  プッシュを出し、プッシュの`data`（`send_id`・`route`）を開く画面のIntentに入れる。アプリを閉じている時に
  届いたプッシュは、Androidが同じチャンネルで出す。アプリには`google-services.json`とGoogle servicesの
  Gradleのプラグインが要る
- **ファイルに残す。** `FileRegistrationStore`と`FilePendingOpenStore`は一時のファイルに書いてから
  古いファイルに置き換える
- **端末の中の通知。** `AlarmLocalNotifications`は`replace(list)`で予定を全部入れ替え、それぞれの時刻の
  幅の中で出す。再起動・時刻の変更・アプリの更新の後に予定を入れ直す
- **開いたプッシュ。** `NotificationOpens`は開いたプッシュの`send_id`を知らせ、送れなかった物を
  20件まで残して`retryPending()`でもう一度送る。`notifications-appgrowstack`は`POST /v1/notify/opened`に送る

## はじめ方

```kotlin
class App : Application() {
    lateinit var permission: AndroidNotificationPermission
    lateinit var registration: NotificationRegistration
    lateinit var reminders: AlarmLocalNotifications

    override fun onCreate() {
        super.onCreate()
        permission = AndroidNotificationPermission(this)
        registration = NotificationRegistration(
            store = FileRegistrationStore(filesDir),
            context = { DeviceContext.current(BuildConfig.VERSION_NAME) },
            permission = permission,
            fetchToken = { FirebasePush.token() },
            send = { device -> api.registerDevice(device) },
            unregister = { token -> api.unregisterDevice(token) },
        )
        FirebasePush.install(this, registration, PushChannel(getString(R.string.push)), R.drawable.ic_stat_reminder) {
            Intent(this, MainActivity::class.java)
        }
        reminders = AlarmLocalNotifications.install(
            context = this,
            channel = LocalNotificationChannel("reminders", getString(R.string.reminders)),
            smallIcon = R.drawable.ic_stat_reminder,
            open = { Intent(this, MainActivity::class.java) },
        )
    }
}

lifecycleScope.launch {
    app.registration.signIn(session.uid)
    app.registration.requestAuthorization()
    app.reminders.replace(listOf(LocalNotification("habit-1", tomorrowAt9, "", "Time to read", route = "habit/1")))
}
```

## API

| 型 | すること |
|---|---|
| `NotificationAuthorization` | `NOT_DETERMINED`・`DENIED`・`AUTHORIZED`。`allowsDelivery` |
| `NotificationPermission` | `authorization()`と`request()`。Android用は`AndroidNotificationPermission` |
| `NotificationRegistration` | `signIn(account)`・`signOut()`・`forgetAccount()`・`refresh()`・`requestAuthorization()`・`didReceiveToken(token)` |
| `DeviceRegistration`・`DeviceContext` | 端末について送る物。`NotificationCodec.json(registration)`がJSONにする |
| `RegistrationStore` | `FileRegistrationStore`と`InMemoryRegistrationStore` |
| `LocalNotification`・`LocalNotificationScheduler` | 端末の中の通知と`replace(all)`。`AlarmLocalNotifications`と`RecordingLocalNotificationScheduler` |
| `NotificationOpen`・`PayloadKeys` | 開いた通知の`send_id`と`route`。`NotificationOpen.of(data)`と`intent.notificationOpen()` |
| `NotificationOpens` | 開いたことを知らせ、送れなかった物を残す（`FilePendingOpenStore`） |
| `FirebasePush`・`PushChannel`・`FirebasePushService`（`notifications-firebase`） | FCMのトークン・`push`のチャンネル・新しいトークンと、アプリを開いている時に届いたプッシュ |
| `stack.notificationOpens(store)`（`notifications-appgrowstack`） | `POST /v1/notify/opened`に送る`NotificationOpens` |
