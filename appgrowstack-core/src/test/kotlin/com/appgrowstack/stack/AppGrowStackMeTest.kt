package com.appgrowstack.stack

import com.appgrowstack.environment.AppEnvironment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val start: Instant = Instant.ofEpochMilli(1_800_000_000_000)
private val app = AppGrowStackApp("3.3.0", "120", AppEnvironment(AppEnvironment.Reason.PLAY_STORE), "ja", "JP")
private val none = """{"active":false,"source":null,"product_id":null,"state":"none","expires_at":null,"will_renew":null,"grant":null}"""

private fun me(group: String = "power_free", state: String = "none", windows: String = "[]") =
    """{"unread":[],"segments":{"ids":["$group","Bad Id"],"computed_at":1},"price":{"tier":"t4800","experiment":null},""" +
        """"entitlement":${none.replace("\"none\"", "\"$state\"")},"offer_windows":$windows}"""

private fun stack(
    storage: AppGrowStackStorage = MemoryAppGrowStackStorage(),
    now: Instant = start,
    storefront: suspend () -> String? = { null },
    http: AppGrowStackHttp,
) = AppGrowStack(
    "pk_x", emptyList(), AppGrowStackServer.Staging, installId = "AB", app = app, clock = Clock.fixed(now, ZoneOffset.UTC), storage = storage,
    deviceId = "d", storefront = storefront, http = http,
)

private class HeldHttp : AppGrowStackHttp {
    val sent = CopyOnWriteArrayList<AppGrowStackRequest>()
    private val arrived = Channel<CompletableDeferred<String>>(Channel.UNLIMITED)

    override fun send(request: AppGrowStackRequest): AppGrowStackResponse {
        val answer = CompletableDeferred<String>()
        sent += request
        arrived.trySend(answer)
        return AppGrowStackResponse(200, runBlocking { answer.await() }.toByteArray())
    }

    suspend fun request(): CompletableDeferred<String> = arrived.receive()
}

class PeopleMeCasesTest {
    private val files: List<File> =
        File(requireNotNull(PeopleMeCasesTest::class.java.getResource("/cases/people/me")) { "run scripts/sync-cases.sh" }.toURI())
            .listFiles { file -> file.extension == "json" }!!.sortedBy { it.name }

    @Test
    fun thereAreCases() {
        assertTrue(files.size >= 12, "${files.size} cases")
    }

    @TestFactory
    fun theSavedValuesFollowTheTable(): List<DynamicTest> = files.map { file ->
        DynamicTest.dynamicTest(file.nameWithoutExtension) {
            runTest {
                val case = Json.parseToJsonElement(file.readText()).jsonObject
                val expected = case.getValue("expect").jsonObject
                var requests = 0
                val storage = MemoryAppGrowStackStorage(me = case.getValue("saved").toString())
                val answer = case.getValue("answer")
                val stack = stack(storage, Instant.ofEpochMilli(case.getValue("now").jsonPrimitive.long)) {
                    requests += 1
                    if (answer is JsonNull) AppGrowStackResponse(502, ByteArray(0)) else AppGrowStackResponse(200, answer.toString().toByteArray())
                }
                stack.me.refresh()
                assertEquals(if (expected.getValue("reads_server").jsonPrimitive.boolean) 1 else 0, requests)
                val saved = JsonObject(expected.getValue("saved").jsonObject.filterValues { it !is JsonNull })
                assertEquals(saved, stack.me.saved.toJson())
                assertEquals(AppGrowStackMeSaved.of(saved), storage.me?.let(AppGrowStackMeSaved::parse) ?: AppGrowStackMeSaved())
            }
        }
    }
}

class AppGrowStackMeTest {
    private val token = "Ab12Cd34Ef56Gh78Ij90Kl12Mn34Op56"

    private fun state(stack: AppGrowStack) =
        stack.me.saved[AppGrowStackMePart.ENTITLEMENT]?.value?.jsonObject?.getValue("state")?.jsonPrimitive?.content

    @Test
    fun theReadCarriesTheInstallTheAssignmentAndTheStorefront() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        val stack = stack(storefront = { "JP" }) { sent += it; AppGrowStackResponse(200, me().toByteArray()) }
        assertEquals(emptySet(), stack.segments.ids())
        assertEquals(AppGrowStackMePart.entries.toSet(), stack.me.refresh())
        assertEquals(setOf("power_free"), stack.segments.ids())
        assertEquals("t4800", stack.segments.priceTier())
        assertEquals("https://api-staging.appgrowstack.com/v1/people/me", sent.single().url)
        val headers = sent.single().headers
        assertEquals("android/3.3.0/${AppGrowStackSdk.NAME}/${AppGrowStackSdk.VERSION}", headers["AppGrowStack-Client"])
        assertEquals("Bearer pk_x", headers["Authorization"])
        assertEquals("ab", headers["AppGrowStack-Install"])
        assertEquals("android_id:d", headers["AppGrowStack-Assignment"])
        assertEquals("JP", headers["AppGrowStack-Storefront"])
    }

    @Test
    fun withoutAStorefrontItsHeaderIsNotSent() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        stack { sent += it; AppGrowStackResponse(200, me().toByteArray()) }.me.refresh()
        assertNull(sent.single().headers["AppGrowStack-Storefront"])
    }

    @Test
    fun theSavedValuesSurviveARestart() = runTest {
        val storage = MemoryAppGrowStackStorage()
        val first = stack(storage) { AppGrowStackResponse(200, me().toByteArray()) }
        first.me.refresh()
        val second = stack(storage) { error("no network") }
        assertEquals(first.me.saved, second.me.saved)
        assertEquals(emptySet(), second.me.refresh())
    }

    @Test
    fun callersAtTheSameTimeShareOneRequest() = runTest {
        val http = HeldHttp()
        val stack = stack(http = http)
        val callers = List(3) { async(start = CoroutineStart.UNDISPATCHED) { stack.me.refresh(force = true) } }
        http.request().complete(me())
        assertEquals(List(3) { AppGrowStackMePart.entries.toSet() }, callers.awaitAll())
        assertEquals(1, http.sent.size)
    }

    @Test
    fun aPurchaseAnswerIsNotRevertedByAReadThatStartedBeforeIt() = runTest {
        val http = HeldHttp()
        val stack = stack(http = http)
        val read = async(start = CoroutineStart.UNDISPATCHED) { stack.me.refresh() }
        val held = http.request()
        stack.me.put(Json.parseToJsonElement(none.replace("\"none\"", "\"active\"")).jsonObject)
        held.complete(me(state = "none"))
        assertEquals(AppGrowStackMePart.entries.toSet(), read.await())
        assertEquals("active", state(stack))
        assertEquals(setOf("power_free"), stack.segments.ids())
        val next = async(start = CoroutineStart.UNDISPATCHED) { stack.me.refresh(force = true) }
        http.request().complete(me(state = "expired"))
        next.await()
        assertEquals("expired", state(stack))
    }

    @Test
    fun aForgottenPartIsNotBroughtBackByAReadThatStartedBeforeIt() = runTest {
        val http = HeldHttp()
        val stack = stack(http = http)
        val read = async(start = CoroutineStart.UNDISPATCHED) { stack.me.refresh() }
        val held = http.request()
        stack.me.forget(setOf(AppGrowStackMePart.OFFER_WINDOWS))
        held.complete(me(windows = """[{"offer_id":"a"}]"""))
        read.await()
        assertNull(stack.me.saved[AppGrowStackMePart.OFFER_WINDOWS])
        assertFalse(stack.me.saved.isFresh(start))
    }

    @Test
    fun anAnswerForThePersonBeforeIsNotKeptAndTheNextOneIsRead() = runTest {
        val http = HeldHttp()
        val stack = stack(http = http)
        stack.adopt(AppGrowStackIdentity("uid:a", merged = false))
        val read = async(start = CoroutineStart.UNDISPATCHED) { stack.me.refresh(force = true) }
        val held = http.request()
        stack.forgetPerson()
        held.complete(me(state = "active"))
        val next = http.request()
        assertNull(state(stack))
        next.complete(me(state = "expired"))
        assertEquals(AppGrowStackMePart.entries.toSet(), read.await())
        assertEquals("expired", state(stack))
        assertEquals(listOf("uid:a", "none"), http.sent.map { it.headers["AppGrowStack-Person"] })
    }

    @Test
    fun theOwnerClaimWaitsForAReadAndSendsItsOwn() = runTest {
        val http = HeldHttp()
        val stack = stack(http = http)
        val read = async(start = CoroutineStart.UNDISPATCHED) { stack.me.refresh() }
        val held = http.request()
        val claimed = async(start = CoroutineStart.UNDISPATCHED) { stack.claimOwner("https://example.com/app/owner-claim/$token") }
        held.complete(me())
        http.request().complete(me(group = "internal_owner"))
        read.await()
        assertTrue(claimed.await())
        assertEquals(listOf(null, token), http.sent.map { it.headers[AppGrowStackOwnerClaim.HEADER] })
        assertEquals(setOf("internal_owner"), stack.segments.ids())
    }

    @Test
    fun aClockSetBackReadsAgain() = runTest {
        val storage = MemoryAppGrowStackStorage()
        stack(storage) { AppGrowStackResponse(200, me().toByteArray()) }.me.refresh()
        val saved = AppGrowStackMeSaved.parse(storage.me!!)!!
        assertTrue(saved.isFresh(start.plusSeconds(900)))
        assertFalse(saved.isFresh(start.plusSeconds(901)))
        assertFalse(saved.isFresh(start.minusSeconds(1)))
    }
}
