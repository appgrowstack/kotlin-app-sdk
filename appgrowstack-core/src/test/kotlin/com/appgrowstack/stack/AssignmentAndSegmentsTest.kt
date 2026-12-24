package com.appgrowstack.stack

import com.appgrowstack.rules.SigningKey
import com.appgrowstack.environment.AppEnvironment

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AssignmentAndSegmentsTest {
    private val app = AppGrowStackApp(version = "3.3.0", build = "120", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja", region = "JP")

    @Test
    fun theAssignmentIsTheAndroidIdElseTheInstallId() {
        val withId = AppGrowStack("pk_x", emptyList(), installId = "AB", app = app, deviceId = "9774d56d682e549c", storage = MemoryAppGrowStackStorage())
        assertEquals("9774d56d682e549c", withId.assignmentId)
        assertEquals("android_id", withId.assignmentSource)
        val without = AppGrowStack("pk_x", emptyList(), installId = "AB", app = app, deviceId = " ", storage = MemoryAppGrowStackStorage())
        assertEquals("ab", without.assignmentId)
        assertEquals("install_id", without.assignmentSource)
    }

    private fun priced(experiment: String) =
        MemoryAppGrowStackStorage(me = """{"price":{"value":{"tier":"t4800","experiment":$experiment},"read_at":1800000000000}}""")

    @Test
    fun thePriceExperimentIsExposedOncePerLaunch() {
        val storage = priced("""{"experiment":"pricing-tier-up","variant":"up","layer":"pricing","propensity":0.5}""")
        val stack = AppGrowStack("pk_x", emptyList(), installId = "AB", app = app, storage = storage, deviceId = "d")
        assertEquals(AppGrowStackSegments.PriceExperiment("pricing-tier-up", "up", "pricing", 0.5), stack.segments.priceExperiment())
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
        val stack = AppGrowStack("pk_x", emptyList(), installId = "AB", app = app, storage = priced("null"))
        assertNull(stack.segments.priceExposure(setVersion = 1))
    }

    @Test
    fun aProductionServerWithoutSigningKeysIsAMisconfiguration() {
        fun stack(keys: List<SigningKey>, server: AppGrowStackServer = AppGrowStackServer.Production, reason: AppEnvironment.Reason = AppEnvironment.Reason.PLAY_STORE) =
            AppGrowStack("pk_x", keys, server, "AB", app = app.copy(environment = AppEnvironment(reason)), storage = MemoryAppGrowStackStorage())
        val keys = listOf("k1", "k2", "k3").map { SigningKey(it, ByteArray(32)) }
        assertEquals(AppGrowStackMisconfiguration.SIGNING_KEYS_MISSING, stack(emptyList()).misconfiguration)
        assertNull(stack(emptyList(), AppGrowStackServer.Staging, AppEnvironment.Reason.DEBUGGABLE).misconfiguration)
        assertNull(stack(keys).misconfiguration)
        assertEquals(listOf("k1", "k2"), stack(keys).signingKeys.map { it.id })
        assertFailsWith<IllegalStateException> { stack(emptyList(), reason = AppEnvironment.Reason.DEBUGGABLE) }
    }
}
