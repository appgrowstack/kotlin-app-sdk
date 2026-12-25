package com.appgrowstack.campaign

import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.RestoreOutcome
import com.appgrowstack.campaign.testing.FakeRemoteScreenPurchasing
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
        assertEquals(28, files.size)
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
        val kind = RemoteScreenKind.of(p.getValue("kind").str())!!
        val inline = (p["inline_height"] as? JsonObject)?.let {
            it.getValue("min").str().toDouble()..it.getValue("max").str().toDouble()
        }
        val screenFacts = setup.getValue("screen_facts").jsonArray.map { it.str() }
        val screen = RemoteScreenSpec(p.getValue("screen").str(), p.getValue("sha256").str(), kind, "A".repeat(43) + "=", facts = screenFacts)
        val products = products(setup.getValue("products"))
        val facts = setup.getValue("facts").jsonObject.mapValues { it.value.jsonPrimitive }
        val flowStep = (setup["step"] as? JsonObject)?.let {
            RemoteScreenFlowStep(it.getValue("next").jsonArray.map { name -> name.str() }.toSet(), it.getValue("offer_banner").str().toBoolean())
        }
        val offer = (setup["offer"] as? JsonObject)?.let { RemoteScreenOffer.of(it)!! }
        val closable = setup["closable"]?.str()?.toBoolean() ?: true
        val request = RemoteScreenRequest(
            screen = screen,
            screens = mapOf(screen.id to screen),
            placement = p.getValue("placement").str(),
            campaign = p.getValue("campaign").str(),
            priceTier = p.getValue("price_tier").strOrNull(),
            setVersion = p.getValue("set_version").str().toInt(),
            facts = facts,
            inlineHeight = inline,
            paywall = RemoteScreenPaywallContext(closeButton = closable, step = flowStep, offer = offer),
        )
        val plan = RemoteScreenPlan(request, screen, File(""), CompletableDeferred(products), 0)
        val manifest = setup.getValue("manifest").jsonObject
        val actions = declared(manifest["actions"])
        val applied = setup["applied"]?.str()?.let { wire -> RemoteScreenApplyResult.entries.first { it.wire == wire } }
        val urlHosts = manifest.getValue("url_hosts").jsonArray.map { it.str() }.toSet()
        val storeAnswers = setup.getValue("store").jsonObject
        val store = FakeRemoteScreenPurchasing(
            products = mapOf(request.offering to products),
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
        val session = RemoteScreenHostMachine(plan, setup.getValue("lang").str(), setup.getValue("region").str(), actions, urlHosts, store, surface = (setup["surface"] as? JsonObject)?.let(::content), applies = declared(manifest["applies"]), onApply = { applied!! })
        case["context"]?.let { assertEquals(it, session.context(), "${file.name} context") }

        for ((index, stepJson) in case.getValue("steps").jsonArray.withIndex()) {
            val input = stepJson.jsonObject.getValue("input").jsonObject
            val expect = stepJson.jsonObject.getValue("expect").jsonObject
            val at = input.getValue("at_ms").str().toLong()
            val step = session.step(when (input.getValue("kind").str()) {
                "message" -> RemoteScreenHostInput.Message(at, input.getValue("message").str())
                "tick" -> RemoteScreenHostInput.Tick(at)
                "surface" -> RemoteScreenHostInput.Surface(at, content(input), input["turn"]?.str()?.toInt())
                "reset" -> RemoteScreenHostInput.Reset(at)
                "update" -> RemoteScreenHostInput.Update(
                    at, input.getValue("facts").jsonObject.mapValues { it.value.jsonPrimitive }, products(input.getValue("products")),
                )
                else -> RemoteScreenHostInput.NativeClose(at, RemoteScreenCloseHow.entries.first { it.wire == input.getValue("how").str() })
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

    private fun declared(json: JsonElement?): Map<String, RemoteScreenAppAction> = json?.jsonObject.orEmpty().mapValues { (_, action) ->
        RemoteScreenAppAction(action.jsonObject.getValue("args").jsonObject.mapValues { (_, arg) ->
            RemoteScreenActionArg(RemoteScreenActionArg.Kind.of(arg.jsonObject.getValue("type").str())!!, arg.jsonObject.getValue("required").str().toBoolean())
        })
    }

    private fun content(json: JsonObject) = AiSurfaceContent(
        AiSurfaceState.of(json.getValue("state").str())!!, json.getValue("operations").jsonArray.map { it.jsonObject },
    )

    private fun products(json: JsonElement): List<RemoteScreenProduct> = json.jsonArray.map { it.jsonObject }.map {
            RemoteScreenProduct(
                packageId = it.getValue("package_id").str(),
                productId = it.getValue("product_id").str(),
                price = it.getValue("price").str(),
                period = it.getValue("period").str(),
                hasIntroOffer = it.getValue("has_intro_offer").str().toBoolean(),
                pricePerMonth = it["price_per_month"]?.str(),
                priceAmountMicros = it["price_amount_micros"]?.str()?.toLong(),
                currencyCode = it["currency_code"]?.str(),
                introOffer = it["intro_offer"]?.jsonObject?.let { o ->
                    RemoteScreenIntroOffer(
                        o.getValue("price").str(), o.getValue("period").str(), o.getValue("period_count").str().toInt(),
                        o.getValue("cycles").str().toInt(), o.getValue("payment_mode").str(), o.getValue("renewal_price").str(),
                    )
                },
                commitment = it["commitment"]?.jsonObject?.let { o ->
                    RemoteScreenCommitment(
                        o.getValue("package_id").str(), o.getValue("price").str(), o.getValue("installments").str().toInt(),
                        o.getValue("total_price").str(),
                    )
                },
            )
        }
}
