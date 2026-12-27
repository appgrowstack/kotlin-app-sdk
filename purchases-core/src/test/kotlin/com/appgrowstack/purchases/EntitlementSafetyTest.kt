package com.appgrowstack.purchases

import com.appgrowstack.purchases.testing.FakeEntitlementServer
import com.appgrowstack.purchases.testing.FakePurchasing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class EntitlementSafetyTest {
    private var now = Instant.ofEpochMilli(1_800_000_000_000)
    private val catalog = PurchaseCatalog(
        mapOf(
            OfferingID.DEFAULT to listOf(
                PurchaseCatalogPackage("yearly", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("premium", "annual")),
                PurchaseCatalogPackage("by_month", PurchasePlan.MONTHLY, android = PurchaseAndroidProduct("premium", "monthly")),
                PurchaseCatalogPackage("single", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("single", "annual")),
            ),
        ),
    )
    private val pkg = PurchasePackage("yearly", "premium", PurchasePlan.ANNUAL, "¥6,000", 6_000_000_000, "JPY", basePlan = "annual")

    private fun answer(expiresAt: Instant?, state: EntitlementState = EntitlementState.ACTIVE, product: String = "single", active: Boolean = true) =
        ServerEntitlement(active, EntitlementSource.STORE.takeIf { active }, product, state, expiresAt, true, null)

    private fun resolver(
        purchasing: StorePurchasing = FakePurchasing(),
        server: EntitlementServer = FakeEntitlementServer(),
        store: EntitlementStore = MemoryEntitlementStore(),
    ) = EntitlementResolver(purchasing, server, store, { now }, { catalog }, grace = Duration.ZERO)

    @Test
    fun anAnswerReadAfterNowIsReadAgain() = runTest {
        val server = FakeEntitlementServer()
        val store = MemoryEntitlementStore(EntitlementRecord(EntitlementCache(answer(now.plus(Duration.ofDays(90))), now.plus(Duration.ofDays(60)))))
        assertFalse(resolver(server = server, store = store).refresh().isPremium)
        assertEquals(1, server.reads)
    }

    @Test
    fun aFreshAnswerThatHasEndedIsReadAgain() = runTest {
        val server = FakeEntitlementServer(reachable = false)
        val store = MemoryEntitlementStore(EntitlementRecord(EntitlementCache(answer(now.minusSeconds(1)), now.minusSeconds(60))))
        assertFalse(resolver(server = server, store = store).refresh().isPremium)
        assertEquals(1, server.reads)
    }

    @Test
    fun aRenewalOrASecondPurchaseOfTheSameSubscriptionIsSent() = runTest {
        val server = FakeEntitlementServer(answer(now.plus(Duration.ofDays(30))))
        val first = FakePurchasing.transaction("single", originalId = "original", purchasedAt = now)
        val purchasing = FakePurchasing(transactions = listOf(first))
        val resolver = resolver(purchasing, server)
        resolver.foreground()
        resolver.foreground()
        assertEquals(1, server.sent.size)
        purchasing.transactions = listOf(first.copy(purchasedAt = now.plus(Duration.ofDays(30))))
        resolver.foreground()
        assertEquals(2, server.sent.size)
    }

    @Test
    fun aSecondPurchaseDuringAPurchaseOpensNoScreen() = runTest {
        val held = CompletableDeferred<PurchaseOutcome>()
        val fake = FakePurchasing()
        var opened = 0
        val purchasing = object : StorePurchasing by fake {
            override suspend fun purchase(pkg: PurchasePackage, option: PurchaseOption?): PurchaseOutcome {
                opened += 1
                return held.await()
            }
        }
        val resolver = resolver(purchasing)
        val first = async { resolver.purchase(pkg) }
        runCurrent()
        val second = async { resolver.purchase(pkg) }
        runCurrent()
        val bought = PurchaseOutcome.Purchased(FakePurchasing.transaction("premium"))
        held.complete(bought)
        assertEquals(1, opened)
        assertEquals(bought, first.await())
        assertEquals(PurchaseOutcome.Cancelled, second.await())
        assertEquals(bought, resolver.purchase(pkg))
    }

    @Test
    fun theBasePlanOfTheAnswerDecidesThePlan() = runTest {
        for ((basePlan, plan) in listOf("monthly" to PurchasePlan.MONTHLY, "annual" to PurchasePlan.ANNUAL)) {
            val json = """{"active":true,"source":"store","product_id":"premium","base_plan":"$basePlan","state":"active","expires_at":${now.plusSeconds(60).toEpochMilli()}}"""
            val answer = ServerEntitlement.parse(json)!!
            assertEquals(plan, resolver(server = FakeEntitlementServer(answer)).refresh().plan)
            assertEquals(basePlan, ServerEntitlement.of(answer.toJson())!!.basePlan)
        }
        for (missing in listOf("", "\"base_plan\":null,")) {
            assertNull(ServerEntitlement.parse("""{"active":true,"source":"store","product_id":"premium",$missing"state":"active"}""")!!.basePlan)
        }
    }

    @Test
    fun theOwnersOfThePurchasesAreKeptInTheFile() = runTest {
        val directory = Files.createTempDirectory("ownership").toFile()
        val purchase = FakePurchasing.transaction("single", originalId = "pass")
        val rejections = listOf(PurchaseRejection(purchase, "bad_signature", "uid:a", "1.0.0"), PurchaseRejection(purchase.copy(originalId = "none"), "malformed", null, null))
        val ownership = PurchaseOwnership(
            "uid:a", listOf(purchase), listOf("play_store:single:old"), mapOf("uid:b" to listOf(purchase)), rejections.associateBy { it.transaction.key }, setOf("play_store:single:held"),
        )
        FileEntitlementStore(directory).record = EntitlementRecord(ownership = ownership)
        assertEquals(ownership, FileEntitlementStore(directory).record.ownership)
        directory.deleteRecursively()
    }

    @Test
    fun aFileWhoseReplacementWasInterruptedIsRead() {
        val directory = Files.createTempDirectory("interrupted").toFile()
        val record = EntitlementRecord(unsent = listOf(FakePurchasing.transaction("single")))
        FileEntitlementStore(directory).record = record
        val file = directory.listFiles()!!.single()
        assertTrue(file.renameTo(directory.resolve(file.name + ".tmp")))
        assertEquals(record, FileEntitlementStore(directory).record)
        directory.deleteRecursively()
    }

    @Test
    fun thePurchasesOfTheVersionBeforeAreRead() {
        val directory = Files.createTempDirectory("before").toFile()
        val purchase = """{"store":"play_store","product_id":"single","original_id":"a","purchased_at":0,"expires_at":null,"environment":null,"signed":"a","base_plan":null}"""
        directory.resolve("purchases-entitlement.json").writeText("""{"cache":null,"unsent":[$purchase],"sent_key":"k"}""")
        val transaction = FakePurchasing.transaction("single", originalId = "a")
        assertEquals(EntitlementRecord(unsent = listOf(transaction), sentKey = "k"), FileEntitlementStore(directory).record)
        directory.deleteRecursively()
    }

    @Test
    fun aRefusedPurchaseIsReportedAndNotSentAgain() = runTest {
        val server = object : EntitlementServer {
            val sent = mutableListOf<List<String>>()

            override suspend fun read(): ServerEntitlement = ServerEntitlement.NONE

            override suspend fun send(asked: List<StoreTransaction>, person: String?, refreshing: List<StoreTransaction>): EntitlementSending {
                val transactions = asked + refreshing
                sent += transactions.map { it.originalId }
                return EntitlementSending(ServerEntitlement.NONE, rejected = transactions.filter { it.originalId == "bad" }.map { RejectedTransaction(it, "bad_signature") })
            }
        }
        val rejected = mutableListOf<RejectedTransaction>()
        val store = MemoryEntitlementStore()
        val purchasing = FakePurchasing(transactions = listOf("bad", "good").map { FakePurchasing.transaction("single", originalId = it) })
        fun launch() = EntitlementResolver(purchasing, server, store, { now }, { catalog }, onRejected = { rejected += it })
        launch().apply {
            foreground()
            foreground()
        }
        assertEquals(listOf(listOf("bad", "good")), server.sent)
        assertEquals(listOf("bad" to "bad_signature"), rejected.map { it.transaction.originalId to it.reason })
        launch().foreground()
        assertEquals(1, server.sent.size)
        assertEquals(emptyList(), store.record.unsent)
    }

    @Test
    fun theStoreHearsTheServerAnswerAndThePurchasesItDoesNotCover() = runTest {
        val fake = FakePurchasing()
        val heard = mutableListOf<Pair<Boolean, List<String>>>()
        val purchasing = object : StorePurchasing by fake {
            override suspend fun serverAnswered(answer: ServerEntitlement, unchecked: List<StoreTransaction>) {
                heard += answer.active to unchecked.map { it.originalId }
            }
        }
        val server = FakeEntitlementServer()
        val resolver = resolver(purchasing, server)
        resolver.refresh()
        assertEquals(listOf(false to emptyList()), heard)
        server.reachable = false
        resolver.record(listOf(FakePurchasing.transaction("single", originalId = "new")))
        assertEquals(false to listOf("new"), heard.last())
    }

    @Test
    fun aRestoreIsWhatTheServerSays() = runTest {
        val retired = FakePurchasing.transaction("retired")
        val server = FakeEntitlementServer(answer(now.plus(Duration.ofDays(30)), product = "retired"))
        val purchasing = FakePurchasing(restoreOutcome = RestoreOutcome.Restored(listOf(retired)))
        assertEquals(RestoreOutcome.Restored(listOf(retired)), resolver(purchasing, server).restore())
        server.answer = ServerEntitlement.NONE
        assertEquals(RestoreOutcome.NothingToRestore, resolver(purchasing, server).restore())
        server.reachable = false
        assertEquals(RestoreOutcome.Failed(PurchaseFailure.Network), resolver(purchasing, server).restore())
    }

    @Test
    fun aPaymentInGraceStaysPremiumUntilTheGraceEnds() = runTest {
        val ended = now.minus(Duration.ofDays(1)).toEpochMilli()
        val until = now.plus(Duration.ofDays(5))
        val grace = ServerEntitlement.parse(
            """{"active":true,"source":"store","product_id":"single","state":"grace","expires_at":$ended,"grace_until":${until.toEpochMilli()},"will_renew":true,"grant":null}""",
        )!!
        val server = FakeEntitlementServer(reachable = false)
        val resolver = resolver(server = server, store = MemoryEntitlementStore(EntitlementRecord(EntitlementCache(grace, now))))
        now = now.plus(Duration.ofDays(4))
        assertEquals(EntitlementState.GRACE, resolver.refresh().state)
        assertTrue(resolver.current.isPremium)
        now = until
        assertFalse(resolver.refresh().isPremium)
        val patient = EntitlementResolver(
            FakePurchasing(), server, MemoryEntitlementStore(EntitlementRecord(EntitlementCache(grace, now))), { now }, { catalog }, grace = Duration.ofDays(1),
        )
        now = until.plus(Duration.ofDays(1)).minusSeconds(1)
        assertTrue(patient.refresh().isPremium)
        now = until.plus(Duration.ofDays(1))
        assertFalse(patient.refresh().isPremium)
    }

    @Test
    fun anUnknownSourceOrGrantKindKeepsTheRestOfTheAnswer() {
        val answer = ServerEntitlement.parse(
            """{"active":true,"source":"voucher","product_id":"single","state":"active","expires_at":null,"will_renew":null,"grant":{"kind":"team","reason":"r"}}""",
        )!!
        assertTrue(answer.active)
        assertNull(answer.source)
        assertNull(answer.grant)
        assertEquals("single", answer.productId)
        assertNull(ServerEntitlement.parse("""{"active":true,"source":"local","state":"active"}""")!!.source)
    }

    @Test
    fun aProductWithTwoPlansAnswersThePlanOnlyWhenItIsKnown() = runTest {
        assertNull(catalog.plan("premium"))
        assertEquals(PurchasePlan.ANNUAL, catalog.plan("single"))
        assertEquals(PurchasePlan.MONTHLY, catalog.plan("premium", "monthly"))
        val server = FakeEntitlementServer(answer(now.plus(Duration.ofDays(30)), product = "premium"))
        assertNull(resolver(server = server).refresh().plan)
        val known = FakePurchasing(storeEntitlement = StoreEntitlement("premium", basePlan = "monthly"))
        assertEquals(PurchasePlan.MONTHLY, resolver(known, server).refresh().plan)
    }

    @Test
    fun aPassBoughtWhileOneRunsAddsItsDays() {
        val pass = PurchaseCatalogPackage("pass", PurchasePlan.PASS, "pass_30d", PurchaseAndroidProduct("pass_30d"), PurchasePeriod(PurchasePeriodUnit.DAY, 30))
        val sold = PurchaseCatalog(mapOf(OfferingID.DEFAULT to listOf(pass)))
        val first = FakePurchasing.transaction("pass_30d", originalId = "a", purchasedAt = now)
        val second = FakePurchasing.transaction("pass_30d", originalId = "b", purchasedAt = now.plus(Duration.ofDays(10)))
        val owned = StoreEntitlement.strongest(listOf(second, first, second), sold, now.plus(Duration.ofDays(11)))
        assertEquals(now.plus(Duration.ofDays(60)), owned!!.expiresAt)
    }
}
