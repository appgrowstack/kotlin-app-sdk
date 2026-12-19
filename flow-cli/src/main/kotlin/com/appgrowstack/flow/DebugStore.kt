package com.appgrowstack.flow

import com.appgrowstack.debug.DebugAnswer
import com.appgrowstack.debug.DebugClockOp
import com.appgrowstack.debug.DebugEntitlementKind
import com.appgrowstack.debug.DebugEntitlementOverride
import com.appgrowstack.debug.DebugGroup
import com.appgrowstack.debug.DebugMenu
import com.appgrowstack.debug.DebugOpening
import com.appgrowstack.debug.DebugQuestion
import com.appgrowstack.debug.MemoryDebugStorage
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.purchases.Entitlement
import com.appgrowstack.purchases.MemoryEntitlementStore
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.Purchasing
import com.appgrowstack.purchases.testing.FakePurchasing
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.debug.debugMenu
import com.appgrowstack.stack.debug.entitlementOverriding
import com.appgrowstack.stack.debug.envelopeDebug
import com.appgrowstack.stack.debug.purchaseSimulating
import com.appgrowstack.stack.purchases.AppGrowStackPurchases
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class DebugStore(private val env: Env) : Store {
    private var stack: AppGrowStack? = null
    private var debug: DebugMenu? = null
    private var purchases: AppGrowStackPurchases? = null
    private val fake = FakePurchasing()
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var buying: Deferred<PurchaseOutcome>? = null
    private var lastOutcome: JsonElement = JsonNull
    private val recorded = mutableListOf<String>()
    override val name = "debug"
    override val operations = listOf("launch", "open", "override_entitlement", "simulate", "clock", "purchase", "answer", "reset")

    override val state: JsonElement
        get() {
            val menu = debug ?: return JsonNull
            val visibility = menu.visibility.value
            val overrides = menu.effective
            val answer = purchases?.entitlements?.current ?: Entitlement.INITIAL
            val context = menu.envelopeDebug()
            return obj(
                "visibility" to obj(
                    "build" to JsonPrimitive(visibility.build.wire),
                    "groups" to JsonObject(DebugGroup.entries.associate { it.wire to JsonPrimitive(visibility.shows(it)) }),
                    "reads_overrides" to JsonPrimitive(visibility.readsOverrides),
                ),
                "open" to JsonPrimitive(menu.isOpen.value),
                "items" to JsonArray(menu.items.map { JsonPrimitive(it.id) }),
                "overrides" to obj(
                    "entitlement" to (overrides.entitlement?.let { obj("kind" to JsonPrimitive(it.kind.wire), "product_id" to str(it.productId)) } ?: JsonNull),
                    "purchase_simulation" to JsonPrimitive(overrides.purchaseSimulation),
                    "clock_offset_s" to JsonPrimitive(overrides.clockOffsetS),
                ),
                "context" to (context?.let { obj("overrides" to JsonArray(it.overrides.map(::JsonPrimitive)), "clock_offset_s" to (it.clockOffsetS?.let(::JsonPrimitive) ?: JsonNull)) } ?: JsonNull),
                "clock_now_ms" to JsonPrimitive(stack?.clock?.millis() ?: 0),
                "entitlement" to obj(
                    "is_premium" to JsonPrimitive(answer.isPremium),
                    "source" to JsonPrimitive(answer.source.wire),
                    "product_id" to str(answer.productId),
                    "plan" to str(answer.plan?.wire),
                ),
                "question" to (menu.question.value?.let { q ->
                    when (q) {
                        is DebugQuestion.Purchase -> obj("kind" to JsonPrimitive("purchase"), "product_id" to JsonPrimitive(q.productId))
                        DebugQuestion.Restore -> obj("kind" to JsonPrimitive("restore"))
                    }
                } ?: JsonNull),
                "store_purchases" to JsonPrimitive(fake.purchases.size),
                "last_outcome" to lastOutcome,
                "recorded" to JsonArray(recorded.map(::JsonPrimitive)),
            )
        }

    override fun run(op: String, args: JsonObject) {
        when (op) {
            "launch" -> launch(args)
            "open" -> {
                val via = args["via"].string?.let(DebugOpening::of) ?: throw FlowError("bad_args", "via")
                runBlocking { require().open(via) }
            }
            "override_entitlement" -> {
                val kind = args["kind"].string?.let { DebugEntitlementKind.of(it) ?: throw FlowError("bad_args", "kind") }
                require().overrideEntitlement(kind?.let { DebugEntitlementOverride(it, args["product_id"].string) })
                settle()
            }
            "simulate" -> require().simulatePurchases(args["on"].bool ?: throw FlowError("bad_args", "on"))
            "clock" -> {
                val clockOp = when {
                    args["add_s"] != null -> DebugClockOp.Add(args["add_s"].long ?: throw FlowError("bad_args", "add_s"))
                    args["set_at"] != null -> DebugClockOp.SetAt(args["set_at"].long ?: throw FlowError("bad_args", "set_at"))
                    args["reset"].bool == true -> DebugClockOp.Reset
                    else -> throw FlowError("bad_args", "add_s | set_at | reset")
                }
                require().moveClock(clockOp)
            }
            "purchase" -> {
                val resolver = purchases?.entitlements ?: throw FlowError("op_failed", "launch first")
                val pkg = PurchasePackage(
                    id = args["package_id"].string ?: throw FlowError("bad_args", "package_id"),
                    productId = args["product_id"].string ?: throw FlowError("bad_args", "product_id"),
                    plan = args["plan"].string?.let { PurchasePlan.of(it) } ?: throw FlowError("bad_args", "plan"),
                    price = "", priceAmountMicros = 0, currencyCode = "",
                    basePlan = args["base_plan"].string,
                )
                val started = scope.async { resolver.purchase(pkg) }
                buying = started
                runBlocking {
                    withTimeout(5_000) { while (require().question.value == null && !started.isCompleted) delay(5) }
                }
                if (started.isCompleted) finish()
            }
            "answer" -> {
                val answer = args["answer"].string?.let(DebugAnswer::of) ?: throw FlowError("bad_args", "answer")
                if (!require().answer(answer)) throw FlowError("op_failed", "no question for $answer")
                finish()
            }
            "reset" -> {
                val id = args["id"].string ?: throw FlowError("bad_args", "id")
                runBlocking { require().reset(id) }
            }
            else -> throw FlowError("unknown_op", op)
        }
    }

    private fun launch(args: JsonObject) {
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        recorded.clear()
        lastOutcome = JsonNull
        val reason = args["reason"].string?.let { AppEnvironment.Reason.of(it) ?: throw FlowError("bad_args", "reason") } ?: AppEnvironment.Reason.SIMULATOR
        val catalog = args["catalog"]?.let { PurchaseCatalog.of(it) } ?: PurchaseCatalog.EMPTY
        val created = env.stack(null, reason)
        lateinit var bought: AppGrowStackPurchases
        val menu = created.debugMenu(
            MemoryDebugStorage(),
            entitlements = { bought.entitlements },
            catalog = { catalog },
            analytics = { com.appgrowstack.analytics.AnalyticsClient { event -> recorded += event.name } },
            exit = {},
            scope = scope,
        )
        bought = AppGrowStackPurchases(
            created, Purchasing { fake }, MemoryEntitlementStore(), { catalog },
            overriding = menu.entitlementOverriding,
            simulating = menu.purchaseSimulating(PurchaseStore.APP_STORE, now = { created.clock.instant() }),
        )
        stack = created
        debug = menu
        purchases = bought
        runBlocking { bought.entitlements.foreground() }
    }

    private fun finish() {
        val started = buying ?: return
        val outcome = runBlocking { withTimeout(5_000) { started.await() } }
        buying = null
        lastOutcome = JsonPrimitive(
            when (outcome) {
                is PurchaseOutcome.Purchased -> "purchased"
                PurchaseOutcome.Cancelled -> "cancelled"
                PurchaseOutcome.Pending -> "pending"
                is PurchaseOutcome.Failed -> "failed"
            },
        )
    }

    private fun settle() {
        runBlocking { purchases?.entitlements?.refresh() }
    }

    private fun require(): DebugMenu = debug ?: throw FlowError("op_failed", "launch first")
}
