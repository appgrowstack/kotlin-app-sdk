package com.appgrowstack.campaign

import com.appgrowstack.purchases.PurchaseAndroidProduct
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.PurchaseStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class PaywallCasesTest {
    private fun files(name: String): List<File> =
        File(javaClass.getResource("/cases/paywall/$name")!!.toURI()).listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }

    private fun read(file: File): JsonObject = Json.parseToJsonElement(file.readText()).jsonObject

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    @Test
    fun everyGateCase() {
        val files = files("gate")
        assertEquals(18, files.size)
        for (file in files) expectGate(file.name, read(file))
    }

    @Test
    fun everyMinimalPaywallCaseSharedWithSwift() {
        val cases = Json.parseToJsonElement(javaClass.getResource("/parity/minimal-paywall.json")!!.readText()).jsonObject.getValue("cases").jsonArray
        assertEquals(8, cases.size)
        for (case in cases.map { it.jsonObject }) expectGate(case.text("name")!!, case)
    }

    private fun expectGate(name: String, case: JsonObject) {
        val placement = case.getValue("placement").jsonObject
        val input = PaywallGateInput(
            entitled = case.getValue("entitled").jsonPrimitive.boolean,
            placement = PaywallPlacement("p", PaywallGate.of(placement.text("fallback_gate"))!!, placement.getValue("for_entitled").jsonPrimitive.boolean),
            campaign = values(case["campaign"]),
            bundled = values(case["bundled"]),
            followUp = case.getValue("follow_up").jsonPrimitive.boolean,
            result = (case["result"] as? JsonObject)?.let { r ->
                PaywallShownResult(
                    PaywallShownKind.entries.first { it.wire == r.text("kind") },
                    r.text("follow_up")?.let { w -> PaywallFollowUpResult.entries.first { it.wire == w } },
                    r.text("minimal")?.let { w -> PaywallShownKind.entries.first { it.wire == w } },
                )
            },
            minimalClosable = case["minimal_closable"]?.jsonPrimitive?.boolean ?: false,
        )
        val d = PaywallRules.gate(input)
        val actual = buildJsonObject {
            put("shown", d.shown.wire)
            put("gate", d.gate?.wire)
            put("close_button_shown", d.closeButtonShown)
            put("back_closes", d.backCloses)
            put("follow_up", d.followUp.wire)
            put("back_to_original", d.backToOriginal)
            put("feature_called", d.featureCalled)
            put("outcome", d.outcome?.wire)
        }
        assertEquals(case.getValue("expect"), actual, name)
    }

    private fun values(element: JsonElement?): CampaignPaywall? {
        val o = element as? JsonObject ?: return null
        return CampaignPaywall(PaywallGate.of(o.text("gate")), PaywallCloseButton.of(o.text("close_button")), o.text("offering"))
    }

    private fun flow(element: JsonElement?): ScreenFlow? {
        val o = element as? JsonObject ?: return null
        return ScreenFlow(
            o.text("start")!!,
            o.getValue("steps").jsonObject.mapValues { (_, value) ->
                val s = value.jsonObject
                val screen = when (val raw = s["screen"]) {
                    is JsonObject -> CampaignScreenRef.Param(raw.text("param")!!)
                    else -> CampaignScreenRef.Id(raw!!.jsonPrimitive.content)
                }
                ScreenFlowStep(screen, s.text("offering"), s.text("offer"), (s["next"] as? JsonObject).orEmpty().mapValues { it.value.jsonPrimitive.content })
            },
        )
    }

    @Test
    fun everyFlowCase() {
        val files = files("flow")
        assertEquals(20, files.size)
        for (file in files) {
            val case = read(file)
            when (case.text("op")) {
                "step" -> {
                    val result = (case["result"] as? JsonObject)?.let { r ->
                        r.text("bridge")?.let { ScreenFlowInput.Bridge(it) } ?: ScreenFlowInput.Sdk(ScreenFlowResult.of(r.text("sdk")!!)!!)
                    }
                    val move = ScreenFlowRules.step(
                        flow(case["flow"]),
                        case.getValue("kinds").jsonObject.mapValues { RemoteScreenKind.of(it.value.jsonPrimitive.content)!! },
                        case.getValue("windows").jsonObject.mapValues { (_, v) -> (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(OfferWindowState::of) },
                        case.getValue("stack").jsonArray.map { it.jsonPrimitive.content },
                        result,
                    )
                    val actual = buildJsonObject {
                        put("error", move.error)
                        put("to", move.to)
                        put("skipped", JsonArray(move.skipped.map(::JsonPrimitive)))
                        put("presentation", move.presentation?.wire)
                        put("stack", JsonArray(move.stack.map(::JsonPrimitive)))
                        put("campaign_result", move.outcome?.wire)
                    }
                    assertEquals(case.getValue("expect"), actual, file.name)
                }
                "check" -> {
                    val offers = case.getValue("offers").jsonArray.map { o ->
                        val obj = o.jsonObject
                        ScreenFlowOffer(obj.text("id")!!, obj.text("offering"), (obj["window_minutes"] as? JsonPrimitive)?.content?.toIntOrNull())
                    }
                    val problems = ScreenFlowRules.check(flow(case["flow"])!!, offers, case.getValue("other_offer_steps").jsonArray.map { it.jsonPrimitive.content })
                    val actual = JsonArray(problems.map { buildJsonObject { put("check", it.check); put("step", it.step) } })
                    assertEquals(case.getValue("expect"), actual, file.name)
                }
                else -> error("unknown op in ${file.name}")
            }
        }
    }

    private fun window(element: JsonElement?): OfferWindow? {
        val o = element as? JsonObject ?: return null
        return OfferWindow(
            o.text("offer_id")!!,
            Instant.ofEpochMilli(o.getValue("started_at").jsonPrimitive.long),
            Instant.ofEpochMilli(o.getValue("ends_at").jsonPrimitive.long),
            OfferWindowState.of(o.text("state"))!!,
            (o["used_at"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.long?.let(Instant::ofEpochMilli),
        )
    }

    private fun json(w: OfferWindow?): JsonElement = w?.let {
        buildJsonObject {
            put("offer_id", it.offerId)
            put("started_at", it.startedAt.toEpochMilli())
            put("ends_at", it.endsAt.toEpochMilli())
            put("state", it.state.wire)
            put("used_at", it.usedAt?.toEpochMilli())
        }
    } ?: JsonNull

    private fun instant(case: JsonObject, key: String): Instant = Instant.ofEpochMilli(case.getValue(key).jsonPrimitive.long)

    @Test
    fun everyOfferWindowCase() {
        val files = files("offer-window")
        assertEquals(17, files.size)
        for (file in files) {
            val case = read(file)
            val actual: JsonElement = when (case.text("op")) {
                "state" -> OfferWindowRules.state(window(case["window"]), instant(case, "now"))?.let { JsonPrimitive(it.wire) } ?: JsonNull
                "start" -> json(
                    OfferWindowRules.start(
                        window(case["existing"]), case.text("offer_id")!!, instant(case, "started_at"), instant(case, "server_now"),
                        case.getValue("window_minutes").jsonPrimitive.content.toInt(),
                    ),
                )
                "merge" -> json(OfferWindowRules.merge(window(case["local"]), window(case["server"]), instant(case, "now")))
                "use" -> {
                    val packages = case.getValue("packages").jsonArray.map { p ->
                        val o = p.jsonObject
                        PurchaseCatalogPackage(
                            o.text("id")!!, PurchasePlan.of(o.text("plan")!!)!!, o.text("ios"),
                            (o["android"] as? JsonObject)?.let { PurchaseAndroidProduct(it.text("product")!!, it.text("base_plan")) },
                        )
                    }
                    val p = case.getValue("purchase").jsonObject
                    val purchase = OfferWindowPurchase(PurchaseStore.of(p.text("store")!!)!!, p.text("product_id")!!, p.text("base_plan"))
                    json(OfferWindowRules.use(window(case["window"]), packages, purchase, instant(case, "now")))
                }
                else -> error("unknown op in ${file.name}")
            }
            assertEquals(case.getValue("expect"), actual, file.name)
        }
    }
}
