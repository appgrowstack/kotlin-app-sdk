# Support

In-app support for a small Android app: a contact form that attaches the context a developer needs
and help articles to search before writing. Requests go to a transport: a mail to you
(`MailSupportTransport`), or a support server that also brings the replies into the app.

The Kotlin side of [the Swift support](https://github.com/appgrowstack/swift-app-sdk/blob/main/docs/support.md): the same
transport, context, articles, search and words in nine languages.

## Features

- **Answers before the request.** `SupportCenter.suggestions` finds help articles that may already
  answer what the person is typing (`HelpSearch` works for Japanese and other languages without
  spaces)
- **Context attached.** App version, build, OS, device model, channel, subscription state, the
  screen the form came from, the recorded session, recent events (typed) and in-app campaigns
  shown. Nothing the person typed elsewhere in the app
- **Works on its own.** `MailSupportTransport` opens a mail to you with the context as readable
  lines below the text; `BundledHelpArticles` reads the articles shipped in the app
- **A transport decides the rest.** `SupportTransport` says what it can do (`capabilities`): with
  replies, the app lists the person's requests and `SupportState.unreadCount` gives the badge; with
  images, the form takes up to four screenshots
- **Nine languages built in.** `SupportStrings` has the screens' words in English, Japanese, Korean,
  Simplified and Traditional Chinese, Spanish, Brazilian Portuguese, German and French, the same as
  the Swift support. `SupportStrings.forLanguage` picks one
- **No Android dependency.** `support-core` is Kotlin/JVM (coroutines and kotlinx.serialization).
  The app opens the mail with its own `Intent`, passes the device (`SupportDevice`) and draws the
  screens in Compose from `SupportCenter.state`. Those screens are the app's, so the app puts its
  screen recorder's mark on the fields and messages (for `sessions-compose`, `Modifier.sessionMask()`)

## Quick Start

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

Main types.

| Type | What it is |
|---|---|
| `SupportCenter` | The state your screens read through `state`: the install's requests, help articles and unread replies |
| `SupportTransport` | Where a request goes: `MailSupportTransport` or a connector |
| `HelpArticleSource`, `HelpSearch`, `BundledHelpArticles` | Help articles to search before writing |
| `SupportContext`, `SupportDevice` | What is attached to every request |
| `SupportStrings` | The words of the screens in nine languages |
| `SupportSeenStore` | Which replies were read (`InMemorySupportSeenStore` for tests) |
