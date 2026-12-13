package com.appgrowstack.stack

import com.appgrowstack.environment.AppEnvironment

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SignatureAndSegmentsTest {
    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun rfc8032Vectors() {
        val pub1 = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        val sig1 = hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b")
        assertTrue(Ed25519.verify(pub1, ByteArray(0), sig1))
        assertFalse(Ed25519.verify(pub1, byteArrayOf(1), sig1))
        val pub2 = hex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c")
        val sig2 = hex("92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00")
        assertTrue(Ed25519.verify(pub2, byteArrayOf(0x72), sig2))
        assertFalse(Ed25519.verify(pub2, byteArrayOf(0x72), sig2.copyOf().also { it[63] = (it[63] + 1).toByte() }))
    }

    private class JdkKey {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val raw: ByteArray = pair.public.encoded.takeLast(32).toByteArray()
        fun sign(message: ByteArray): ByteArray = Signature.getInstance("Ed25519").run { initSign(pair.private); update(message); sign() }
    }

    @Test
    fun agreesWithTheJdk() {
        val key = JdkKey()
        repeat(10) {
            val message = Random.nextBytes(Random.nextInt(0, 300))
            val signature = key.sign(message)
            assertTrue(Ed25519.verify(key.raw, message, signature))
            assertFalse(Ed25519.verify(key.raw, message + byteArrayOf(0), signature))
        }
    }

    private fun signed(set: String, key: JdkKey, keyId: String = "k1"): String {
        val canonical = AppGrowStackSignature.canonical(Json.parseToJsonElement(set))
        val signature = Base64.getEncoder().encodeToString(key.sign(canonical.toByteArray()))
        return set.trimEnd().removeSuffix("}") + ""","signature":"$signature","key_id":"$keyId"}"""
    }

    @Test
    fun aSetVerifiesWithEitherKeyAndWhateverItsKeyOrder() {
        val current = JdkKey()
        val next = JdkKey()
        val set = """{"version":4,"schema_version":1,"project":"p","flags":{"b":{"type":"string","default":"é\n"},"a":{"type":"int","default":3}}}"""
        val check = AppGrowStackSignature(listOf(Base64.getEncoder().encodeToString(current.raw), Base64.getEncoder().encodeToString(next.raw)))
        assertTrue(check.verify(signed(set, current)))
        assertTrue(check.verify(signed(set, next)))
        val reordered = signed(set, current).replace("{\"version\":4,\"schema_version\":1,", "{ \"schema_version\": 1, \"version\": 4, ")
        assertTrue(check.verify(reordered))
        assertFalse(check.verify(signed(set, current).replace("\"default\":3", "\"default\":4")))
        assertFalse(check.verify(set))
        assertFalse(check.verify(signed(set, JdkKey())))
    }

    @Test
    fun theSharedSigningCase() {
        val case = Json.parseToJsonElement(File(javaClass.getResource("/cases/signing/set.json")!!.toURI()).readText()).jsonObject
        val set = case.getValue("set").jsonObject
        val canonical = AppGrowStackSignature.canonical(set)
        assertEquals(case.getValue("canonical").jsonPrimitive.content, canonical)
        assertEquals(case.getValue("canonical_utf8_hex").jsonPrimitive.content, canonical.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) })
        val signed = JsonObject(set + mapOf("signature" to case.getValue("signature"), "key_id" to case.getValue("key_id"))).toString()
        assertTrue(AppGrowStackSignature(listOf(case.getValue("public_key").jsonPrimitive.content)).verify(signed))
        assertFalse(AppGrowStackSignature(listOf(case.getValue("public_key").jsonPrimitive.content)).verify(signed.replace("gamification-app", "gamification-apq")))
    }

    @Test
    fun canonicalForm() {
        assertEquals("""{"a":[1,2.5,true,null],"b":"x\"y"}""", AppGrowStackSignature.canonical(Json.parseToJsonElement("""{ "b": "x\"y", "a": [1.0, 2.50, true, null] }""")))
    }

    private val app = AppGrowStackApp(version = "3.3.0", build = "120", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja", region = "JP")

    @Test
    fun theAssignmentIsTheAndroidIdElseTheInstallId() {
        val withId = AppGrowStack("pk_x", installId = "AB", app = app, deviceId = "9774d56d682e549c", storage = MemoryAppGrowStackStorage())
        assertEquals("9774d56d682e549c", withId.assignmentId)
        assertEquals("android_id", withId.assignmentSource)
        val without = AppGrowStack("pk_x", installId = "AB", app = app, deviceId = " ", storage = MemoryAppGrowStackStorage())
        assertEquals("ab", without.assignmentId)
        assertEquals("install_id", without.assignmentSource)
        assertNull(without.setVerifier)
    }

    @Test
    fun segmentsAreFetchedKeptAndFetchedAgainAfterAnHour() = runTest {
        var now = Instant.parse("2026-12-10T03:00:00Z")
        val clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant() = now
        }
        val sent = mutableListOf<AppGrowStackRequest>()
        val storage = MemoryAppGrowStackStorage()
        val body = """{"segments":["power_free","Bad Id"],"price_tier":"t4800","computed_at":"2026-12-10T03:00:00Z"}"""
        val stack = AppGrowStack("pk_x", installId = "AB", app = app, clock = clock, storage = storage, deviceId = "d",
            http = { sent += it; AppGrowStackResponse(200, body.toByteArray()) })
        assertEquals(emptySet(), stack.segments.ids())
        assertTrue(stack.segments.refreshIfStale())
        assertEquals(setOf("power_free"), stack.segments.ids())
        assertEquals("t4800", stack.segments.priceTier())
        assertEquals("https://api.appgrowstack.com/v1/people/me/segments", sent.single().url)
        assertEquals("android/3.3.0/${AppGrowStackSdk.NAME}/${AppGrowStackSdk.VERSION}", sent.single().headers["AppGrowStack-Client"])
        assertEquals("Bearer pk_x", sent.single().headers["Authorization"])
        assertEquals("ab", sent.single().headers["AppGrowStack-Install"])
        assertEquals("android_id:d", sent.single().headers["AppGrowStack-Assignment"])
        assertNull(sent.single().headers["AppGrowStack-Storefront"])

        now = now.plusSeconds(59 * 60)
        assertFalse(stack.segments.refreshIfStale())
        now = now.plusSeconds(2 * 60)
        assertTrue(stack.segments.refreshIfStale())
        assertEquals(2, sent.size)

        val next = AppGrowStack("pk_x", installId = "AB", app = app, clock = clock, storage = storage, http = { error("no network") })
        assertEquals(setOf("power_free"), next.segments.ids())
        assertFalse(next.segments.refreshIfStale())
    }

    @Test
    fun aFailedFetchKeepsWhatIsOnHand() = runTest {
        val storage = MemoryAppGrowStackStorage(segments = """{"segments":["paid"],"price_tier":null}""")
        val stack = AppGrowStack("pk_x", installId = "AB", app = app, storage = storage, http = { AppGrowStackResponse(503, ByteArray(0)) })
        assertFalse(stack.segments.refreshIfStale())
        assertEquals(setOf("paid"), stack.segments.ids())
        assertNull(stack.segments.priceTier())
    }

    @Test
    fun thePriceExperimentIsExposedOncePerLaunch() {
        val body = """{"segments":[],"price_tier":"t4800","price_experiment":{"experiment":"pricing-tier-up","variant":"up","layer":"pricing","propensity":0.5}}"""
        val stack = AppGrowStack("pk_x", installId = "AB", app = app, storage = MemoryAppGrowStackStorage(segments = body), deviceId = "d")
        assertEquals(AppGrowStackSegments.PriceExperiment("pricing-tier-up", "up", "pricing", 0.5), stack.segments.membership.priceExperiment)
        val exposed = assertNotNull(stack.segments.priceExposure(setVersion = 12))
        assertEquals(AppGrowStackSegments.EXPERIMENT_EXPOSED, exposed.name)
        assertEquals(
            mapOf(
                "experiment" to "pricing-tier-up", "variant" to "up", "layer" to "pricing", "key" to "pricing.tier", "set_version" to "12",
                "propensity" to "0.5", "policy_version" to "12", "assignment_source" to "android_id", "surface" to "price",
            ),
            exposed.params.mapValues { (it.value as kotlinx.serialization.json.JsonPrimitive).content },
        )
        assertNull(stack.segments.priceExposure(setVersion = 12))
    }

    @Test
    fun noPriceExperimentSendsNothing() {
        val stack = AppGrowStack("pk_x", installId = "AB", app = app, storage = MemoryAppGrowStackStorage(segments = """{"segments":[],"price_tier":"t4800"}"""))
        assertNull(stack.segments.priceExposure(setVersion = 1))
    }
}
