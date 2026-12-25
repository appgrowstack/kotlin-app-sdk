package com.appgrowstack.stack

import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.links.AttributionRequest
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.StoreTransaction
import com.appgrowstack.sessions.SessionBatch
import com.appgrowstack.sessions.SessionDevice
import com.appgrowstack.sessions.SessionDeviceInfo
import com.appgrowstack.sessions.SessionDiagnostic
import com.appgrowstack.sessions.SessionDiagnosticKind
import com.appgrowstack.sessions.SessionPlatform
import com.appgrowstack.sessions.SessionReplayUpload
import com.appgrowstack.sessions.SessionScreen
import com.appgrowstack.sessions.SessionSinkReply
import com.appgrowstack.stack.links.attributionResolver
import com.appgrowstack.stack.media.mediaPrivateUrls
import com.appgrowstack.stack.media.mediaSource
import com.appgrowstack.stack.notices.noticeSource
import com.appgrowstack.stack.notifications.notificationOpenReporter
import com.appgrowstack.stack.purchases.AppGrowStackEntitlementServer
import com.appgrowstack.stack.sessions.sessionDiagnosticSink
import com.appgrowstack.stack.sessions.sessionReplaySink
import com.appgrowstack.stack.sessions.sessionSink
import com.appgrowstack.stack.support.AppGrowStackSupportTransport
import com.appgrowstack.stack.support.MemorySupportTokenStore
import com.appgrowstack.stack.support.supportTransport
import com.appgrowstack.support.SupportCategory
import com.appgrowstack.support.SupportContext
import com.appgrowstack.support.SupportImage
import com.appgrowstack.support.SupportRequest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.net.URI
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal class Endpoint(val method: String, val path: String, val headers: List<String>) {
    fun accepts(path: String): Boolean {
        val expected = this.path.split("/")
        val actual = path.split("/")
        return expected.size == actual.size && expected.zip(actual).all { (e, a) -> if (e.startsWith(":")) a.isNotEmpty() else e == a }
    }

    companion object {
        val all: Map<String, Endpoint> by lazy {
            val text = requireNotNull(Endpoint::class.java.getResource("/cases/connector/endpoints.json")) { "run scripts/sync-cases.sh" }.readText()
            Json.parseToJsonElement(text).jsonObject.getValue("endpoints").jsonArray.map { it.jsonObject }.associate { json ->
                fun text(key: String) = json.getValue(key).jsonPrimitive.content
                text("name") to Endpoint(text("method"), text("path"), json.getValue("headers").jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }
}

internal class ConnectorCall(val endpoint: String, val note: String? = null, val run: suspend (AppGrowStack) -> Unit)

internal const val DIGEST: String = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
internal val START: Instant = Instant.ofEpochMilli(1_800_000_000_000)

private const val TICKET = "tkt_0123456789abcdef"
private const val SESSION = "ses_abcdefghijklmnopqrst"
private const val SESSION_LIVE = "sessionLive"

private val testerApp = AppGrowStackApp(version = "3.4.0", build = "340", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja")

private val batch = SessionBatch(
    SessionDevice(
        sessionId = SESSION, startedAt = 1_795_230_000_000, installId = "i1",
        info = SessionDeviceInfo(
            appVersion = "3.4.0", build = "340", environment = testerApp.environment, lang = "ja", region = "JP", timeZone = "Asia/Tokyo",
            osVersion = "16", deviceModel = "Pixel 9", screen = SessionScreen(412.0, 915.0, 2.625),
        ),
    ),
    seq = 0, events = emptyList(),
)

private val diagnostic = SessionDiagnostic(
    id = "dgn_abcdefghijklmnopqrst", kind = SessionDiagnosticKind.CRASH, installId = "i1", platform = SessionPlatform.ANDROID, appVersion = "3.4.0",
    build = "340", osVersion = "16", deviceModel = "Pixel 9", sdkVersion = "1.0.0", appBinary = null, periodFrom = 1_795_230_000_000,
    periodTo = 1_795_230_060_000, stack = emptyMap(),
)

private val supportContext = SupportContext(appVersion = "3.4.0", build = "340", osVersion = "16", deviceModel = "Pixel 9", channel = "playstore")

private fun support(stack: AppGrowStack): AppGrowStackSupportTransport = stack.supportTransport(tokens = MemorySupportTokenStore("t".repeat(43)))

private fun transaction(store: PurchaseStore) =
    StoreTransaction(store = store, productId = "p", originalId = "1", purchasedAt = START, signed = "signed")

private val connectorCalls: List<ConnectorCall> = listOf(
    ConnectorCall("recordAttribution") { it.attributionResolver().resolve(AttributionRequest("i1", appVersion = "3.4.0", firstOpenAt = 1)) },
    ConnectorCall("createTicket") { support(it).submit(SupportRequest(SupportCategory.BILLING, body = "b"), supportContext, "ja") },
    ConnectorCall("listTickets") { support(it).tickets() },
    ConnectorCall("postTicketMessage") { support(it).reply("b", TICKET) },
    ConnectorCall("uploadAttachment") { support(it).uploadImage(SupportImage(byteArrayOf(1), "image/jpeg"), TICKET) },
    ConnectorCall("createFeedback") { support(it).sendFeedback("t", context = supportContext, lang = "ja") },
    ConnectorCall("listArticles") { support(it).articles("ja") },
    ConnectorCall("notifyOpened") { it.notificationOpenReporter().report("snd_1") },
    ConnectorCall("getMe") { it.me.refresh() },
    ConnectorCall("getMe", "owner claim") { it.claimOwner("https://example.com/app/owner-claim/${"a".repeat(32)}") },
    ConnectorCall("postEntitlementTransactions") { AppGrowStackEntitlementServer(it).send(listOf(transaction(PurchaseStore.APP_STORE)), it.adoptedPerson(), emptyList()) },
    ConnectorCall("recordGooglePurchases") { AppGrowStackEntitlementServer(it).send(listOf(transaction(PurchaseStore.PLAY_STORE)), it.adoptedPerson(), emptyList()) },
    ConnectorCall("findMergedPeople") {
        it.adopt(AppGrowStackIdentity("uid:a", merged = false))
        AppGrowStackEntitlementServer(it).mergedPeople(setOf("uid:b"))
    },
    ConnectorCall("getMe", "entitlement") { AppGrowStackEntitlementServer(it).read() },
    ConnectorCall("postSessionBatch") { it.sessionSink().send(batch) },
    ConnectorCall("putSessionSegment") { it.sessionReplaySink().upload(SessionReplayUpload(SESSION, 3, "i1", "t", byteArrayOf(1))) },
    ConnectorCall("postSessionDiagnostic") { it.sessionDiagnosticSink().send(diagnostic) },
    ConnectorCall("getNoticeFeed") { it.noticeSource().feed() },
    ConnectorCall("readNotices") { it.noticeSource().markRead(listOf("n1")) },
    ConnectorCall("getMediaCatalog") { it.mediaSource().fetch(null) },
    ConnectorCall("createMediaPrivateUrls") { it.mediaPrivateUrls { "user" }.urls(listOf(DIGEST)) },
)

private val endpointsTheSdkDoesNotCall = setOf(
    "postEvents", "getNoticeImage", "getMediaPrivateFile", "createAiCall", "createOfferSignature",
    "pairPreviewDevice", "getPreviewCatalog", "getPreviewPattern", "getMySegments", "getMyEntitlement", "listOfferWindows",
)

private fun stack(http: AppGrowStackHttp) = AppGrowStack(
    "pk_KUdMabcdefghijklmnopqrst", emptyList(), AppGrowStackServer.Staging, "a1b2c3d4-0000-4000-8000-00000000000f",
    app = testerApp, http = http, storage = MemoryAppGrowStackStorage(),
)

class ConnectorEndpointsTest {
    private val calls = connectorCalls + campaignConnectorCalls

    @TestFactory
    fun theRequestMatchesTheContract(): List<DynamicTest> = calls.map { call ->
        DynamicTest.dynamicTest(listOfNotNull(call.endpoint, call.note).joinToString(" ")) {
            val endpoint = Endpoint.all.getValue(call.endpoint)
            val sent = mutableListOf<AppGrowStackRequest>()
            val stack = stack { sent += it; AppGrowStackResponse(503, ByteArray(0)) }
            runBlocking { runCatching { call.run(stack) } }
            val request = sent.single()
            val path = URI(request.url).path
            assertEquals(endpoint.method, request.method)
            assertTrue(endpoint.accepts(path), "$path is not ${endpoint.path}")
            assertEquals(emptyList(), endpoint.headers.filter { request.headers[it].isNullOrEmpty() }, "missing headers")
        }
    }

    @Test
    fun theLiveOfferCarriesTheHeadersOfTheContract() {
        val token = "1795900000." + "c".repeat(64)
        val url = "wss://api-staging.appgrowstack.com/v1/sessions/live"
        val stack = stack { AppGrowStackResponse(200, """{"replay":"buffer","live":{"token":"$token","url":"$url"}}""".toByteArray()) }
        val offer = requireNotNull((stack.sessionSink().send(batch) as SessionSinkReply.Accepted).live)
        val endpoint = Endpoint.all.getValue(SESSION_LIVE)
        assertTrue(endpoint.accepts(URI(offer.url).path))
        assertEquals(token, offer.token)
        assertEquals(listOf("Sec-WebSocket-Protocol"), endpoint.headers.filter { offer.headers[it].isNullOrEmpty() })
    }

    @Test
    fun everyEndpointIsCalledOrListedAsNotCalled() {
        val called = calls.map { it.endpoint }.toSet() + SESSION_LIVE
        assertEquals(emptySet(), called intersect endpointsTheSdkDoesNotCall)
        assertEquals(Endpoint.all.keys, called + endpointsTheSdkDoesNotCall)
    }
}
