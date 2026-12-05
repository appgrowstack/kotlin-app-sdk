# Changelog

All notable changes to the SDK are listed here. Swift and Kotlin share one version.

## [Unreleased]

## [0.11.0] - 2026-12-05

### Added

- Sign-in. Swift: `Authentication`, `AuthenticationSession`, `AuthenticationUI`, `AuthenticationApple`, `AuthenticationGoogle`, `AuthenticationFirebase` (from swift-authentication 12.1.2 and swift-authentication-firebase 2.1.1, same API). Kotlin: `auth-core` and `auth-android` (package `com.appgrowstack.auth`). `SessionManager.signInWith(session)` switches to a session received another way. A name that does not resolve is `AuthError.Offline`.
- `sdk_start` event with `sdk` and `ms`: how long `AppGrowStack` took to start. Sent once when the screens connector is made. `AppGrowStack.startMs` holds the value.
- `screen_shown` has `prepare_ms`, `webview_ms`, `page_ms`, `bridge_ms` and `warm`, the same in Swift and Kotlin. Each `_ms` counts from the `register` call; a step that did not happen is `null`.
- The common catalog (version 4) has `screen_shown`, `screen_action`, `screen_closed`, `screen_failed` and `sdk_start` (`sent_by: sdk`), so the app's receiver takes them and passes them to appgrowstack.
- A campaign of type `screen` may have one variant: it is shown to everyone outside the holdout, with no experiment.

### Changed

- Swift reads campaigns of type `screen` from the set's `screen_campaigns`, as Kotlin does. A campaign of type `screen` in `campaigns`, or another type in `screen_campaigns`, is rejected as `invalid`. Events no longer decide campaigns of type `screen`.
- `screen_action` carries `screen`, `action` and the track props side by side (the envelope does not nest). It had `name` and a nested `props`. A track prop named `screen` or `action` is refused with `bad_track`.
- `screen_shown.ready_ms` counts from the `register` call in both languages.
- Swift: the screen loading, the 1.5 second timeout and the fallback chain are in `RemoteScreenOpener` and `RemoteScreenRun` (ScreensCore). `RemoteScreenSession`, `RemoteScreenBundles.bundle(sha256:)` and `storedHash(of:)` are gone; use `stored(sha256:)`, which reads and hashes the bundle off the main actor. `RemoteScreenSelection.choose` takes `stored:` (`RemoteScreenStoredHash`).
- Kotlin: the loading loop is `RemoteScreens.load`, which returns a `ScreenRun`. `ScreenPlan.products` is a `Deferred`, so the page loads while the prices load; `context` waits for them. `ScreenPlan.startedAt` is `registeredAtMs`. `RemoteScreens.elapsed` is gone. `ScreenWebViews.take` takes the insets.
- Kotlin: `SessionMarks.Kind` and `SessionMarks.Placed` moved to sessions-core as `SessionViewMarkKind` and `SessionMarkBoard.Placed`, and `SessionMarks.masks` returns `SessionRect`.

## [0.10.0]

### Changed

- The SDK is one package per language with one version. Swift: `https://github.com/appgrowstack/swift-app-sdk` with every product. Kotlin: `com.github.appgrowstack.kotlin-app-sdk:<module>` with every module. The per-feature packages and their versions are gone; replace each of them with the product or module of the same name.
- The connectors no longer use SwiftPM traits. Add the connector product you use.
- Every `version` constant reports the SDK version.
