package com.appgrowstack.screens

import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.RestoreOutcome
import com.appgrowstack.screens.testing.FakeScreenPurchasing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BridgeCasesTest {
    private val directory = File(javaClass.getResource("/cases/screens/bridge")!!.toURI())

    @Test
    fun everyBridgeCase() = runTest {
        val files = directory.listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }
        assertEquals(22, files.size)
        for (file in files) run(file)
    }

    private fun withoutCampaignVariant(json: JsonElement): JsonElement = when (json) {
        is JsonObject -> JsonObject(json.filterKeys { it != "variant" }.mapValues { withoutCampaignVariant(it.value) })
        is JsonArray -> JsonArray(json.map(::withoutCampaignVariant))
        else -> json
    }

    private fun JsonElement.str(): String = jsonPrimitive.content
    private fun JsonElement.strOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private suspend fun run(file: File) {
        val case = Json.parseToJsonElement(file.readText()).jsonObject
        val setup = case.getValue("setup").jsonObject
        val p = setup.getValue("plan").jsonObject
        val kind = ScreenKind.of(p.getValue("kind").str())!!
        val inline = (p["inline_height"] as? JsonObject)?.let {
            ScreenHeight(it.getValue("min").str().toDouble(), it.getValue("max").str().toDouble())
        }
        val screenFacts = setup.getValue("screen_facts").jsonArray.map { it.str() }
        val screen = ScreenBundleRef(p.getValue("screen").str(), p.getValue("sha256").str(), kind, "A".repeat(43) + "=", facts = screenFacts)
        val placement = ScreenPlacement(p.getValue("placement").str(), setOf(kind), screenFacts.toSet(), inline)
        val decision = ScreenDecision.Show(
            campaign = p.getValue("campaign").str(),
            screen = screen,
            screens = mapOf(screen.id to screen),
            setVersion = p.getValue("set_version").str().toInt(),
            priceTier = p.getValue("price_tier").strOrNull(),
        )
        val products = products(setup.getValue("products"))
        val facts = setup.getValue("facts").jsonObject.mapValues { it.value.jsonPrimitive }
        val plan = ScreenPlan(placement, decision, screen, File(""), CompletableDeferred(products), facts, 0)
        val manifest = setup.getValue("manifest").jsonObject
        val actions = manifest.getValue("actions").jsonObject.mapValues { (_, action) ->
            ScreenAction(action.jsonObject.getValue("args").jsonObject.mapValues { (_, arg) ->
                ScreenActionArg(ScreenArgType.of(arg.jsonObject.getValue("type").str())!!, arg.jsonObject.getValue("required").str().toBoolean())
            })
        }
        val urlHosts = manifest.getValue("url_hosts").jsonArray.map { it.str() }.toSet()
        val storeAnswers = setup.getValue("store").jsonObject
        val store = FakeScreenPurchasing(
            products = mapOf(decision.offering to products),
            purchaseOutcome = when (storeAnswers.getValue("purchase").str()) {
                "purchased" -> null
                "cancelled" -> PurchaseOutcome.Cancelled
                "pending" -> PurchaseOutcome.Pending
                else -> PurchaseOutcome.Failed(PurchaseFailure.Network)
            },
            restoreOutcome = when (storeAnswers.getValue("restore").str()) {
                "restored" -> RestoreOutcome.Restored(emptyList())
                "nothing" -> RestoreOutcome.NothingToRestore
                else -> RestoreOutcome.Failed(PurchaseFailure.Network)
            },
        ).purchases
        val flowStep = (setup["step"] as? JsonObject)?.let {
            ScreenFlowStep(it.getValue("next").jsonArray.map { name -> name.str() }.toSet(), it.getValue("offer_banner").str().toBoolean())
        }
        val offer = (setup["offer"] as? JsonObject)?.let { ScreenOffer.of(it)!! }
        val closable = setup["closable"]?.str()?.toBoolean() ?: true
        val session = ScreenSession(
            plan.copy(offer = offer, closable = closable), setup.getValue("lang").str(), setup.getValue("region").str(), actions, urlHosts, store, flowStep = flowStep,
        )
        case["context"]?.let { assertEquals(it, session.context(), "${file.name} context") }

        for ((index, stepJson) in case.getValue("steps").jsonArray.withIndex()) {
            val input = stepJson.jsonObject.getValue("input").jsonObject
            val expect = stepJson.jsonObject.getValue("expect").jsonObject
            val at = input.getValue("at_ms").str().toLong()
            val step = session.step(when (input.getValue("kind").str()) {
                "message" -> ScreenInput.Message(at, input.getValue("message").str())
                "tick" -> ScreenInput.Tick(at)
                "reset" -> ScreenInput.Reset(at)
                "update" -> ScreenInput.Update(
                    at, input.getValue("facts").jsonObject.mapValues { it.value.jsonPrimitive }, products(input.getValue("products")),
                )
                else -> ScreenInput.NativeClose(at, ScreenCloseHow.entries.first { it.wire == input.getValue("how").str() })
            })
            val where = "${file.name} step $index"
            val reply = expect.getValue("reply")
            if (reply is JsonNull) assertEquals(null, step.reply, where) else assertEquals(withoutCampaignVariant(reply), Json.parseToJsonElement(step.reply!!), where)
            assertEquals(expect["push"] ?: JsonNull, step.push?.json ?: JsonNull, "$where push")
            assertEquals(expect.getValue("effects"), JsonArray(step.effects.map { it.toJson() }), where)
            assertEquals(
                withoutCampaignVariant(expect.getValue("events")),
                JsonArray(step.events.map { JsonObject(mapOf("name" to JsonPrimitive(it.name), "props" to it.params)) }),
                where,
            )
            assertEquals(expect.getValue("phase").str(), step.phase.wire, where)
            assertTrue(step.paywallEvents.all { it.name.startsWith("paywall_") }, where)
        }
    }

    private fun products(json: JsonElement): List<ScreenProduct> = json.jsonArray.map { it.jsonObject }.map {
            ScreenProduct(
                packageId = it.getValue("package_id").str(),
                productId = it.getValue("product_id").str(),
                price = it.getValue("price").str(),
                period = it.getValue("period").str(),
                hasIntroOffer = it.getValue("has_intro_offer").str().toBoolean(),
                pricePerMonth = it["price_per_month"]?.str(),
                priceAmountMicros = it["price_amount_micros"]?.str()?.toLong(),
                currencyCode = it["currency_code"]?.str(),
                introOffer = it["intro_offer"]?.jsonObject?.let { o ->
                    ScreenIntroOffer(
                        o.getValue("price").str(), o.getValue("period").str(), o.getValue("period_count").str().toInt(),
                        o.getValue("cycles").str().toInt(), o.getValue("payment_mode").str(), o.getValue("renewal_price").str(),
                    )
                },
                commitment = it["commitment"]?.jsonObject?.let { o ->
                    ScreenCommitment(
                        o.getValue("package_id").str(), o.getValue("price").str(), o.getValue("installments").str().toInt(),
                        o.getValue("total_price").str(),
                    )
                },
            )
        }
}
