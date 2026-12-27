package com.appgrowstack.stack.purchases

import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.purchases.EntitlementCache
import com.appgrowstack.purchases.EntitlementRecord
import com.appgrowstack.purchases.EntitlementSource
import com.appgrowstack.purchases.EntitlementState
import com.appgrowstack.purchases.EntitlementStore
import com.appgrowstack.purchases.FileEntitlementStore
import com.appgrowstack.purchases.MemoryEntitlementStore
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseAndroidProduct
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchaseOwnership
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePeriod
import com.appgrowstack.purchases.PurchasePeriodUnit
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.Purchasing
import com.appgrowstack.purchases.RestoreOutcome
import com.appgrowstack.purchases.ServerEntitlement
import com.appgrowstack.purchases.StoreEntitlement
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.purchases.StoreTransaction
import com.appgrowstack.purchases.testing.FakePurchasing
import com.appgrowstack.purchases.testing.fake
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackIdentity
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.AppGrowStackResponse
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.MemoryAppGrowStackStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PurchaseOwnerTest {
    private class HaltingStore(private val saved: MemoryEntitlementStore, private var writesLeft: Int) : EntitlementStore {
        override var record: EntitlementRecord = saved.record
            set(value) {
                field = value
                if (writesLeft-- > 0) saved.record = value
            }
    }

    private class Device(cache: EntitlementCache? = null, previous: Device? = null, version: String = "1.0.0", writes: Int? = null) {
        var now: Instant = previous?.now ?: START
        var isOnline = true
        var postStatus = 200
        var read = NONE
        var judge: (String) -> String = { ACCEPTED }
        var answer: (List<String>) -> String = { NONE }
        var held: CountDownLatch? = null
        val sent = mutableListOf<Pair<String?, List<String>>>()
        val refreshes = mutableListOf<Pair<List<String>, String?>>()
        val asked = mutableListOf<Pair<String, List<String>>>()
        val rejected = mutableListOf<String>()
        var merges = emptySet<String>()
        var mergesStatus = 200
        val purchasing: FakePurchasing = previous?.purchasing ?: FakePurchasing()
        val store: MemoryEntitlementStore = previous?.store ?: MemoryEntitlementStore(EntitlementRecord(cache))
        private val storage: MemoryAppGrowStackStorage = previous?.storage ?: MemoryAppGrowStackStorage()
        private val clock = object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = now
        }
        val stack: AppGrowStack = AppGrowStack(
            "pk_KUdMabcdefghijklmnopqrst", emptyList(), AppGrowStackServer.Staging, "A1B2C3D4-0000-4000-8000-00000000000F",
            app = AppGrowStackApp(version = version, build = "10", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja"),
            clock = clock, storage = storage, http = ::respond,
        )
        val entitlements = stack.purchases(Purchasing.fake(purchasing), writes?.let { HaltingStore(store, it) } ?: store, { CATALOG }, onRejected = { rejected += it.transaction.originalId }).entitlements

        private fun respond(request: AppGrowStackRequest): AppGrowStackResponse {
            held?.await()
            if (request.url.endsWith("/v1/people/me/merges")) return merges(request)
            val ids = request.body?.let { body ->
                Json.parseToJsonElement(body.decodeToString()).jsonObject.getValue("purchases").jsonArray
                    .map { it.jsonObject.getValue("purchase_token").jsonPrimitive.content }
            }
            if (ids != null) {
                sent += request.headers["AppGrowStack-Person"] to ids.sorted()
                refreshes += ids.sorted() to request.headers["AppGrowStack-Purchase-Refresh"]
            }
            if (!isOnline) throw IOException("offline")
            if (ids == null) {
                val me = """{"unread":[],"segments":{"ids":[],"computed_at":1},"price":{"tier":null,"experiment":null},"entitlement":$read,"offer_windows":[]}"""
                return AppGrowStackResponse(200, me.toByteArray())
            }
            return AppGrowStackResponse(postStatus, (answer(ids).dropLast(1) + ""","results":[${ids.joinToString(",", transform = judge)}]}""").toByteArray())
        }

        private fun merges(request: AppGrowStackRequest): AppGrowStackResponse {
            val body = Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject
            val from = body.getValue("from").jsonArray.map { it.jsonPrimitive.content }
            asked += body.getValue("person_id").jsonPrimitive.content to from
            val named = from.filter { it in merges }.joinToString(",") { "\"$it\"" }
            return AppGrowStackResponse(mergesStatus, """{"merged_from":[$named]}""".toByteArray())
        }

        fun signIn(person: String?, mergedFrom: String? = null) =
            if (person == null) stack.forgetPerson() else stack.adopt(AppGrowStackIdentity(person, merged = true, mergedFrom = mergedFrom))

        fun pass(time: Duration) {
            now = now.plus(time)
        }

        fun sent(person: String): List<String> = sent.filter { it.first == person }.flatMap { it.second }

        fun takeRefreshes(): List<Pair<List<String>, String?>> = refreshes.toList().also { refreshes.clear() }

        fun remembered(): List<String> = store.record.ownership.unlinked.map { it.originalId }
    }

    private fun bought(id: String, product: String = "premium", daysAgo: Long = 0) =
        FakePurchasing.transaction(product, originalId = id, purchasedAt = START.minus(Duration.ofDays(daysAgo)))

    private fun Device.become(person: String?) {
        if (person != NO_SIGN_IN) signIn(person)
    }

    private suspend fun Device.restoring(vararg ids: String) {
        purchasing.restoreOutcome = RestoreOutcome.Restored(ids.map { bought(it) })
        entitlements.restore()
    }

    @Test
    fun openingTheAppNeverMovesAPurchase() = runTest {
        for (person in listOf(null, "uid:a", NO_SIGN_IN)) {
            val device = Device()
            device.become(person)
            device.purchasing.transactions = listOf(bought("1"))
            device.answer = { active("premium") }
            assertTrue(device.entitlements.foreground().isPremium)
            assertEquals(listOf(listOf("1") to "1"), device.takeRefreshes(), "$person")
            device.pass(OLD)
            device.entitlements.foreground()
            device.entitlements.refresh(force = true)
            device.purchasing.transactions = listOf(bought("1"), bought("2", "coins"))
            device.entitlements.record(listOf(bought("2", "coins")))
            device.pass(OLD)
            device.entitlements.foreground()
            assertEquals(setOf<String?>("1"), device.takeRefreshes().map { it.second }.toSet(), "$person")
        }
    }

    @Test
    fun aPurchaseAndARestoreMoveOnlyWhatWasAskedFor() = runTest {
        val pkg = PurchasePackage(id = "\$rc_annual", productId = "premium", plan = PurchasePlan.ANNUAL, price = "¥6,000", priceAmountMicros = 6_000_000_000, currencyCode = "JPY")
        for (person in listOf(null, "uid:a", NO_SIGN_IN)) {
            val device = Device()
            device.become(person)
            device.purchasing.transactions = listOf(bought("1"))
            device.entitlements.foreground()
            device.takeRefreshes()
            device.purchasing.purchaseOutcome = { _, _ -> PurchaseOutcome.Purchased(bought("2")) }
            device.entitlements.purchase(pkg)
            assertEquals(listOf(listOf("2")), device.takeRefreshes().filter { it.second == null }.map { it.first }, "$person")
            device.restoring("1")
            assertEquals(listOf(listOf("1")), device.takeRefreshes().filter { it.second == null }.map { it.first }, "$person")
            device.pass(OLD)
            device.purchasing.transactions = listOf(bought("1"), bought("3"))
            device.entitlements.foreground()
            assertEquals(setOf<String?>("1"), device.takeRefreshes().map { it.second }.toSet(), "$person")
        }
    }

    @Test
    fun aRestoreThatDidNotArriveIsStillARestoreAfterALaunch() = runTest {
        for (person in listOf(null, "uid:a", NO_SIGN_IN)) {
            val device = Device()
            device.become(person)
            device.purchasing.transactions = listOf(bought("1"))
            device.entitlements.foreground()
            device.isOnline = false
            device.restoring("1")
            device.entitlements.foreground()
            val launched = Device(previous = device)
            launched.entitlements.foreground()
            assertEquals(listOf(listOf("1") to null), launched.takeRefreshes(), "$person")
            launched.pass(OLD)
            launched.purchasing.transactions = listOf(bought("1"), bought("2"))
            launched.entitlements.foreground()
            assertEquals(setOf<String?>("1"), launched.takeRefreshes().map { it.second }.toSet(), "$person")
        }
    }

    @Test
    fun aSignInDoesNotMoveAPurchase() = runTest {
        for (before in listOf(null, "uid:a")) {
            val device = Device()
            device.signIn(before)
            device.purchasing.transactions = listOf(bought("1"))
            device.entitlements.foreground()
            device.takeRefreshes()
            device.signIn("uid:b")
            device.entitlements.foreground()
            assertEquals(listOf(listOf("1") to "1"), device.takeRefreshes(), "$before")
        }
    }

    @Test
    fun aRestoreThatDidNotArriveWaitsForThePersonWhoAsked() = runTest {
        val device = Device()
        device.signIn("uid:a")
        device.purchasing.transactions = listOf(bought("1"))
        device.isOnline = false
        device.restoring("1")
        device.isOnline = true
        device.takeRefreshes()
        device.signIn("uid:b")
        device.entitlements.foreground()
        assertEquals(listOf(listOf("1") to "1"), device.takeRefreshes())
        device.signIn("uid:a")
        device.entitlements.foreground()
        assertEquals(listOf(listOf("1") to null), device.takeRefreshes())
    }

    @Test
    fun aRestoreThatDidNotArriveFollowsAMerge() = runTest {
        val device = Device()
        device.signIn("uid:a")
        device.isOnline = false
        device.restoring("1")
        device.isOnline = true
        device.merges = setOf("uid:a")
        device.takeRefreshes()
        device.signIn("uid:b", mergedFrom = "uid:a")
        device.entitlements.foreground()
        assertEquals(listOf(listOf("1") to null), device.takeRefreshes())
    }

    @Test
    fun aPostponedRestoreKeepsAskingAndTheRestIsARefresh() = runTest {
        val device = Device()
        device.signIn("uid:a")
        device.purchasing.transactions = listOf(bought("1"), bought("wait"))
        device.judge = { if (it == "wait") """{"status":"retry_later","reason":"payment_pending"}""" else ACCEPTED }
        device.restoring("wait")
        device.entitlements.foreground()
        device.takeRefreshes()
        device.pass(OLD)
        device.entitlements.foreground()
        assertEquals(setOf(listOf("wait") to null, listOf("1") to "1"), device.takeRefreshes().toSet())
        assertEquals(listOf("wait"), device.store.record.unsent.map { it.originalId })
    }

    @Test
    fun aProductThatIsNoLongerSoldStaysPremiumOnTheSecondDeviceOfAnAppWithoutSignIn() = runTest {
        val device = Device()
        device.purchasing.transactions = listOf(bought("1", "retired"))
        device.answer = { if ("1" in it) active("retired") else NONE }
        assertTrue(device.entitlements.foreground().isPremium)
        device.pass(Duration.ofMinutes(1))
        device.stack.me.refresh(force = true)
        assertTrue(device.entitlements.refresh().isPremium)
        repeat(2) {
            device.pass(OLD)
            assertTrue(device.entitlements.foreground().isPremium)
        }
        assertEquals(setOf(listOf("1") to "1"), device.takeRefreshes().toSet())
    }

    @Test
    fun aRestoreWhileNobodyIsSignedInIsNotARestoreOfTheNextPerson() = runTest {
        val device = Device()
        device.signIn(null)
        device.purchasing.transactions = listOf(bought("1"))
        device.isOnline = false
        device.restoring("1")
        device.isOnline = true
        device.takeRefreshes()
        device.signIn("uid:b")
        device.entitlements.foreground()
        assertEquals(listOf(listOf("1") to "1"), device.takeRefreshes())
    }

    @Test
    fun aRestoreThatTheStorePutsOffKeepsAProductThatIsNoLongerSold() = runTest {
        val device = Device()
        device.purchasing.transactions = listOf(bought("1", "retired"))
        device.answer = { active("retired") }
        assertTrue(device.entitlements.foreground().isPremium)
        device.answer = { NONE }
        device.judge = { """{"status":"retry_later","reason":"store_unavailable"}""" }
        device.purchasing.restoreOutcome = RestoreOutcome.Restored(listOf(bought("1", "retired")))
        device.entitlements.restore()
        assertTrue(device.entitlements.current.isPremium)
        assertTrue(device.entitlements.refresh().isPremium)
    }

    @Test
    fun theStrongestAnswerOfSeveralRequestsIsUsedWithoutSignIn() = runTest {
        val device = Device()
        device.purchasing.transactions = listOf(bought("01", "retired")) + (2..25).map { bought("%02d".format(it), "coins") }
        device.answer = { if ("01" in it) active("retired") else NONE }
        assertTrue(device.entitlements.foreground().isPremium)
    }

    @Test
    fun aRefusedRestoreIsNoLongerARestore() = runTest {
        val device = Device()
        device.signIn("uid:a")
        device.judge = { REJECTED }
        device.restoring("1")
        assertTrue(device.store.record.ownership.asked.isEmpty())
    }

    @Test
    fun aRestoreIsSentWhenItsScreenClosesDuringAnotherRequest() = runBlocking {
        val device = Device()
        device.signIn("uid:a")
        device.purchasing.transactions = listOf(bought("1"))
        val gate = CountDownLatch(1)
        device.held = gate
        val opening = async(Dispatchers.Default) { device.entitlements.foreground() }
        delay(100)
        val closing = async(Dispatchers.Default) { device.restoring("1") }
        delay(100)
        closing.cancel()
        gate.countDown()
        opening.await()
        closing.join()
        assertTrue(device.takeRefreshes().contains(listOf("1") to null))
    }

    @Test
    fun aFileKeptByAnOlderVersionIsRead() {
        val directory = Files.createTempDirectory("purchases").toFile()
        val ownership = PurchaseOwnership(person = "uid:a", linked = listOf("google_play:premium:1"))
        FileEntitlementStore(directory).record = EntitlementRecord(ownership = ownership)
        val file = directory.walkTopDown().single { it.isFile }
        file.writeText(JsonObject(Json.parseToJsonElement(file.readText()).jsonObject.mapValues { (_, value) -> if (value is JsonObject) JsonObject(value - "asked" - "asked_waiting") else value }).toString())
        assertEquals(ownership, FileEntitlementStore(directory).record.ownership)
    }

    @Test
    fun whatWasAskedForIsKeptInTheFile() {
        val directory = Files.createTempDirectory("purchases").toFile()
        val ownership = PurchaseOwnership(person = "uid:a", asked = setOf("k1"), askedWaiting = mapOf("uid:b" to setOf("k2")))
        FileEntitlementStore(directory).record = EntitlementRecord(ownership = ownership)
        assertEquals(ownership, FileEntitlementStore(directory).record.ownership)
    }

    @Test
    fun aProductThatIsNoLongerSoldStaysPremiumAfterTheAnswerIsOld() = runTest {
        for (person in listOf(null, "uid:a")) {
            val device = Device()
            device.signIn(person)
            device.purchasing.transactions = listOf(bought("1", "retired"))
            device.answer = { if ("1" in it) active("retired") else NONE }
            assertTrue(device.entitlements.foreground().isPremium)
            repeat(3) {
                device.pass(OLD)
                assertTrue(device.entitlements.foreground().isPremium, "$person $it")
            }
            assertEquals(List(4) { listOf("1") }, device.sent.map { it.second })
            assertTrue(device.entitlements.refresh(force = true).isPremium)
            assertTrue(device.entitlements.record(listOf(bought("2", "coins"))).isPremium)
        }
    }

    @Test
    fun aReadThatDoesNotSeeThePurchasesDoesNotEndThem() = runTest {
        val device = Device()
        device.signIn(null)
        device.purchasing.transactions = listOf(bought("1", "retired"))
        device.answer = { active("retired") }
        device.entitlements.foreground()
        device.pass(Duration.ofMinutes(1))
        device.stack.me.refresh(force = true)
        assertTrue(device.entitlements.refresh().isPremium)
        device.postStatus = 503
        device.pass(OLD)
        assertTrue(device.entitlements.refresh().isPremium)
        device.postStatus = 200
        device.answer = { active("retired", state = "revoked") }
        assertFalse(device.entitlements.refresh().isPremium)
    }

    @Test
    fun aGrantIsReadWhenThePurchasesCannotBeSent() = runTest {
        val device = Device()
        device.signIn(null)
        device.purchasing.transactions = listOf(bought("1", "retired"))
        device.postStatus = 503
        device.read = GRANT
        assertEquals(EntitlementSource.GRANT, device.entitlements.foreground().source)
    }

    @Test
    fun aRunningPassTheStoreNoLongerReturnsIsNotSentWhileSignedOut() = runTest {
        val device = Device()
        device.signIn(null)
        device.answer = { if ("pass" in it) active("pass_30d") else NONE }
        assertTrue(device.entitlements.record(listOf(bought("pass", "pass_30d"))).isPremium)
        device.pass(OLD)
        assertFalse(device.entitlements.foreground().isPremium)
        assertEquals(1, device.sent.size)
        device.purchasing.transactions = listOf(bought("pass", "pass_30d"))
        device.pass(OLD)
        assertTrue(device.entitlements.foreground().isPremium)
    }

    @Test
    fun aRunningPassTheStoreNoLongerReturnsIsForgottenAndNeverSentForTheNextPerson() = runTest {
        val device = Device()
        device.signIn(null)
        device.entitlements.record(listOf(bought("pass", "pass_30d")))
        device.signIn("uid:b")
        device.entitlements.foreground()
        assertEquals(emptyList(), device.sent("uid:b"))
        assertEquals(emptyList(), device.remembered())
        device.pass(Duration.ofDays(30))
        device.entitlements.foreground()
        assertEquals(emptyList(), device.sent("uid:b"))
    }

    @Test
    fun aForgottenPassIsRememberedAgainWhenTheStoreReturnsIt() = runTest {
        val device = Device()
        device.signIn(null)
        device.entitlements.record(listOf(bought("pass", "pass_30d")))
        device.entitlements.foreground()
        assertEquals(emptyList(), device.remembered())
        device.purchasing.transactions = listOf(bought("pass", "pass_30d"))
        device.pass(OLD)
        device.entitlements.foreground()
        assertEquals(listOf("pass"), device.remembered())
        device.purchasing.transactions = emptyList()
        device.pass(Duration.ofDays(31))
        device.signIn("uid:b")
        device.entitlements.foreground()
        assertEquals(listOf("pass"), device.sent("uid:b"))
    }

    @Test
    fun anEndedPassStaysButIsNotSentWhenARunningOneIsForgotten() = runTest {
        val device = Device()
        device.signIn(null)
        device.entitlements.record(listOf(bought("old", "pass_30d", daysAgo = 31), bought("pass", "pass_30d")))
        device.signIn("uid:b")
        repeat(2) { device.entitlements.foreground() }
        assertEquals(emptyList(), device.sent("uid:b"))
        assertEquals(listOf("old"), device.remembered())
        device.pass(Duration.ofDays(31))
        device.entitlements.foreground()
        assertEquals(emptyList(), device.sent("uid:b"))
        device.purchasing.transactions = listOf(bought("pass", "pass_30d"))
        device.entitlements.foreground()
        assertEquals(setOf("old", "pass"), device.sent("uid:b").toSet())
    }

    @Test
    fun anEndedPassIsSentWhileTheStoreReturnsAnotherRememberedPass() = runTest {
        val device = Device()
        device.signIn(null)
        device.answer = { active("premium") }
        device.purchasing.transactions = listOf(bought("pass", "pass_30d"))
        device.entitlements.record(listOf(bought("old", "pass_30d", daysAgo = 31), bought("guest"), bought("pass", "pass_30d")))
        device.signIn("uid:b")
        device.entitlements.foreground()
        assertEquals(setOf("old", "pass"), device.sent("uid:b").toSet())
    }

    private val usedPass = bought("pass", "pass_30d", daysAgo = 31)

    private suspend fun unsent(person: String?) = Device().apply {
        signIn(person)
        isOnline = false
        entitlements.record(listOf(usedPass))
    }

    private suspend fun deliveredTo(person: String, previous: Device): Boolean {
        val launched = Device(previous = previous, version = "9.9.9")
        launched.signIn(person)
        launched.entitlements.foreground()
        return launched.sent(person).isNotEmpty()
    }

    private suspend fun stopping(person: String?, act: suspend (Device) -> Unit, check: suspend (Device, Int) -> Unit) {
        for (writes in 0..15) {
            val device = unsent(person)
            act(Device(previous = device, writes = writes))
            check(device, writes)
        }
    }

    @Test
    fun anUnsentPassStaysWithItsBuyerWhenTheAppStopsWhileThePersonChanges() = runTest {
        stopping("uid:a", act = { it.signIn("uid:b"); it.entitlements.foreground() }) { device, writes ->
            assertFalse(deliveredTo("uid:b", device), "$writes")
            assertTrue(deliveredTo("uid:a", device), "$writes")
        }
    }

    @Test
    fun aPassTheServerTookWhileSignedOutIsRememberedWhenTheAppStops() = runTest {
        stopping(null, act = { it.entitlements.foreground() }) { device, writes -> assertTrue(deliveredTo("uid:b", device), "$writes") }
    }

    @Test
    fun aRememberedPassIsSentWhenTheAppStopsAfterASignIn() = runTest {
        for (writes in 0..15) {
            val device = unsent(null)
            Device(previous = device).entitlements.foreground()
            val stopped = Device(previous = device, writes = writes)
            stopped.isOnline = false
            stopped.signIn("uid:b")
            stopped.entitlements.foreground()
            assertTrue(deliveredTo("uid:b", device), "$writes")
        }
    }

    @Test
    fun anUnsentPassFollowsAMergeWhenTheAppStops() = runTest {
        for (writes in 0..15) {
            val device = unsent("uid:a")
            val stopped = Device(previous = device, writes = writes)
            stopped.postStatus = 503
            stopped.signIn("uid:b", mergedFrom = "uid:a")
            stopped.entitlements.foreground()
            val launched = Device(previous = device)
            launched.merges = setOf("uid:a")
            launched.entitlements.foreground()
            assertEquals(listOf("pass"), launched.sent("uid:b"), "$writes")
        }
    }

    @Test
    fun aRejectedPassIsSentForItsBuyerWhenTheAppStopsBeforeAnUpdate() = runTest {
        stopping("uid:a", act = { it.judge = { """{"status":"rejected","reason":"bad_signature"}""" }; it.entitlements.foreground() }) { device, writes ->
            assertFalse(deliveredTo("uid:b", device), "$writes")
            assertTrue(deliveredTo("uid:a", device), "$writes")
        }
    }

    @Test
    fun theAnswerOfThePersonBeforeIsNotUsedWhenTheAppStops() = runTest {
        for (writes in 0..15) {
            val device = Device()
            device.signIn("uid:a")
            device.purchasing.transactions = listOf(bought("1"))
            device.answer = { active("premium") }
            assertTrue(device.entitlements.foreground().isPremium)
            device.purchasing.transactions = emptyList()
            val stopped = Device(previous = device, writes = writes)
            stopped.isOnline = false
            stopped.signIn("uid:b")
            stopped.entitlements.foreground()
            val launched = Device(previous = device)
            launched.isOnline = false
            assertFalse(launched.entitlements.foreground().isPremium, "$writes")
        }
    }

    private suspend fun rejecting(person: String?, transaction: StoreTransaction = bought("bad"), reason: String = "bad_signature") = Device().apply {
        signIn(person)
        purchasing.transactions = listOf(transaction)
        judge = { """{"status":"rejected","reason":"$reason"}""" }
        entitlements.foreground()
    }

    @Test
    fun aRejectedPurchaseIsSentAndRecordedOnce() = runTest {
        for (person in listOf(null, "uid:a")) {
            val device = rejecting(person)
            repeat(4) {
                device.pass(OLD)
                device.entitlements.foreground()
            }
            device.entitlements.record(listOf(bought("bad")))
            device.signIn("uid:b")
            device.entitlements.foreground()
            val launched = Device(previous = device)
            launched.pass(OLD)
            launched.entitlements.foreground()
            assertEquals(1, device.sent.size + launched.sent.size, "$person")
            assertEquals(listOf("bad"), device.rejected + launched.rejected, "$person")
        }
    }

    @Test
    fun aRestoreSendsARejectedPurchaseAgainAndRecordsItNoMore() = runTest {
        val device = rejecting("uid:a")
        device.purchasing.restoreOutcome = RestoreOutcome.Restored(listOf(bought("bad")))
        assertEquals(RestoreOutcome.NothingToRestore, device.entitlements.restore())
        assertEquals(2, device.sent.size)
        assertEquals(listOf("bad"), device.rejected)
        device.judge = { ACCEPTED }
        device.answer = { active("premium") }
        assertEquals(RestoreOutcome.Restored(listOf(bought("bad"))), device.entitlements.restore())
        device.pass(OLD)
        device.entitlements.foreground()
        assertEquals(4, device.sent.size)
    }

    @Test
    fun aNewVersionSendsARejectedPurchaseOnceMore() = runTest {
        for (person in listOf(null, "uid:a")) {
            val device = rejecting(person)
            val updated = Device(previous = device, version = "1.1.0")
            updated.judge = device.judge
            repeat(3) {
                updated.pass(OLD)
                updated.entitlements.foreground()
            }
            assertEquals(1, updated.sent.size, "$person")
            assertEquals(emptyList(), updated.rejected, "$person")
            val repaired = Device(previous = updated, version = "1.2.0")
            repaired.answer = { active("premium") }
            assertTrue(repaired.entitlements.foreground().isPremium, "$person")
            assertTrue(repaired.store.record.ownership.rejected.isEmpty(), "$person")
        }
    }

    @Test
    fun aRejectedPassTheStoreNoLongerReturnsIsSentForItsBuyerAfterAnUpdate() = runTest {
        for (person in listOf(null, "uid:a")) {
            val device = rejecting(person, bought("pass", "pass_30d", daysAgo = 31))
            device.purchasing.transactions = emptyList()
            val updated = Device(previous = device, version = "1.1.0")
            updated.isOnline = false
            updated.entitlements.foreground()
            updated.isOnline = true
            if (person != null) {
                updated.signIn("uid:b")
                updated.entitlements.foreground()
                assertEquals(emptyList(), updated.sent("uid:b"))
            }
            val before = updated.sent("uid:a").size
            updated.signIn("uid:a")
            updated.entitlements.foreground()
            assertEquals(before + 1, updated.sent("uid:a").size, "$person")
            assertTrue(updated.store.record.ownership.rejected.isEmpty(), "$person")
            assertEquals(emptyList(), updated.store.record.unsent, "$person")
        }
    }

    @Test
    fun aPurchaseThatCannotBecomeValidIsNotSentAfterAnUpdate() = runTest {
        for (reason in listOf("purchase_gone", "test_store")) {
            val updated = Device(previous = rejecting("uid:a", reason = reason), version = "1.1.0")
            updated.entitlements.foreground()
            assertEquals(emptyList(), updated.sent, reason)
        }
    }

    @Test
    fun anAnswerIsStillReadWhenOnlyARejectedPurchaseIsLeft() = runTest {
        val device = rejecting(null)
        device.read = GRANT
        device.pass(OLD)
        assertEquals(EntitlementSource.GRANT, device.entitlements.foreground().source)
        device.read = NONE
        device.pass(OLD)
        assertFalse(device.entitlements.foreground().isPremium)
    }

    @Test
    fun aPassTheServerRejectsLaterIsForgotten() = runTest {
        val device = Device()
        device.signIn(null)
        device.entitlements.record(listOf(bought("pass", "pass_30d", daysAgo = 31)))
        device.judge = { REJECTED }
        repeat(3) {
            device.pass(OLD)
            device.entitlements.foreground()
        }
        assertEquals(2, device.sent.size)
        assertEquals(listOf("pass"), device.rejected)
        assertEquals(emptyList(), device.remembered())
    }

    private suspend fun signedInAfter(body: String, wait: Duration = Duration.ZERO, product: String = "premium") = Device().apply {
        signIn(null)
        answer = { body }
        entitlements.record(listOf(bought("pass", "pass_30d", daysAgo = 31), bought("guest", product)))
        pass(wait)
        signIn("uid:b")
        entitlements.foreground()
    }

    @Test
    fun aSubscriptionWithoutAKnownEndDoesNotHoldAUsedUpPass() = runTest {
        val unknown = signedInAfter(NONE)
        assertEquals(listOf("pass"), unknown.sent("uid:b"))
        assertEquals(listOf("guest"), unknown.remembered())
        for (state in listOf("expired", "revoked")) {
            val ended = signedInAfter(active("premium", state = state))
            assertEquals(listOf("pass"), ended.sent("uid:b"), state)
            assertEquals(emptyList(), ended.remembered(), state)
        }
    }

    @Test
    fun aSubscriptionTheServerSaysIsRunningKeepsAUsedUpPassWithoutSendingIt() = runTest {
        val device = signedInAfter(active("premium"))
        assertEquals(emptyList(), device.sent("uid:b"))
        assertEquals(2, device.remembered().size)
        device.pass(Duration.ofDays(30))
        device.entitlements.foreground()
        assertEquals(emptyList(), device.sent("uid:b"))
        assertEquals(listOf("pass"), device.remembered())
    }

    @Test
    fun aLifetimePurchaseTheStoreNoLongerReturnsHoldsAUsedUpPassUnlessItWasRefunded() = runTest {
        assertEquals(emptyList(), signedInAfter(NONE, product = "forever").sent("uid:b"))
        val refunded = signedInAfter(active("forever", state = "revoked"), product = "forever")
        assertEquals(listOf("pass"), refunded.sent("uid:b"))
        assertEquals(emptyList(), refunded.remembered())
    }

    @Test
    fun theStrongestAnswerOfTheRequestsIsUsedWhenOnlyTheSentPurchasesCount() = runTest {
        val device = Device()
        device.signIn(null)
        device.answer = { if ("t0" in it) active("retired") else NONE }
        device.purchasing.transactions = (0..24).map { bought("t$it", "retired") }
        assertTrue(device.entitlements.foreground().isPremium)
    }

    private fun waiting(reason: String, premium: Boolean = false) = Device().apply {
        judge = { if (it == "wait") """{"status":"retry_later","reason":"$reason"}""" else ACCEPTED }
        answer = { if (premium) active("premium") else NONE }
        purchasing.transactions = listOf(bought("ended"), bought("wait"))
    }

    @Test
    fun aPurchaseTheServerPostponedIsSentOnceEachTimeTheAppOpens() = runTest {
        val device = waiting("payment_pending", premium = true)
        device.entitlements.foreground()
        assertEquals(listOf(listOf("ended", "wait")), device.sent.map { it.second })
        device.entitlements.foreground()
        assertEquals(listOf(listOf("ended", "wait"), listOf("wait")), device.sent.map { it.second })
        device.entitlements.refresh()
        device.entitlements.refresh()
        assertEquals(2, device.sent.size)
        assertEquals(listOf("wait"), device.store.record.unsent.map { it.originalId })
    }

    @Test
    fun aPurchaseThatDidNotReachTheServerIsSentOnceEachTimeTheAppOpens() = runTest {
        val device = Device()
        device.isOnline = false
        device.purchasing.transactions = listOf(bought("1"))
        device.entitlements.foreground()
        assertEquals(1, device.sent.size)
        device.entitlements.refresh()
        assertEquals(2, device.sent.size)
    }

    @Test
    fun aRestoreTellsAPostponedPurchaseFromABrokenConnection() = runTest {
        val network = RestoreOutcome.Failed(PurchaseFailure.Network)
        val outcomes = mapOf("payment_pending" to RestoreOutcome.NothingToRestore, "wrong_app" to RestoreOutcome.NothingToRestore, "store_unavailable" to network)
        for ((reason, outcome) in outcomes) {
            assertEquals(outcome, waiting(reason).entitlements.restore(), reason)
            assertEquals(network, waiting(reason).apply { isOnline = false }.entitlements.restore(), reason)
        }
    }

    @Test
    fun aPurchasePostponedForAnotherReasonDoesNotFailTheRestoreOfTheRest() = runTest {
        val device = waiting("store_unavailable")
        device.entitlements.foreground()
        device.purchasing.restoreOutcome = RestoreOutcome.Restored(listOf(bought("ended")))
        assertEquals(RestoreOutcome.NothingToRestore, device.entitlements.restore())
    }

    @Test
    fun aPurchaseTheStoreCannotConfirmNowKeepsItsLastAnswerWhileSignedOut() = runTest {
        val device = Device()
        device.signIn(null)
        device.purchasing.transactions = listOf(bought("wait", "retired"))
        device.answer = { active("retired") }
        assertTrue(device.entitlements.foreground().isPremium)
        device.answer = { NONE }
        device.judge = { """{"status":"retry_later","reason":"store_unavailable"}""" }
        device.pass(OLD)
        assertTrue(device.entitlements.foreground().isPremium)
        device.pass(Duration.ofDays(31))
        assertFalse(device.entitlements.foreground().isPremium)
    }

    @Test
    fun aSubscriptionTheStoreNoLongerReturnsIsNotSentForTheNextPerson() = runTest {
        val device = Device()
        device.signIn(null)
        device.entitlements.record(listOf(bought("guest")))
        device.purchasing.transactions = listOf(bought("another"))
        device.signIn("uid:b")
        device.entitlements.foreground()
        assertEquals(listOf("another"), device.sent("uid:b"))
        assertEquals(listOf("guest"), device.remembered())
        device.purchasing.transactions = listOf(bought("guest"))
        device.entitlements.foreground()
        assertEquals(listOf("another", "guest"), device.sent("uid:b"))
        assertEquals(emptyList(), device.remembered())
    }

    @Test
    fun aUsedUpPassIsSentUnlessAnotherPurchaseShowsThatTheAccountChanged() = runTest {
        val same = Device()
        same.signIn(null)
        same.entitlements.record(listOf(bought("pass", "pass_30d", daysAgo = 31)))
        same.signIn("uid:b")
        same.entitlements.foreground()
        assertEquals(listOf("pass"), same.sent("uid:b"))
        val changed = Device()
        changed.signIn(null)
        changed.answer = { active("premium") }
        changed.entitlements.record(listOf(bought("pass", "pass_30d", daysAgo = 31), bought("guest")))
        changed.signIn("uid:b")
        changed.entitlements.foreground()
        assertEquals(emptyList(), changed.sent("uid:b"))
        assertEquals(2, changed.remembered().size)
    }

    @Test
    fun aPurchaseThatNeverReachedTheServerFollowsTheSameRule() = runTest {
        val device = Device()
        device.signIn(null)
        device.isOnline = false
        device.entitlements.record(listOf(bought("guest")))
        device.isOnline = true
        device.signIn("uid:b")
        device.entitlements.foreground()
        assertEquals(emptyList(), device.sent("uid:b"))
        assertEquals(emptyList(), device.store.record.unsent)
        assertEquals(listOf("guest"), device.remembered())
    }

    @Test
    fun theStoreHearsOnlyAnswersThatSawThePurchases() = runTest {
        val device = Device()
        val heard = mutableListOf<Pair<Boolean, List<String>>>()
        val store = object : StorePurchasing by device.purchasing {
            override suspend fun serverAnswered(answer: ServerEntitlement, unchecked: List<StoreTransaction>) {
                heard += answer.active to unchecked.map { it.originalId }
            }
        }
        val entitlements = device.stack.purchases(Purchasing { store }, MemoryEntitlementStore(), { CATALOG }).entitlements
        device.signIn(null)
        device.purchasing.transactions = listOf(bought("pass", "pass_30d"))
        device.answer = { active("pass_30d") }
        entitlements.foreground()
        device.postStatus = 503
        device.pass(OLD)
        entitlements.foreground()
        device.pass(Duration.ofDays(31))
        entitlements.foreground()
        assertEquals(setOf(true), heard.map { it.first }.toSet())
        device.postStatus = 200
        device.answer = { NONE }
        device.judge = { """{"status":"retry_later","reason":"store_unavailable"}""" }
        entitlements.foreground()
        assertEquals(false to listOf("pass"), heard.last())
        device.judge = { ACCEPTED }
        device.pass(OLD)
        entitlements.foreground()
        assertEquals(false to emptyList(), heard.last())
    }

    @Test
    fun aStoreThatCannotBeReadDoesNotEndThePremium() = runTest {
        val device = Device()
        val store = object : StorePurchasing by device.purchasing {
            var isReadable = true
            override suspend fun currentTransactions(): List<StoreTransaction> =
                if (isReadable) device.purchasing.transactions else throw PurchaseFailure.StoreUnavailable
        }
        val entitlements = device.stack.purchases(Purchasing { store }, MemoryEntitlementStore(), { CATALOG }).entitlements
        device.signIn(null)
        device.purchasing.transactions = listOf(bought("1", "retired"))
        device.answer = { active("retired") }
        entitlements.foreground()
        store.isReadable = false
        device.pass(OLD)
        assertTrue(entitlements.foreground().isPremium)
    }

    private suspend fun leaving(next: String, mergedFrom: String? = null, signsOut: Boolean = false, merges: Set<String> = emptySet(), mergesStatus: Int = 200) = Device().apply {
        signIn("uid:a")
        postStatus = 503
        entitlements.record(listOf(bought("waited")))
        if (signsOut) {
            signIn(null)
            entitlements.foreground()
        }
        postStatus = 200
        this.merges = merges
        this.mergesStatus = mergesStatus
        signIn(next, mergedFrom)
        entitlements.foreground()
    }

    private fun Device.waits() = store.record.ownership.waiting["uid:a"]?.map { it.originalId }.orEmpty()

    @Test
    fun thePurchasesThatWaitMoveOnlyFromThePersonTheServerNames() = runTest {
        for (signsOut in listOf(false, true)) {
            val merged = leaving("uid:b", mergedFrom = "uid:a", signsOut = signsOut)
            assertEquals(listOf("waited"), merged.sent("uid:b"))
            assertTrue(merged.store.record.unsent.isEmpty() && merged.store.record.ownership.waiting.isEmpty() && merged.asked.isEmpty())
            val other = leaving("uid:b", mergedFrom = "uid:other", signsOut = signsOut)
            assertEquals(emptyList(), other.sent("uid:b"))
            assertEquals(listOf("waited"), other.waits())
        }
    }

    @Test
    fun aMergeWithoutANameIsAskedAndOnlyTheAnswerMoves() = runTest {
        val merged = leaving("uid:b", merges = setOf("uid:a"))
        assertEquals(listOf("uid:b" to listOf("uid:a")), merged.asked)
        assertEquals(listOf("waited"), merged.sent("uid:b"))
        assertTrue(merged.store.record.ownership.waiting.isEmpty())
        val other = leaving("uid:b")
        other.entitlements.foreground()
        other.entitlements.foreground()
        assertEquals(listOf("uid:b" to listOf("uid:a")), other.asked)
        assertEquals(emptyList(), other.sent("uid:b"))
        assertEquals(listOf("waited"), other.waits())
    }

    @Test
    fun aMergeIsAskedAgainAfterAFailureAnIdentityAndALaunch() = runTest {
        val device = leaving("uid:b", mergesStatus = 503)
        device.mergesStatus = 200
        device.entitlements.foreground()
        assertEquals(2, device.asked.size)
        device.signIn("uid:b")
        device.entitlements.foreground()
        assertEquals(3, device.asked.size)
        val launched = Device(previous = device)
        launched.merges = setOf("uid:a")
        launched.entitlements.foreground()
        assertEquals(listOf("uid:b" to listOf("uid:a")), launched.asked)
        assertEquals(listOf("waited"), launched.sent("uid:b"))
    }

    @Test
    fun nothingIsAskedWithoutAPersonOrPurchasesThatWait() = runTest {
        val device = leaving("uid:a")
        assertEquals(emptyList(), device.asked)
        val signedOut = leaving("uid:b")
        signedOut.asked.clear()
        signedOut.signIn(null)
        signedOut.entitlements.foreground()
        assertEquals(emptyList(), signedOut.asked)
    }

    @Test
    fun aReadThatLeavesOutThePurchaseOfAnotherPersonKeepsThePremiumOfTheStore() = runTest {
        val device = Device()
        device.signIn("uid:a")
        device.purchasing.transactions = listOf(bought("1"))
        device.purchasing.storeEntitlement = StoreEntitlement("premium", null)
        device.answer = { active("premium") }
        assertTrue(device.entitlements.foreground().isPremium)
        device.postStatus = 503
        device.pass(OLD)
        assertTrue(device.entitlements.foreground().isPremium)
        device.stack.me.refresh(force = true)
        assertTrue(device.entitlements.refresh(force = true).isPremium)
    }

    private fun cached(state: EntitlementState) = EntitlementCache(
        ServerEntitlement(state == EntitlementState.ACTIVE, EntitlementSource.STORE, "premium", state, START.plus(DAY), true, null), START.minus(Duration.ofHours(1)),
    )

    @Test
    fun thePremiumOfTheStoreIsAnsweredBeforeTheServerAndCorrectedByIt() = runBlocking {
        val device = Device(cached(EntitlementState.ACTIVE))
        val latch = CountDownLatch(1)
        device.held = latch
        device.purchasing.storeEntitlement = StoreEntitlement("premium", null)
        device.purchasing.transactions = listOf(bought("1"))
        device.answer = { active("premium", state = "revoked") }
        val reading = async(Dispatchers.Default) { device.entitlements.foreground() }
        val early = device.entitlements.ready(5.seconds)
        device.purchasing.storeEntitlement = null
        latch.countDown()
        reading.await()
        assertEquals(true, early?.isPremium)
        assertEquals(EntitlementState.REVOKED, device.entitlements.refresh().state)
    }

    @Test
    fun aRefundWaitsForTheServerAndAKeptPremiumDoesNot() = runBlocking {
        for (state in listOf(EntitlementState.REVOKED, EntitlementState.ACTIVE)) {
            val device = Device(cached(state))
            val latch = CountDownLatch(1)
            device.held = latch
            if (state == EntitlementState.REVOKED) device.purchasing.storeEntitlement = StoreEntitlement("premium", null)
            val reading = async(Dispatchers.Default) { device.entitlements.foreground() }
            val early = device.entitlements.ready(100.milliseconds)
            latch.countDown()
            reading.await()
            assertEquals(if (state == EntitlementState.ACTIVE) true else null, early?.isPremium, "$state")
        }
    }

    private suspend fun offline(after: Duration, body: String = active("premium", days = 1)) = Device().run {
        read = body
        entitlements.refresh()
        isOnline = false
        pass(after)
        entitlements.refresh()
    }

    @Test
    fun aSubscriptionStaysPremiumForThreeDaysWhenNothingCanBeRead() = runTest {
        val late = offline(Duration.ofDays(4).minusSeconds(1))
        assertTrue(late.isPremium)
        assertEquals(EntitlementState.GRACE, late.state)
        assertFalse(offline(Duration.ofDays(4)).isPremium)
    }

    @Test
    fun aRefundAnEndedOrACancelledSubscriptionHasNoGrace() = runTest {
        val over = listOf(active("premium", 1, "revoked"), active("premium", 1, "expired"), active("premium", 1, renews = false))
        for (body in over) {
            assertFalse(offline(Duration.ofDays(2), body).isPremium, body)
            val device = Device()
            device.purchasing.storeEntitlement = StoreEntitlement("premium", START.plus(DAY))
            device.read = body
            device.entitlements.refresh()
            device.isOnline = false
            device.purchasing.storeEntitlement = null
            device.pass(Duration.ofDays(2))
            assertFalse(device.entitlements.refresh().isPremium, body)
        }
    }

    @Test
    fun aSignedOutPersonWhoseSubscriptionEndedHasNoGraceWhileTheServerAnswers() = runTest {
        val device = Device()
        device.signIn(null)
        device.purchasing.storeEntitlement = StoreEntitlement("premium", START.plus(DAY))
        device.purchasing.transactions = listOf(bought("1"))
        device.answer = { active("premium", days = 1) }
        assertTrue(device.entitlements.foreground().isPremium)
        device.purchasing.storeEntitlement = null
        device.purchasing.transactions = emptyList()
        device.pass(Duration.ofDays(2))
        assertFalse(device.entitlements.foreground().isPremium)
        device.isOnline = false
        device.pass(OLD)
        assertFalse(device.entitlements.foreground().isPremium)
    }

    private companion object {
        val START: Instant = Instant.ofEpochMilli(1_800_000_000_000)
        val DAY: Duration = Duration.ofDays(1)
        val OLD: Duration = Duration.ofMinutes(16)
        const val NO_SIGN_IN = "no_sign_in"
        const val ACCEPTED = """{"status":"accepted","reason":null}"""
        const val REJECTED = """{"status":"rejected","reason":"purchase_gone"}"""
        const val NONE = """{"active":false,"source":null,"product_id":null,"state":"none","expires_at":null,"will_renew":null,"grant":null}"""
        const val GRANT = """{"active":true,"source":"grant","product_id":null,"state":"active","expires_at":1800604800000,"will_renew":null,"grant":{"kind":"platform","reason":"tester","until":1800604800000,"by":"owner"}}"""
        val CATALOG = PurchaseCatalog(
            mapOf(
                OfferingID.DEFAULT to listOf(
                    PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("premium", "annual")),
                    PurchaseCatalogPackage("forever", PurchasePlan.LIFETIME, android = PurchaseAndroidProduct("forever")),
                    PurchaseCatalogPackage(
                        "pass", PurchasePlan.PASS, android = PurchaseAndroidProduct("pass_30d"), passLength = PurchasePeriod(PurchasePeriodUnit.DAY, 30),
                    ),
                ),
            ),
        )

        fun active(product: String, days: Long = 30, state: String = "active", renews: Boolean = true): String =
            """{"active":${state == "active"},"source":"store","product_id":"$product","state":"$state","expires_at":${START.plus(Duration.ofDays(days)).toEpochMilli()},"will_renew":$renews,"grant":null}"""
    }
}
