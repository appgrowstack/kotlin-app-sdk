# Sessions

Records what people do inside an Android app, one session at a time: screens, taps, rage taps, dead taps, quick backs, scroll depth, hangs and how each session ended, and, when you want it, a recording of the screen with private parts painted over.

English | [Japanese](sessions.ja.md)

## Features

- **Sessions split the usual way.** The first activity of a launch starts one, and so does coming back after 30 minutes in the background. A process that shows nothing (a notification, a widget, WorkManager, an alarm) starts none. The first session's `start` carries `first: true`: the first session this SDK records on the device, which is also true for someone who used the app before an update brought the SDK. Tell new people by the app's own first-open event
- **Time in the front.** `background` and `end` carry `foreground_ms`, the time the session spent in the front, so a session left in the background is not counted as long. What a job in the background records more than 30 minutes after the app went there does not join the session
- **Screens from your analytics events.** `screen_viewed` moves to its screen. Going back to the screen under the current one is a `pop`, recorded with `back` and, within 2 seconds of entering, `quick_back`. The back key is noted as the `via`. A screen the app closes itself (a sheet that closes once a long press is done) is not a quick back when the app calls `noteDismissByApp()` right before
- **Taps without touching your touches.** Taps are read through `Window.Callback` on every activity's window, and every touch and key goes on to the app unchanged. Positions are 0–10000 of the window. `Modifier.sessionTarget("…")` names an element
- **Rage taps.** Three or more taps within 1 second and 30 dp of the first
- **Scroll depth.** `Modifier.sessionScroll(state, "…")` for a `verticalScroll` or a `LazyColumn`
- **How it ended.** `ApplicationExitInfo` from API 30, the SDK's crash handler before it, and a watchdog thread for hangs, decided at the next launch
- **Why it crashed.** When the sink's `diagnosticSink()` returns one (`stack.sessionSink()`), the previous run's crash is sent at the next launch as a `crash` diagnostic. A Java or Kotlin exception is written by the handler: the exception class, the root cause's class and up to 64 of its frames, never the message. From API 30, `ApplicationExitInfo` adds ANRs (the main thread's frames from the ANR trace) and native crashes (the signal). `meta.exit` is `crash`, `crash_native` or `anr`. Each exit is sent once. A saved report that ended the app while it was being read is deleted at the next launch without being read, and one that was being sent is tried once more
- **Cannot keep the app from starting.** The capture saves a mark when it starts and removes it 5 seconds later. When the app ends before that twice in a row in the same version of the app and of the SDK, nothing is captured (sessions, recording, diagnostics) until the app is updated, and the system log says so. The app does nothing for this. Leaving the app removes the mark at once
- **Your app's events, kept carefully.** Events of the shared catalog keep their values; your own events keep only the properties you list in `keepProps`.
- **Survives restarts and no network.** What is not sent yet is kept and sent later with the same `seq`, so the receiver can drop duplicates
- **Same rules as iOS.** `SessionRules` gives the same answers as the Swift `SessionsCore` on the shared tables
- **A screen recording that hides what you mark.** `PixelCopy` of the window at most once a second, painted black before it is shrunk to 1 dp = 1 px and kept as WebP. Only `Modifier.sessionMask()` and password fields are painted (`SessionMaskMode.MARKED`, the only mode); everything else is shown, so mark what people write. Surface and texture views are painted whole. A frame that cannot be painted is dropped
- **Sent only when it is worth it.** The server's answer decides: `RECORD` sends every segment, `BUFFER` keeps the last 60 seconds on the device and sends them, and what follows, once a session meets a priority condition (rage or dead taps, a hang, a crash, a ticket, a paywall closed without buying…), `NONE` takes nothing. Segments go on an unmetered network, a priority session's also on a metered one up to 3 MB a day
- **Light on the device.** Frames that hold the main thread are spaced out and the session's recording stops when frames keep holding it too long. No frames while a finger is down, while a list still scrolls, in battery saver, when hot, or under 20% and not charging. A frame that looks like the last one keeps no image. The folder has a size and age limit
- **Few dependencies.** `sessions-core` uses Kotlin's standard library only; `sessions-compose` adds the Android SDK and Compose ui and foundation

The light record keeps no pixels; the recording does only with `AppSessions(replay = …)`. A screen marked `Modifier.sessionNoCapture()` keeps the recording blank while it is shown and while it lies under the shown screen (a screen pushed on it with Navigation Compose), until it is popped. While a dialog, a `ModalBottomSheet` or anything else takes the window's focus, the recording is blank too. `SessionCapture.blankReason(window, sessions, noCaptureScreens)` gives the reason a frame taken now would be blank.

### Naming what was tapped

A tap takes the name of the smallest `Modifier.sessionTarget("…")` under the finger. The name is taken when the finger goes down, so a long press is named like a short tap even when it opens a sheet. A `Dialog` or a `Popup` is a window of its own, so a row under it never names a tap on it. A layer drawn over the screen in the same window (a dialog, an onboarding page or a picker laid on top in a `Box`) goes in `SessionLayer { }`, sized as the part of the screen it covers. While a layer is under the finger, only the targets inside it count; a tap on the layer where none of them is has no name, instead of the name of the row under it:

```kotlin
Box {
    HabitList()   // rows marked Modifier.sessionTarget("habit_row")
    if (showTerms) {
        SessionLayer(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.3f))) {
            TermsDialog()   // its button marked Modifier.sessionTarget("terms_agree")
        }
    }
}
```

### Screens the app closes itself

When a screen closes itself after the person's action, call `noteDismissByApp()` right before closing it:

```kotlin
Modifier.combinedClickable(onClick = {}, onLongClick = {
    store.achieve(habit)
    AppSessions.current?.noteDismissByApp()  // the sheet closes itself: not a quick back
    onDismiss()
})
```

### Where the records go

`AppSessions` hands each batch to a `SessionSink`, on its own sending thread:

| Sink | What it does |
|---|---|
| `FileSessionSink` | One JSON line per batch in a file per session, oldest removed past a size limit. `files()` for a tester screen to share |
| `DebugSessionSink` | The last batches in memory (`batches`), each also printed |
| your own | `fun send(batch: SessionBatch): SessionSinkReply`. Throw to keep the batch for later; answer `SessionSinkReply.Disabled` to stop the session |

The recording's segments (`.agsr`: a JSON header and the images, `SessionReplaySegment`) wait in `<directory>/sessions/replay/<session_id>/<seq>.agsr` and go to the `SessionReplaySink` of `SessionReplayRecorder`: `fun upload(segment: SessionReplayUpload): SessionReplayUploadReply`. Answer `UPLOADED` or `REJECTED` to remove the segment, `FORBIDDEN` to remove the session's, or throw to send it again later. The `uploadToken` the first answer carried (`SessionSinkReply.Accepted.uploadToken`) is kept with the session across launches and goes with each segment; `sessions.uploadToken(sessionId)` reads it.

A live view opens when an answer carries `live`, through the `SessionLiveTransport` you pass as `AppSessions(liveTransport = …)` (the SDK has no WebSocket of its own; wrap your client, OkHttp's for one).

### Testing

`sessions-core` runs on the JVM, so the app's headless tests can use it. Test doubles are in `com.appgrowstack.sessions.testing`.

## Quick Start

```kotlin
import android.app.Application
import com.appgrowstack.sessions.AppSessions
import com.appgrowstack.sessions.FileSessionSink
import com.appgrowstack.sessions.FileSessionStateStore
import com.appgrowstack.sessions.SessionDeviceInfo
import com.appgrowstack.sessions.SessionReplayRecorder
import com.appgrowstack.sessions.SessionValue
import com.appgrowstack.sessions.compose.SessionCapture
import com.appgrowstack.sessions.compose.SessionReplayOptions
import com.appgrowstack.sessions.compose.current

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val store = FileSessionStateStore(noBackupFilesDir)
        val sessions = AppSessions(
            sink = FileSessionSink(noBackupFilesDir), // keep the records on the device
            deviceInfo = { SessionDeviceInfo.current(this, environment = AppEnvironment.current(this)) },
            store = store,
            // optional: the recording, with where its segments go
            replay = SessionReplayRecorder(noBackupFilesDir, sink = mySegmentSink),
        )
        SessionCapture.install(this, sessions, store, replayOptions = SessionReplayOptions()) // the first activity starts the session
        sessions.observe("screen_viewed", mapOf("screen" to SessionValue.Text("home")))
    }
}
```

### Connecting to a server

This feature works on its own. To connect it to an AppGrowStack server, add the matching connector module from [AppGrowStack connectors](appgrowstack.md) instead of wiring a server here.

## API

Main types.

| Type | What it is |
|---|---|
| `AppSessions` | The light record. Feed it the lifecycle, screens, taps, scrolls and your events; it hands batches to a `SessionSink` |
| `SessionCapture` (`sessions-compose`) | Feeds an `AppSessions` from Android and starts the recording |
| `Modifier.sessionTarget`, `sessionLayer`, `sessionScroll`, `sessionMask`, `sessionNoCapture` (`sessions-compose`) | Marks on your composables |
| `SessionSink`, `SessionReplaySink`, `SessionLiveTransport` | Where batches, recording segments and the live view go. `FileSessionSink` and `DebugSessionSink` need nothing else |
| `SessionStateStore`, `SessionClock`, `SessionIdGenerator` | Ports for state between launches (`FileSessionStateStore`), time and ids |
| `SessionRules`, `SessionMarkRules` | The record's rules as pure functions, and which events become marks |
| Test doubles | `FakeSessionClock`, `SequenceSessionIds`, `InMemorySessionStateStore`, `RecordingSessionSink`, `RecordingSessionReplaySink` and `RecordingLiveTransport` |
