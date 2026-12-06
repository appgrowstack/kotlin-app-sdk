# Notifications

Ask for the notification permission, register the device's push token for the signed-in account,
schedule local notifications and report opened pushes.

[Japanese](notifications.ja.md)

## Features

- **Permission.** `AndroidNotificationPermission` (`notifications-android`) reads
  `not_determined`, `denied` or `authorized` and asks for `POST_NOTIFICATIONS` on Android 13 and
  later. Call `attach(activity)` in `onCreate`
- **Device registration.** `NotificationRegistration` sends a `DeviceRegistration` (token, time zone,
  locale, app version, permission) through the `send` you pass, only when something changed, and
  only for a signed-in account. `signOut()` unregisters the token. A failed send is tried again on
  the next `refresh()`. The token comes from the `fetchToken` you pass (for example Firebase
  Messaging) and from `didReceiveToken(token)`. The JSON (`NotificationCodec.json`) carries
  `"platform": "android"` so the server can tell an FCM token from an APNs token
- **Firebase Cloud Messaging.** `FirebasePush` (`notifications-firebase`) gives the FCM token with
  `FirebasePush.token()`. `FirebasePush.install(...)` makes the `push` channel and hands new tokens to
  `NotificationRegistration.didReceiveToken`. Its `FirebasePushService` shows a push that arrives while
  the app is open, with the push's `data` (`send_id`, `route`) as extras of the intent it opens. A push
  that arrives while the app is closed is shown by Android on the same channel. The app needs
  `google-services.json` and the Google services Gradle plugin
- **Kept in a file.** `FileRegistrationStore` and `FilePendingOpenStore` write a temporary file and
  move it over the old one
- **Local notifications.** `AlarmLocalNotifications` replaces the whole schedule with
  `replace(list)`, posts each at its time in a window, and arms them again after a reboot, a time
  change or an app update
- **Opened pushes.** `NotificationOpens` reports the `send_id` of an opened push and keeps the ones
  that could not be sent (20 at most) for `retryPending()`. `notifications-appgrowstack` sends them
  to `POST /v1/notify/opened`

## Quick Start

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

| Type | What it does |
|---|---|
| `NotificationAuthorization` | `NOT_DETERMINED`, `DENIED`, `AUTHORIZED`. `allowsDelivery` |
| `NotificationPermission` | `authorization()` and `request()`. `AndroidNotificationPermission` is the Android one |
| `NotificationRegistration` | `signIn(account)`, `signOut()`, `forgetAccount()`, `refresh()`, `requestAuthorization()`, `didReceiveToken(token)` |
| `DeviceRegistration`, `DeviceContext` | What is sent for the device. `NotificationCodec.json(registration)` gives the JSON |
| `RegistrationStore` | `FileRegistrationStore` and `InMemoryRegistrationStore` |
| `LocalNotification`, `LocalNotificationScheduler` | A local notification and `replace(all)`. `AlarmLocalNotifications` and `RecordingLocalNotificationScheduler` |
| `NotificationOpen`, `PayloadKeys` | The `send_id` and `route` of an opened notification. `NotificationOpen.of(data)` and `intent.notificationOpen()` |
| `NotificationOpens` | Reports opens and keeps the failed ones (`FilePendingOpenStore`) |
| `FirebasePush`, `PushChannel`, `FirebasePushService` (`notifications-firebase`) | The FCM token, the `push` channel, new tokens and pushes that arrive while the app is open |
| `stack.notificationOpens(store)` (`notifications-appgrowstack`) | `NotificationOpens` that sends to `POST /v1/notify/opened` |
