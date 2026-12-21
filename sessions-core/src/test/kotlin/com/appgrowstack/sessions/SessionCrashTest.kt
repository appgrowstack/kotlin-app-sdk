package com.appgrowstack.sessions

import com.appgrowstack.sessions.testing.DirectExecutor
import com.appgrowstack.sessions.testing.FakeSessionClock
import com.appgrowstack.sessions.testing.InMemorySessionStateStore
import com.appgrowstack.sessions.testing.RecordingSessionSink
import com.appgrowstack.sessions.testing.SequenceSessionIds
import com.appgrowstack.sessions.testing.test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionCrashTest {
    private val anrTrace = """
        ----- pid 4242 at 2026-12-13 10:00:00 -----
        Cmd line: com.example

        "Signal Catcher" daemon prio=10 tid=2 Runnable
          at java.lang.Thread.sleep(Native method)

        "main" prio=5 tid=1 Blocked
          | group="main" sCount=1 ucsCount=0 flags=1 obj=0x72c1e0b8 self=0xb400007a
          native: #00 pc 000000000004e0c8  /apex/com.android.runtime/lib64/bionic/libc.so (syscall+24)
          native: #01 pc 0000000000012340  /data/app/~~abc==/com.example-xyz/lib/arm64/libgame.so
          at com.example.store.Cart.total(Cart.kt:42)
          - waiting to lock <0x0d0b3f2c> (a java.lang.Object) held by thread 14
          at com.example.ui.CartScreen.render(CartScreen.kt:10)

        "worker" prio=5 tid=14 Runnable
          at com.example.store.Sync.run(Sync.kt:7)
    """.trimIndent()

    @Test
    fun aThrownErrorKeepsItsClassesAndFramesButNotItsMessage() {
        val root = IllegalStateException("user mail@example.com not found")
        root.stackTrace = arrayOf(StackTraceElement("com.example.store.Cart", "total", "Cart.kt", 42), StackTraceElement("android.os.Looper", "loop", null, -1))
        val outer = RuntimeException("Unable to start activity", root)
        val report = SessionCrashRules.fromThrowable(outer, 1000L, "ses_abcdefghijklmnopqrst")
        assertEquals("java.lang.RuntimeException", report.exception)
        assertEquals("java.lang.IllegalStateException", report.cause)
        assertEquals(listOf("com.example.store.Cart.total(Cart.kt:42)", "android.os.Looper.loop(Unknown Source)"), report.frames)
        assertFalse(SessionJson.encode(report.toJson()).contains("mail@example.com"))
        assertEquals(report, SessionCrashReport.fromJson(SessionJson.parse(SessionJson.encode(report.toJson())).let { it as Map<String, Any?> }))
    }

    @Test
    fun anAnrKeepsOnlyTheMainThreadFrames() {
        assertEquals(
            listOf("libc.so (syscall+24)", "libgame.so +0x12340", "com.example.store.Cart.total(Cart.kt:42)", "com.example.ui.CartScreen.render(CartScreen.kt:10)"),
            SessionCrashRules.anrMainFrames(anrTrace),
        )
        assertEquals(emptyList(), SessionCrashRules.anrMainFrames("no threads"))
    }

    @Test
    fun onlyNewCrashExitsAreSentAndAJavaCrashIsNotSentTwice() {
        val now = 10L * 24 * 3_600_000
        val exits = listOf(
            SessionCrashExitRecord("REASON_ANR", now - 1000, 0),
            SessionCrashExitRecord("REASON_CRASH", now - 2000, 0),
            SessionCrashExitRecord("REASON_USER_REQUESTED", now - 3000, 0),
            SessionCrashExitRecord("REASON_CRASH_NATIVE", now - 8L * 24 * 3_600_000, 11),
        )
        assertEquals(listOf("REASON_CRASH", "REASON_ANR"), SessionCrashRules.newExits(exits, null, now, javaCrashReported = false).map { it.reason })
        assertEquals(listOf("REASON_ANR"), SessionCrashRules.newExits(exits, null, now, javaCrashReported = true).map { it.reason })
        assertEquals(emptyList(), SessionCrashRules.newExits(exits, now - 1000, now, javaCrashReported = false))
        val native = SessionCrashRules.fromExit(exits[3])!!
        assertEquals(SessionCrashExit.CRASH_NATIVE, native.exit)
        assertEquals(11, native.signal)
        assertEquals(mapOf("exit" to "crash_native", "signal" to 11), SessionCrashRules.meta(native))
        assertEquals(4, SessionCrashRules.fromExit(exits[0].copy(trace = anrTrace))!!.frames.size)
    }

    @Test
    fun theFramesBecomeOneThreadFromTheTop() {
        val stack = SessionCrashRules.stack(listOf("a.B.c(B.kt:1)", "a.D.e(D.kt:2)"))
        assertEquals(
            """{"callStackPerThread":true,"callStacks":[{"callStackRootFrames":[{"subFrames":[{"symbol":"a.D.e(D.kt:2)"}],"symbol":"a.B.c(B.kt:1)"}],"threadAttributed":true}]}""",
            SessionJson.encode(stack),
        )
        assertEquals("""{"callStackPerThread":true,"callStacks":[{"callStackRootFrames":[],"threadAttributed":true}]}""", SessionJson.encode(SessionCrashRules.stack(emptyList())))
    }

    @Test
    fun theCrashBecomesADiagnosticOfTheInstall() {
        val clock = FakeSessionClock()
        val sessions = AppSessions(RecordingSessionSink(), { SessionDeviceInfo.test() }, InMemorySessionStateStore(), clock, SequenceSessionIds(), sender = DirectExecutor)
        sessions.start()
        val report = SessionCrashReport(SessionCrashExit.ANR, 5000L, frames = listOf("a.B.c(B.kt:1)"), appVersion = "3.3.0", build = "330")
        val d = sessions.crashDiagnostic(report, id = "dgn_abcdefghijklmnopqrst", appBinary = "com.example")
        assertEquals(SessionDiagnosticKind.CRASH, d.kind)
        assertEquals("3.3.0", d.appVersion)
        assertEquals(5000L, d.periodFrom)
        assertEquals(mapOf("exit" to "anr"), d.meta)
        val json = d.jsonText()
        assertTrue(json.contains("\"kind\":\"crash\""))
        assertTrue(json.contains("\"platform\":\"android\""))
        assertEquals(d, SessionDiagnostic.fromJson(SessionJson.parse(json) as Map<String, Any?>))
    }

    @Test
    fun theOutboxSendsOldestFirstAndKeepsWhatFailed() {
        val dir = Files.createTempDirectory("dgn").toFile()
        val clock = FakeSessionClock()
        val sent = mutableListOf<String>()
        var fail = true
        val outbox = SessionDiagnosticOutbox({ d -> if (fail) throw IOException("offline"); sent += d.id; SessionDiagnosticReply.STORED }, dir, clock = clock)
        val base = SessionDiagnostic("dgn_aaaaaaaaaaaaaaaaaaaa", SessionDiagnosticKind.CRASH, "i", SessionPlatform.ANDROID, "1.0.0", "1", "16", "Pixel 9", "0.0.0", null, 1, 1, stack = SessionCrashRules.stack(emptyList()))
        outbox.add(base)
        clock.advance(10)
        outbox.add(base.copy(id = "dgn_bbbbbbbbbbbbbbbbbbbb"))
        outbox.flush()
        assertEquals(listOf("dgn_aaaaaaaaaaaaaaaaaaaa", "dgn_bbbbbbbbbbbbbbbbbbbb"), outbox.waitingIds())
        fail = false
        outbox.flush()
        assertEquals(listOf("dgn_aaaaaaaaaaaaaaaaaaaa", "dgn_bbbbbbbbbbbbbbbbbbbb"), sent)
        assertTrue(outbox.waitingIds().isEmpty())
        dir.deleteRecursively()
    }

    @Test
    fun theCrashFileIsReadOnceAndTheSeenExitIsKept() {
        val dir = Files.createTempDirectory("crash").toFile()
        val store = SessionCrashStore(dir)
        assertNull(store.take())
        store.write(SessionCrashReport(SessionCrashExit.CRASH, 7L, exception = "java.lang.Error"))
        assertEquals("java.lang.Error", store.take()?.exception)
        assertNull(store.take())
        assertNull(store.seenUpToMs())
        store.markSeen(99)
        assertEquals(99L, store.seenUpToMs())
        dir.deleteRecursively()
    }

    private val report = SessionDiagnostic("dgn_aaaaaaaaaaaaaaaaaaaa", SessionDiagnosticKind.CRASH, "i", SessionPlatform.ANDROID, "1.0.0", "1", "16", "Pixel 9", "0.0.0", null, 1, 1, stack = SessionCrashRules.stack(emptyList()))

    @Test
    fun aReportBeingSentWhenTheAppDiedIsTriedOnceMoreThenDropped() {
        val dir = Files.createTempDirectory("dgn").toFile()
        val clock = FakeSessionClock()
        var received = 0
        fun launchThatDiesWhileSending() {
            val outbox = SessionDiagnosticOutbox({ received++; throw ThreadDeath() }, dir, clock = clock)
            runCatching { outbox.flush() }
        }
        SessionDiagnosticOutbox({ SessionDiagnosticReply.STORED }, dir, clock = clock).add(report)
        repeat(3) { launchThatDiesWhileSending() }
        assertEquals(2, received)
        assertEquals(emptyList(), File(dir, "sessions/diagnostics").list()!!.toList())
        dir.deleteRecursively()
    }

    @Test
    fun filesThatAreBrokenHugeOrWereBeingReadAreThrownAway() {
        val dir = Files.createTempDirectory("dgn").toFile()
        val clock = FakeSessionClock()
        val sent = mutableListOf<String>()
        val folder = File(dir, "sessions/diagnostics").apply { mkdirs() }
        val now = clock.nowMs()
        File(folder, "$now-empty.json").writeText("")
        File(folder, "$now-half.json").writeText(report.jsonText().take(80))
        File(folder, "$now-open.json").writeText("[".repeat(200_000))
        File(folder, "$now-huge.json").writeText(report.copy(appBinary = "x".repeat(300_000)).jsonText())
        File(folder, "$now-read.json.reading").writeText(report.jsonText())
        val outbox = SessionDiagnosticOutbox({ sent += it.id; SessionDiagnosticReply.STORED }, dir, clock = clock)
        outbox.add(report.copy(id = "dgn_gggggggggggggggggggg"))
        outbox.flush()
        assertEquals(listOf("dgn_gggggggggggggggggggg"), sent)
        assertEquals(emptyList(), folder.list()!!.toList())
        dir.deleteRecursively()
    }

    @Test
    fun aCrashFileThatWasBeingReadIsNotReadAgain() {
        val dir = Files.createTempDirectory("crash").toFile()
        val store = SessionCrashStore(dir)
        store.write(SessionCrashReport(SessionCrashExit.CRASH, 7L))
        val folder = File(dir, "sessions")
        assertTrue(File(folder, "crash.json").renameTo(File(folder, "crash.json.reading")))
        assertNull(store.take())
        assertEquals(emptyList(), folder.list()!!.toList())
        dir.deleteRecursively()
    }
}
