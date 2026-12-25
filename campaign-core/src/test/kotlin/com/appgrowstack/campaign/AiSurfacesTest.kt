package com.appgrowstack.campaign

import com.appgrowstack.campaign.testing.FakeAiSurfaceSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.file.Files
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AiSurfacesTest {
    private val sha = "a".repeat(64)
    private val source = FakeAiSurfaceSource(token = { "first-token" })
    private val storage = MemoryAiSurfaceStorage()
    private val spec = AiSurfaceSpec("home_week", listOf("achieved_count", "habit_name"), listOf("habit_name", "friend"))
    private val request = request(5)

    private fun request(count: Int, lang: String = "ja") =
        spec.request(lang, mapOf("achieved_count" to JsonPrimitive(count), "habit_name" to JsonPrimitive("朝の散歩"), "other" to JsonPrimitive(1)))

    private fun TestScope.surfaces() = AiSurfaces(source, storage, backgroundScope)

    private fun AiSurfaceReading.state() = progress.value.content.state

    private suspend fun stall(collector: FlowCollector<ByteArray>) {
        collector.emit((FakeAiSurfaceSource.STARTED + FakeAiSurfaceSource.FIRST).toByteArray())
        awaitCancellation()
    }

    @Test
    fun aPrivateValueIsNeverSentOnlyItsName() {
        assertEquals("""{"task":"home_week","input":{"lang":"ja","facts":{"achieved_count":5},"private":["habit_name"]}}""", request.toJson().toString())
        assertEquals(emptySet(), spec.request("ja", mapOf("habit_name" to JsonNull)).privateNames)
    }

    @Test
    fun aFinishedSurfaceIsKeptAndNotAskedForAgain() = runTest {
        assertTrue(surfaces().prepare(sha, request))
        val reading = surfaces().open(sha, request)
        runCurrent()
        assertEquals(AiSurfaceState.DONE, reading.state())
        assertEquals(2, reading.progress.value.content.operations.size)
        assertEquals(FakeAiSurfaceSource.CALL, reading.progress.value.call)
        assertEquals(1, source.asked.size)
        assertTrue(surfaces().prepare("b".repeat(64), request))
        assertTrue(surfaces().prepare(sha, request(6)))
        assertTrue(surfaces().prepare(sha, request(5, "en")))
        assertEquals(4, source.asked.size)
    }

    @Test
    fun theSameSurfaceIsAskedForOnceAtATimeAndStopsWithItsLastReader() = runTest {
        source.answer = { stall(this) }
        val surfaces = surfaces()
        val first = surfaces.open(sha, request)
        val second = surfaces.open(sha, request)
        runCurrent()
        assertEquals(1, source.asked.size)
        assertEquals(listOf(1, 1), listOf(first, second).map { it.progress.value.content.operations.size })
        first.stop()
        runCurrent()
        assertEquals(1, source.openCount)
        second.stop()
        runCurrent()
        assertEquals(0, source.openCount)
        assertEquals(AiSurfaceState.LIVE, second.state())
        assertNull(storage.load())
        surfaces.open(sha, request)
        runCurrent()
        assertEquals(2, source.asked.size)
    }

    @Test
    fun itGivesUpAfterTwentySeconds() = runTest {
        source.answer = { stall(this) }
        val reading = surfaces().open(sha, request)
        advanceTimeBy(AiSurfaces.TIMEOUT_MILLIS)
        assertEquals(AiSurfaceState.LIVE, reading.state())
        runCurrent()
        assertEquals(AiSurfaceState.FAILED, reading.state())
        assertEquals(0, source.openCount)
        assertNull(storage.load())
    }

    @Test
    fun aTokenThatNeverComesAlsoGivesUp() = runTest {
        source.token = { suspendCoroutine { } }
        assertFalse(surfaces().prepare(sha, request))
        assertEquals(AiSurfaces.TIMEOUT_MILLIS, currentTime)
        assertEquals(0, source.asked.size)
    }

    @Test
    fun everyFailureIsFailedAndNothingIsKept() = runTest {
        val answers: List<suspend FlowCollector<ByteArray>.(AiSurfaceRequest) -> Unit> = listOf(
            { throw IOException("offline") },
            { throw CancellationException("from the app") },
            { emit((FakeAiSurfaceSource.STARTED + FakeAiSurfaceSource.FIRST).toByteArray()) },
            { emit("data: {\"type\":\"RUN_ERROR\"}\n\n".toByteArray()); awaitCancellation() },
        )
        for (answer in answers) {
            source.answer = answer
            assertFalse(surfaces().prepare(sha, request))
        }
        for (token in listOf<suspend () -> String?>({ null }, { "" }, { throw IOException("offline") }, { throw CancellationException("from the app") })) {
            source.token = token
            assertFalse(surfaces().prepare(sha, request))
        }
        assertEquals(answers.size, source.asked.size)
        assertEquals(0, currentTime)
        assertNull(storage.load())
    }

    @Test
    fun aNewTokenOfTheSamePersonAsksForNothing() = runTest {
        assertTrue(surfaces().prepare(sha, request))
        val kept = assertNotNull(storage.load())
        assertFalse("first-token" in kept)
        for (token in listOf<suspend () -> String?>({ "second-token" }, { null }, { throw IOException("offline") })) {
            source.token = token
            assertTrue(surfaces().prepare(sha, request))
        }
        assertEquals(1, source.asked.size)
        assertEquals(kept, storage.load())
        source.token = { "second-token" }
        assertTrue(surfaces().prepare(sha, request(6)))
        assertEquals(listOf("first-token", "second-token"), source.tokens)
    }

    @Test
    fun aNewTokenDoesNotStopTheSamePersonsReader() = runTest {
        source.answer = { stall(this) }
        val surfaces = surfaces()
        val first = surfaces.open(sha, request)
        runCurrent()
        source.token = { "second-token" }
        surfaces.open(sha, request)
        runCurrent()
        assertEquals(AiSurfaceState.LIVE, first.state())
        assertEquals(1, source.asked.size)
    }

    @Test
    fun anotherPersonErasesWhatWasKept() = runTest {
        val surfaces = surfaces()
        for (next in listOf("uid:u2", null)) {
            source.person = "uid:u1"
            assertTrue(surfaces.prepare(sha, request))
            assertNotNull(storage.load())
            source.person = next
            source.token = { null }
            assertFalse(surfaces.prepare(sha, request))
            assertNull(storage.load())
            source.token = { "first-token" }
        }
        assertEquals(2, source.asked.size)
    }

    @Test
    fun anotherPersonIsForgottenWhenTheSetIsRead() = runTest {
        assertTrue(surfaces().prepare(sha, request))
        source.person = "uid:u2"
        surfaces().keepOnly(setOf(sha))
        runCurrent()
        assertNull(storage.load())
    }

    @Test
    fun aTokenThatArrivesAfterThePersonChangedIsNotUsed() = runTest {
        source.token = { source.person = "uid:u2"; "second-token" }
        assertFalse(surfaces().prepare(sha, request))
        assertEquals(0, source.asked.size)
        assertNull(storage.load())
    }

    @Test
    fun anAnswerThatEndsAfterThePersonChangedIsNotKept() = runTest {
        source.answer = { emit(FakeAiSurfaceSource.STARTED.toByteArray()); source.person = "uid:u2"; emit((FakeAiSurfaceSource.FIRST + FakeAiSurfaceSource.FINISHED).toByteArray()) }
        surfaces().prepare(sha, request)
        assertNull(storage.load())
    }

    @Test
    fun withoutAPersonNothingIsAsked() = runTest {
        source.person = null
        assertFalse(surfaces().prepare(sha, request))
        assertEquals(0, source.asked.size)
    }

    @Test
    fun aPersonWhoChangesWhileComposingFailsTheOldReader() = runTest {
        source.answer = { stall(this) }
        val surfaces = surfaces()
        val old = surfaces.open(sha, request)
        runCurrent()
        source.person = "uid:u2"
        source.answer = { emit(FakeAiSurfaceSource.DONE.toByteArray()) }
        assertTrue(surfaces.prepare(sha, request))
        assertEquals(AiSurfaceState.FAILED, old.state())
        assertEquals(0, source.openCount)
        assertEquals(2, source.asked.size)
    }

    @Test
    fun surfacesOfScreensThatAreGoneAreErased() = runTest {
        val surfaces = surfaces()
        assertTrue(surfaces.prepare(sha, request))
        surfaces.keepOnly(setOf(sha))
        runCurrent()
        assertNotNull(storage.load())
        surfaces.keepOnly(emptySet())
        runCurrent()
        assertNull(storage.load())
    }

    @Test
    fun theFileOnTheDeviceIsReadBackAndABrokenOneIsIgnored() = runBlocking {
        val files = FileAiSurfaceStorage(Files.createTempDirectory("surfaces").toFile())
        assertNull(files.load())
        assertTrue(AiSurfaces(source, files).prepare(sha, request))
        assertTrue(AiSurfaces(source, files).prepare(sha, request))
        assertEquals(1, source.asked.size)
        files.save("{broken")
        assertTrue(AiSurfaces(source, files).prepare(sha, request))
        assertEquals(2, source.asked.size)
        files.save(null)
        assertFalse(files.file.exists())
    }

    @Test
    fun preparingCanBeCancelledWithoutStoppingAnOpenScreen() = runTest {
        val gate = CompletableDeferred<Unit>()
        source.answer = { gate.await(); emit(FakeAiSurfaceSource.DONE.toByteArray()) }
        val surfaces = surfaces()
        val preparing = async { surfaces.prepare(sha, request) }
        val reading = surfaces.open(sha, request)
        runCurrent()
        preparing.cancel()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(AiSurfaceState.DONE, reading.state())
        assertEquals(1, source.asked.size)
    }

    @Test
    fun onlyTheNamesOfWrittenPrivateTextAreSent() {
        fun names(value: JsonPrimitive) = spec.request("ja", mapOf("habit_name" to value)).privateNames
        assertEquals(setOf("habit_name"), names(JsonPrimitive("朝の散歩")))
        for (value in listOf(JsonPrimitive(""), JsonPrimitive(" \n"), JsonPrimitive(3), JsonPrimitive(true))) assertEquals(emptySet(), names(value))
    }

    @Test
    fun stoppingBeforeItStartsStillStopsTheRequest() = runTest {
        source.answer = { stall(this) }
        val reading = surfaces().open(sha, request)
        reading.stop()
        runCurrent()
        assertEquals(0, source.openCount)
        assertEquals(0, source.asked.size)
    }

    @Test
    fun aPersonWhoLeavesTakesTheFileAndTheAnswerBeingRead() = runTest {
        val surfaces = surfaces()
        assertTrue(surfaces.prepare(sha, request))
        assertNotNull(storage.load())
        source.answer = { stall(this) }
        val reading = surfaces.open(sha, request(6))
        runCurrent()
        assertEquals(1, source.openCount)
        source.person = null
        surfaces.personChanged()
        runCurrent()
        assertEquals(AiSurfaceState.FAILED, reading.state())
        assertEquals(0, source.openCount)
        assertNull(storage.load())
    }
}
