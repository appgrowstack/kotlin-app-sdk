package com.appgrowstack.stack

import com.appgrowstack.environment.AppEnvironment

import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OwnerClaimTest {
    private val token = "Ab12Cd34Ef56Gh78Ij90Kl12Mn34Op56"
    private val app = AppGrowStackApp(version = "3.3.0", build = "120", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja", region = "JP")

    private fun stack(http: AppGrowStackHttp) =
        AppGrowStack("pk_KUdMabcdefghijklmnopqrst", emptyList(), installId = "a1b2c3d4-0000-4000-8000-00000000000f", app = app,
            clock = Clock.fixed(Instant.ofEpochSecond(1_800_000_000), ZoneOffset.UTC), deviceId = "abc", http = http, storage = MemoryAppGrowStackStorage())

    @Test
    fun onlyTheOwnerClaimPathOfAnHttpsLinkCarriesAToken() {
        assertEquals(token, AppGrowStackOwnerClaim.token("https://gohobishukan.com/app/owner-claim/$token"))
        assertEquals(token, AppGrowStackOwnerClaim.token("https://example.com/app/owner-claim/$token?from=qr"))
        assertNull(AppGrowStackOwnerClaim.token("http://gohobishukan.com/app/owner-claim/$token"))
        assertNull(AppGrowStackOwnerClaim.token("https://gohobishukan.com/app/owner-claim/short"))
        assertNull(AppGrowStackOwnerClaim.token("https://gohobishukan.com/app/owner-claim/$token/x"))
        assertNull(AppGrowStackOwnerClaim.token("https://gohobishukan.com/app/today"))
        assertNull(AppGrowStackOwnerClaim.token("not a url"))
    }

    @Test
    fun claimingSendsTheTokenOnceWithTheDeviceHeaders() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        val s = stack { sent += it; AppGrowStackResponse(200, "{}".toByteArray()) }
        assertTrue(s.claimOwner("https://gohobishukan.com/app/owner-claim/$token"))
        assertEquals(1, sent.size)
        assertTrue(sent.single().url.endsWith("/v1/people/me"))
        assertEquals(token, sent.single().headers["AppGrowStack-Owner-Claim"])
        assertEquals(s.deviceHash, sent.single().headers["AppGrowStack-Device"])
    }

    @Test
    fun otherLinksSendNothingAndAFailedAnswerIsFalse() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        var status = 200
        val s = stack { sent += it; AppGrowStackResponse(status, ByteArray(0)) }
        assertFalse(s.claimOwner("https://gohobishukan.com/app/today"))
        assertTrue(sent.isEmpty())
        status = 503
        assertFalse(s.claimOwner("https://gohobishukan.com/app/owner-claim/$token"))
    }
}
