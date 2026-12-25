package com.appgrowstack.stack

import com.appgrowstack.environment.AppEnvironment

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class AppGrowStackTest {
    private val app = AppGrowStackApp(version = "3.3.0", build = "120", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja", region = "JP")

    private fun clock(seconds: Long) = Clock.fixed(Instant.ofEpochSecond(seconds), ZoneOffset.UTC)

    private fun stack(
        environment: AppGrowStackServer = AppGrowStackServer.Production,
        firstSeenAt: Instant? = null,
        storage: AppGrowStackStorage = MemoryAppGrowStackStorage(),
        http: AppGrowStackHttp = AppGrowStackHttp { AppGrowStackResponse(200, ByteArray(0)) },
        now: Long = 1_800_000_000,
    ) = AppGrowStack("pk_KUdMabcdefghijklmnopqrst", emptyList(), environment, "A1B2C3D4-0000-4000-8000-00000000000F", firstSeenAt, app, clock(now), storage = storage, deviceId = "abc", http = http)

    @Test
    fun oneAnswerTableForEveryConnector() {
        for (status in listOf(200, 201, 202, 204)) assertEquals(AppGrowStackAnswer.Accepted, AppGrowStackAnswer.of(status))
        for (status in listOf(401, 403, 408, 429, 500, 502, 503)) assertEquals(AppGrowStackAnswer.RetryLater, AppGrowStackAnswer.of(status))
        for (status in listOf(400, 404, 409, 413, 422)) assertEquals(AppGrowStackAnswer.Rejected, AppGrowStackAnswer.of(status))
    }

    @Test
    fun installIdIsLowercasedAndIsThePerson() {
        val s = stack()
        assertEquals("a1b2c3d4-0000-4000-8000-00000000000f", s.installId)
        assertEquals(s.installId, s.person())
    }

    @Test
    fun adoptedPersonReplacesTheInstallId() {
        val storage = MemoryAppGrowStackStorage()
        val s = stack(storage = storage)
        s.adopt(AppGrowStackIdentity("a1b2c3d4-0000-4000-8000-000000000001", merged = true))
        assertEquals("a1b2c3d4-0000-4000-8000-000000000001", s.person())
        assertEquals("a1b2c3d4-0000-4000-8000-000000000001", storage.personId)
        assertEquals("a1b2c3d4-0000-4000-8000-000000000001", stack(storage = storage).person())
    }

    @Test
    fun malformedPersonIdsAreIgnored() {
        val s = stack(storage = MemoryAppGrowStackStorage(personId = "Not A Person"))
        assertEquals(s.installId, s.person())
        s.adopt(AppGrowStackIdentity("uid:bad id", merged = false))
        assertEquals(s.installId, s.person())
        s.adopt(AppGrowStackIdentity("uid:abc_1", merged = false))
        assertEquals("uid:abc_1", s.person())
    }

    @Test
    fun identityReadsTheSessionAnswer() {
        assertEquals(AppGrowStackIdentity("uid:u1", merged = false), AppGrowStackIdentity.fromJson("""{"person_id":"uid:u1","merged":false}"""))
        assertEquals(AppGrowStackIdentity("uid:u1", merged = true, mergedFrom = "uid:u0"), AppGrowStackIdentity.fromJson("""{"person_id":"uid:u1","merged":true,"merged_from":"uid:u0"}"""))
        assertEquals(AppGrowStackIdentity("uid:u1", merged = false), AppGrowStackIdentity.fromJson("""{"person_id":"uid:u1","merged":false,"merged_from":null}"""))
        assertEquals(null, AppGrowStackIdentity.fromJson("""{"person_id":"x"}"""))
    }

    @Test
    fun requestsCarryTheKeyAndTheClientHeader() {
        val sent = mutableListOf<AppGrowStackRequest>()
        val s = stack(AppGrowStackServer.Staging, http = { sent += it; AppGrowStackResponse(200, ByteArray(0)) })
        s.send(s.request("GET", "/v1/support/articles", "kotlin-app-support", "0.2.0", mapOf("lang" to "zh-Hant")))
        val request = assertNotNull(sent.firstOrNull())
        assertEquals("GET", request.method)
        assertEquals("https://api-staging.appgrowstack.com/v1/support/articles?lang=zh-Hant", request.url)
        assertEquals("Bearer pk_KUdMabcdefghijklmnopqrst", request.headers["Authorization"])
        assertEquals("android/3.3.0/kotlin-app-support/0.2.0", request.headers["AppGrowStack-Client"])
        assertEquals(AppGrowStack.deviceHash("pk_KUdMabcdefghijklmnopqrst", "abc"), request.headers["AppGrowStack-Device"])
        assertEquals("a1b2c3d4-0000-4000-8000-00000000000f", request.headers["AppGrowStack-Install"])
        assertEquals("production/play_store", request.headers["AppGrowStack-Environment"])
        val pattern = Regex("""^(ios|android)/\d+\.\d+(\.\d+)?/[a-z][a-z0-9-]{1,40}/\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?$""")
        assert(pattern.matches(s.clientHeader("kotlin-app-sessions", "0.1.0")))
    }

    @Test
    fun deviceHashIsTheKeyAndTheDeviceIdHashed() {
        assertEquals("019c2453551530342433732c677ebdc4884cb460f82c50210db34be67c48bf49", AppGrowStack.deviceHash("pk_test", "abc"))
        assertEquals(AppGrowStack.deviceHash("pk_KUdMabcdefghijklmnopqrst", "abc"), stack().deviceHash)
    }

    @Test
    fun withoutADeviceIdARandomOneIsKeptInStorage() {
        val storage = MemoryAppGrowStackStorage()
        val first = AppGrowStack("pk_KUdMabcdefghijklmnopqrst", emptyList(), installId = "a1", app = app, storage = storage, deviceId = " ")
        val id = assertNotNull(storage.deviceId)
        assertEquals(AppGrowStack.deviceHash("pk_KUdMabcdefghijklmnopqrst", id), first.deviceHash)
        assertEquals(first.deviceHash, AppGrowStack("pk_KUdMabcdefghijklmnopqrst", emptyList(), installId = "a1", app = app, storage = storage).deviceHash)
    }

    @Test
    fun firstSeenIsTheEarliestAndIsKept() {
        val storage = MemoryAppGrowStackStorage()
        assertEquals(Instant.ofEpochSecond(1_800_000_000), stack(storage = storage).firstSeenAt)
        assertEquals(Instant.ofEpochSecond(1_800_000_000), stack(storage = storage, now = 1_900_000_000).firstSeenAt)
        assertEquals(Instant.ofEpochSecond(1_700_000_000), stack(firstSeenAt = Instant.ofEpochSecond(1_700_000_000), storage = storage).firstSeenAt)
        assertEquals(Instant.ofEpochSecond(1_700_000_000), storage.firstSeenAt)
        assertEquals(Instant.ofEpochSecond(1_700_000_000), stack(firstSeenAt = Instant.ofEpochSecond(1_750_000_000), storage = storage).firstSeenAt)
    }

    @Test
    fun localEnvironmentKeepsItsRoot() {
        val s = stack(AppGrowStackServer.Local("http://10.0.2.2:8787/"))
        assertEquals("http://10.0.2.2:8787/v1/notify/opened", s.request("POST", "/v1/notify/opened", "kotlin-app-notifications", "0.1.0").url)
    }

    @Test
    fun activityKeepsTheNewestWithinTheLimits() {
        val activity = AppGrowStackActivity()
        repeat(25) { activity.record(AppGrowStackActivity.Event("e$it", Instant.ofEpochSecond(it.toLong()), mapOf("i" to AppGrowStackActivity.Value.Integer(it.toLong())))) }
        repeat(12) { activity.record(AppGrowStackActivity.ShownCampaign("c$it", 3, Instant.ofEpochSecond(it.toLong()))) }
        assertEquals(AppGrowStackActivity.EVENT_LIMIT, activity.events.size)
        assertEquals("e24", activity.events.first().name)
        assertEquals("e5", activity.events.last().name)
        assertEquals(AppGrowStackActivity.CAMPAIGN_LIMIT, activity.campaigns.size)
        assertEquals("c11", activity.campaigns.first().campaign)
    }

    @Test
    fun aPersonChangeIsToldOnceAndForgettingThePersonKeepsTheRest() {
        val storage = MemoryAppGrowStackStorage()
        val s = stack(storage = storage)
        val firstSeenAt = storage.firstSeenAt
        val told = mutableListOf<String?>()
        s.onPersonChange { told += s.adoptedPerson() }
        s.forgetPerson()
        for (id in listOf("uid:u1", "uid:u1", "not valid", "uid:u2")) s.adopt(AppGrowStackIdentity(id, merged = false))
        s.forgetPerson()
        s.forgetPerson()
        assertEquals(listOf(null, "uid:u1", "uid:u2", null), told)
        assertEquals(s.installId, s.person())
        assertEquals("none", storage.personId)
        assertEquals(null, stack(storage = storage).adoptedPerson())
        assertEquals(firstSeenAt, storage.firstSeenAt)
        s.adopt(AppGrowStackIdentity("uid:u3", merged = false))
        s.forgetLocalState()
        assertEquals(listOf(null, "uid:u1", "uid:u2", null, "uid:u3", null), told)
    }

    @Test
    fun mergedPeopleAreAskedTwentyAtATimeAndARefusalIsNotAskedAgain() {
        for (status in listOf(200, 404)) {
            val sent = mutableListOf<AppGrowStackRequest>()
            val s = stack(http = { sent += it; AppGrowStackResponse(status, """{"merged_from":["uid:p01","uid:stranger"]}""".toByteArray()) })
            val from = (1..21).map { "uid:p%02d".format(it) }.toSet()
            assertEquals(emptySet(), s.findMergedPeople(from))
            assertEquals(0, sent.size)
            s.adopt(AppGrowStackIdentity("uid:u1", merged = false))
            val expected = if (status == 200) setOf("uid:p01") else emptySet()
            repeat(2) { assertEquals(expected, s.findMergedPeople(from)) }
            assertEquals(2, sent.size)
            assertEquals("""{"person_id":"uid:u1","from":["uid:p21"]}""", sent.last().body?.decodeToString())
            assertEquals(s.installId, sent.last().headers["AppGrowStack-Install"])
            assertEquals("POST", sent.last().method)
        }
    }

    @Test
    fun thePersonHeaderIsKeptAndNeverAdoptedHasNone() {
        val storage = MemoryAppGrowStackStorage()
        assertEquals(emptyMap(), stack(storage = storage).personHeaders())
        stack(storage = storage).adopt(AppGrowStackIdentity("uid:a", merged = false))
        assertEquals(mapOf("AppGrowStack-Person" to "uid:a"), stack(storage = storage).personHeaders())
        stack(storage = storage).forgetPerson()
        assertEquals(mapOf("AppGrowStack-Person" to "none"), stack(storage = storage).personHeaders())
    }
}
