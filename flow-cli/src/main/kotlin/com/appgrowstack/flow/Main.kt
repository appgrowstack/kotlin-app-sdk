package com.appgrowstack.flow

import com.appgrowstack.environment.AppEnvironment

import com.appgrowstack.campaign.BundledCampaignSetFetcher
import com.appgrowstack.config.RemoteConfigValues
import com.appgrowstack.config.BundledConfigSetSource
import com.appgrowstack.config.ConfigFlagType
import com.appgrowstack.config.InMemoryConfigStorage
import com.appgrowstack.media.InMemoryMediaCatalogStorage
import com.appgrowstack.media.MediaAppearance
import com.appgrowstack.media.MediaFileStore
import com.appgrowstack.media.MediaLibrary
import com.appgrowstack.media.MediaPickResult
import com.appgrowstack.media.MediaResult
import com.appgrowstack.links.AppLinks
import com.appgrowstack.links.AppRouteDestination
import com.appgrowstack.links.AppRouteNeed
import com.appgrowstack.links.AppRoutes
import com.appgrowstack.links.AppRoutesFile
import com.appgrowstack.links.Attribution
import com.appgrowstack.links.InMemoryAppLinksStorage
import com.appgrowstack.links.LinkEventValue
import com.appgrowstack.links.LinkFactValue
import com.appgrowstack.purchases.Entitlement
import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.MemoryEntitlementStore
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.Purchasing
import com.appgrowstack.purchases.StoreEntitlement
import com.appgrowstack.purchases.StoreTransaction
import com.appgrowstack.purchases.testing.FakePurchasing
import com.appgrowstack.stack.purchases.AppGrowStackPurchases
import com.appgrowstack.campaign.MemoryOfferWindowStorage
import com.appgrowstack.campaign.OfferWindows
import com.appgrowstack.campaign.CampaignTimedOffer
import com.appgrowstack.stack.campaign.AppGrowStackOfferWindowServer
import com.appgrowstack.sessions.AppSessions
import com.appgrowstack.sessions.SessionDeviceInfo
import com.appgrowstack.sessions.SessionPlatform
import com.appgrowstack.sessions.SessionScreen
import com.appgrowstack.sessions.SessionValue
import com.appgrowstack.sessions.testing.DirectExecutor
import com.appgrowstack.sessions.testing.FakeSessionClock
import com.appgrowstack.sessions.testing.InMemorySessionStateStore
import com.appgrowstack.sessions.testing.SequenceSessionIds
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.AppGrowStackHttp
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.AppGrowStackResponse
import com.appgrowstack.stack.MemoryAppGrowStackStorage
import com.appgrowstack.stack.config.configAssignment
import com.appgrowstack.stack.config.configFacts
import com.appgrowstack.stack.config.configSource
import com.appgrowstack.stack.media.startMedia
import com.appgrowstack.stack.sessions.sessionSink
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class FlowError(val code: String, message: String) : Exception(message)

fun text(value: JsonElement): String = when (value) {
    is JsonNull -> "null"
    is JsonObject -> value.keys.sorted().joinToString(",", "{", "}") { quote(it) + ":" + text(value.getValue(it)) }
    is JsonArray -> value.joinToString(",", "[", "]") { text(it) }
    is JsonPrimitive -> when {
        value.isString -> quote(value.content)
        value.booleanOrNull != null -> value.content
        value.longOrNull != null -> value.content
        else -> number(value.content.toDouble())
    }
}

fun number(d: Double): String =
    if (d == Math.rint(d) && Math.abs(d) < 1e15) d.toLong().toString() else d.toString()

fun quote(s: String): String = buildString {
    append('"')
    for (c in s) {
        when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
    }
    append('"')
}

fun obj(vararg pairs: Pair<String, JsonElement>): JsonObject = JsonObject(mapOf(*pairs))
fun str(s: String?): JsonElement = if (s == null) JsonNull else JsonPrimitive(s)
fun parse(s: String): JsonElement = Json.parseToJsonElement(s)
val JsonElement?.string: String? get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
val JsonElement?.long: Long? get() = (this as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.takeIf { d -> d == Math.rint(d) }?.toLong() }
val JsonElement?.bool: Boolean? get() = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

class FlowClock(private val ms: () -> Long) : Clock() {
    override fun getZone(): ZoneId = ZoneId.systemDefault()
    override fun withZone(zone: ZoneId): Clock = this
    override fun instant(): Instant = Instant.ofEpochMilli(ms())
}

class Env {
    val lock = Any()
    val clock = FakeSessionClock(1_795_230_000_000)
    val answers = ArrayDeque<Triple<Int, String, Map<String, String>>>()
    val requests = mutableListOf<JsonElement>()
    val records = mutableListOf<JsonElement>()
    val stackStorage = MemoryAppGrowStackStorage(deviceId = "flow-device")
    val configStorage = InMemoryConfigStorage()
    val sessionStore = InMemorySessionStateStore()
    val mediaStorage = InMemoryMediaCatalogStorage()
    val mediaRoot: java.io.File = java.nio.file.Files.createTempDirectory("sdk-flow-media").toFile()

    fun record(name: String, params: JsonElement): Unit = synchronized(lock) { records.add(obj("name" to JsonPrimitive(name), "params" to params)) }

    val state: JsonElement
        get() = synchronized(lock) {
            obj(
                "now_ms" to JsonPrimitive(clock.nowMs()),
                "requests" to JsonArray(requests.toList()),
                "records" to JsonArray(records.toList()),
                "answers_left" to JsonPrimitive(answers.size),
            )
        }

    val http = AppGrowStackHttp { request ->
        val headers = mutableMapOf<String, JsonElement>()
        for (name in listOf("If-None-Match", "Content-Type")) {
            request.headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.let { headers[name] = JsonPrimitive(it.value) }
        }
        val entry = mutableMapOf<String, JsonElement>(
            "method" to JsonPrimitive(request.method),
            "path" to JsonPrimitive(URI(request.url).path),
            "headers" to JsonObject(headers),
        )
        request.body?.let { entry["body"] = JsonPrimitive(it.toString(Charsets.UTF_8)) }
        val answer = synchronized(lock) {
            requests.add(JsonObject(entry))
            answers.removeFirstOrNull()
        }
        if (answer == null || answer.first == 0) throw IOException("offline")
        AppGrowStackResponse(answer.first, answer.second.toByteArray(Charsets.UTF_8), answer.third.mapKeys { it.key.lowercase() })
    }

    fun stack(firstSeenMs: Long?, reason: AppEnvironment.Reason = AppEnvironment.Reason.SIMULATOR): AppGrowStack = AppGrowStack(
        publicKey = "pk_flow",
        signingKeys = emptyList(),
        server = AppGrowStackServer.Staging,
        installId = "flow-install",
        firstSeenAt = firstSeenMs?.let { Instant.ofEpochMilli(it) },
        app = AppGrowStackApp("2.0.0", "200", AppEnvironment(reason), "ja", "JP", platform = "ios"),
        clock = FlowClock { clock.nowMs() },
        storage = stackStorage,
        http = http,
    )
}

interface Store {
    val name: String
    val operations: List<String>
    val state: JsonElement
    fun run(op: String, args: JsonObject)
}

class EnvStore(private val env: Env) : Store {
    override val name = "env"
    override val operations = listOf("answer", "clock", "advance", "clear")
    override val state: JsonElement get() = env.state

    override fun run(op: String, args: JsonObject) {
        when (op) {
            "answer" -> {
                val status = args["status"].long?.toInt() ?: 200
                val body = args["body"]?.let { it.string ?: text(it) } ?: ""
                val headers = (args["headers"] as? JsonObject)?.mapValues { it.value.string ?: "" } ?: emptyMap()
                synchronized(env.lock) { env.answers.addLast(Triple(status, body, headers)) }
            }
            "clock" -> env.clock.set(args["now_ms"].long ?: throw FlowError("bad_args", "now_ms"))
            "advance" -> env.clock.advance(args["ms"].long ?: 0)
            "clear" -> synchronized(env.lock) { env.requests.clear(); env.records.clear() }
            else -> throw FlowError("unknown_op", op)
        }
    }
}

class ConfigStore(private val env: Env) : Store {
    private var config: RemoteConfigValues? = null
    private var lastRead: JsonElement = JsonNull
    private var lastRefresh: JsonElement = JsonNull
    override val name = "config"
    override val operations = listOf("launch", "refresh", "read")

    override val state: JsonElement
        get() {
            val stored = runBlocking { env.configStorage.load() }?.let { (text, etag) ->
                obj("etag" to str(etag), "version" to (runCatching { parse(text).jsonObject["version"] }.getOrNull() ?: JsonNull))
            } ?: JsonNull
            return obj("stored" to stored, "set_version" to JsonPrimitive(config?.setVersion ?: 0), "last_read" to lastRead, "last_refresh" to lastRefresh)
        }

    override fun run(op: String, args: JsonObject) {
        when (op) {
            "launch" -> {
                val stack = env.stack(args["first_seen_ms"].long)
                val bundledText = args["bundled"]?.takeIf { it !is JsonNull }?.let { text(it) }
                val bundled = bundledText?.let { t -> BundledConfigSetSource { t } }
                val fallback = if (args["fallback"].bool == true) bundled else null
                val created = RemoteConfigValues(
                    source = stack.configSource(fallback),
                    storage = env.configStorage,
                    bundled = bundledText?.let { t -> { t } },
                    assignment = { com.appgrowstack.experiment.Assignment(stack.installId, com.appgrowstack.experiment.AssignmentSource.INSTALL_ID) },
                    facts = { stack.configFacts() },
                    clock = stack.clock,
                    record = { event -> env.record(event.name, event.params) },
                )
                runBlocking { created.start() }
                config = created
                lastRead = JsonNull
                lastRefresh = JsonNull
            }
            "refresh" -> lastRefresh = obj("saved" to JsonPrimitive(runBlocking { require().refresh() }))
            "read" -> {
                val key = args["key"].string ?: throw FlowError("bad_args", "key")
                val type = args["type"].string?.let { ConfigFlagType.of(it) } ?: throw FlowError("bad_args", "type")
                val read = require().read(key, type, args["default"] ?: JsonNull)
                lastRead = obj("key" to JsonPrimitive(key), "value" to read.value, "source" to JsonPrimitive(read.source.wire), "variant" to str(read.variant))
            }
            else -> throw FlowError("unknown_op", op)
        }
    }

    private fun require(): RemoteConfigValues = config ?: throw FlowError("op_failed", "launch first")
}

class BundledStore : Store {
    private var lastEtag: JsonElement = JsonNull
    override val name = "bundled"
    override val operations = listOf("etag")
    override val state: JsonElement get() = obj("etag" to lastEtag)

    override fun run(op: String, args: JsonObject) {
        if (op != "etag") throw FlowError("unknown_op", op)
        val t = args["text"].string ?: ""
        lastEtag = when (args["kind"].string) {
            "config" -> JsonPrimitive(BundledConfigSetSource { t }.etag)
            "campaign" -> JsonPrimitive(BundledCampaignSetFetcher { t }.etag)
            else -> throw FlowError("bad_args", "kind")
        }
    }
}

class SessionsStore(private val env: Env) : Store {
    private var sessions: AppSessions? = null
    override val name = "sessions"
    override val operations = listOf("launch", "screen", "observe", "background", "foreground", "flush")
    override val state: JsonElement
        get() = obj("session_id" to str(sessions?.currentSessionId), "waiting_batches" to JsonPrimitive(sessions?.waitingBatches ?: 0))

    override fun run(op: String, args: JsonObject) {
        when (op) {
            "launch" -> {
                val stack = env.stack(null)
                val device = args["device"] as? JsonObject ?: JsonObject(emptyMap())
                val screen = device["screen"] as? JsonObject ?: JsonObject(emptyMap())
                val info = SessionDeviceInfo(
                    installId = null,
                    uid = device["uid"].string,
                    platform = SessionPlatform.of(device["platform"].string ?: "ios"),
                    appVersion = device["app_version"].string ?: "2.0.0",
                    build = device["build"].string ?: "200",
                    environment = AppEnvironment(AppEnvironment.Reason.of(device["environment_reason"].string ?: "simulator") ?: AppEnvironment.Reason.SIMULATOR),
                    lang = device["lang"].string ?: "ja",
                    region = device["region"].string ?: "JP",
                    timeZone = device["time_zone"].string ?: "UTC",
                    osVersion = device["os_version"].string ?: "1.0",
                    deviceModel = device["device_model"].string ?: "flow",
                    screen = SessionScreen((screen["w"].long ?: 390).toDouble(), (screen["h"].long ?: 844).toDouble(), (screen["scale"].long ?: 3).toDouble()),
                )
                val recorder = AppSessions(stack.sessionSink(), { info }, env.sessionStore, env.clock, SequenceSessionIds(), sender = DirectExecutor)
                sessions = recorder
                recorder.start()
            }
            "screen" -> require().screen(args["name"].string ?: "")
            "observe" -> {
                val props = (args["props"] as? JsonObject ?: JsonObject(emptyMap())).mapValues { (_, v) ->
                    val p = v as? JsonPrimitive
                    when {
                        p == null || v is JsonNull -> null
                        p.isString -> SessionValue.Text(p.content)
                        p.booleanOrNull != null -> SessionValue.Flag(p.booleanOrNull!!)
                        p.longOrNull != null -> SessionValue.Integer(p.longOrNull!!)
                        else -> SessionValue.Decimal(p.content.toDouble())
                    }
                }
                require().observe(args["name"].string ?: "", props)
            }
            "background" -> require().enterBackground()
            "foreground" -> require().enterForeground()
            "flush" -> require().flush()
            else -> throw FlowError("unknown_op", op)
        }
    }

    private fun require(): AppSessions = sessions ?: throw FlowError("op_failed", "launch first")
}

class MediaStore(private val env: Env) : Store {
    private var media: MediaLibrary? = null
    private var lastPick: JsonElement = JsonNull
    private var lastFile: JsonElement = JsonNull
    private var lastRefresh: JsonElement = JsonNull
    override val name = "media"
    override val operations = listOf("launch", "refresh", "pick", "file")

    override val state: JsonElement
        get() {
            val stored = env.mediaStorage.load()?.let { saved ->
                obj("etag" to str(saved.etag), "version" to (runCatching { parse(saved.text).jsonObject["version"] }.getOrNull() ?: JsonNull))
            } ?: JsonNull
            return obj(
                "stored" to stored,
                "country" to str(env.mediaStorage.country),
                "catalog_version" to JsonPrimitive(media?.catalogVersion ?: 0),
                "last_refresh" to lastRefresh,
                "last_pick" to lastPick,
                "last_file" to lastFile,
            )
        }

    override fun run(op: String, args: JsonObject) {
        when (op) {
            "launch" -> {
                val stack = env.stack(null)
                media = stack.startMedia(
                    cacheDir = env.mediaRoot,
                    filesDir = env.mediaRoot,
                    avif = true,
                    storage = env.mediaStorage,
                    files = MediaFileStore(java.io.File(env.mediaRoot, "files"), clock = stack.clock),
                    record = { failure -> env.record(failure.name, failure.params) },
                )
                lastPick = JsonNull
                lastFile = JsonNull
                lastRefresh = JsonNull
            }
            "refresh" -> lastRefresh = obj("saved" to JsonPrimitive(runBlocking { require().refresh() }))
            "pick" -> {
                val key = args["key"].string ?: throw FlowError("bad_args", "key")
                lastPick = when (val picked = require().pick(key, null, appearance(args), args["display_width"].long?.toDouble(), args["scale"].long?.toDouble())) {
                    is MediaPickResult.Picked -> obj("variant" to JsonPrimitive(picked.pick.variant), "sha256" to JsonPrimitive(picked.pick.file.sha256))
                    is MediaPickResult.Failed -> obj("reason" to JsonPrimitive(picked.reason.wire))
                }
            }
            "file" -> {
                val key = args["key"].string ?: throw FlowError("bad_args", "key")
                val result = runBlocking { require().file(key, null, appearance(args), args["display_width"].long?.toDouble(), args["scale"].long?.toDouble()) }
                lastFile = when (result) {
                    is MediaResult.Ready -> obj("name" to JsonPrimitive(result.file.name))
                    is MediaResult.Fallback -> obj("reason" to JsonPrimitive(result.reason.wire))
                }
            }
            else -> throw FlowError("unknown_op", op)
        }
    }

    private fun appearance(args: JsonObject): MediaAppearance? = args["appearance"].string?.let { MediaAppearance.of(it) }

    private fun require(): MediaLibrary = media ?: throw FlowError("op_failed", "launch first")
}

class LinksStore(private val env: Env) : Store {
    private val storage = InMemoryAppLinksStorage()
    private var links: AppLinks? = null
    private val opened = mutableListOf<JsonElement>()
    private var starts = 0
    private val json = Json { ignoreUnknownKeys = true }
    override val name = "links"
    override val operations = listOf("launch", "handle", "ready", "deliver")

    override val state: JsonElement
        get() = obj(
            "opened" to JsonArray(opened.toList()),
            "starts" to JsonPrimitive(starts),
            "pending" to (links?.pendingDestination?.let(::destination) ?: JsonNull),
            "facts" to JsonObject(
                links?.facts.orEmpty().mapValues { (_, value) ->
                    when (value) {
                        is LinkFactValue.Text -> JsonPrimitive(value.value)
                        is LinkFactValue.Count -> JsonPrimitive(value.value)
                    }
                },
            ),
        )

    private fun destination(d: AppRouteDestination): JsonElement =
        obj("route" to JsonPrimitive(d.route), "params" to JsonObject(d.params.mapValues { JsonPrimitive(it.value) }))

    override fun run(op: String, args: JsonObject) {
        when (op) {
            "launch" -> {
                val domain = args["web_domain"].string ?: throw FlowError("bad_args", "web_domain")
                val file = args["routes"] ?: throw FlowError("bad_args", "routes")
                val routes = AppRoutes(domain, AppRoutesFile.parse(file.toString()))
                opened.clear()
                starts = 0
                val created = AppLinks(
                    routes, null, storage,
                    openStart = { starts += 1 },
                    record = { event ->
                        env.record(event.name, JsonObject(event.parameters.mapValues { (_, value) ->
                            when (value) {
                                is LinkEventValue.Text -> JsonPrimitive(value.value)
                                is LinkEventValue.Flag -> JsonPrimitive(value.value)
                            }
                        }))
                    },
                    clock = { env.clock.nowMs() },
                )
                links = created
                val ids = (args["register"] as? JsonArray)?.mapNotNull { it.string } ?: routes.routes.map { it.id }
                for (id in ids) created.register(id) { opened += destination(it) }
            }
            "handle" -> require().handle(args["url"].string ?: throw FlowError("bad_args", "url"))
            "ready" -> {
                val need = AppRouteNeed.entries.firstOrNull { it.name.lowercase() == args["need"].string } ?: throw FlowError("bad_args", "need")
                require().markReady(need)
            }
            "deliver" -> require().deliver(json.decodeFromString(Attribution.serializer(), (args["answer"] ?: JsonNull).toString()))
            else -> throw FlowError("unknown_op", op)
        }
    }

    private fun require(): AppLinks = links ?: throw FlowError("op_failed", "launch first")
}

class PurchasesStore(private val env: Env) : Store {
    private val saved = MemoryEntitlementStore()
    private val fake = FakePurchasing()
    private var catalog = PurchaseCatalog.EMPTY
    private var resolver: EntitlementResolver? = null
    private var lastOutcome: JsonElement = JsonNull
    override val name = "purchases"
    override val operations = listOf("launch", "foreground", "refresh", "purchase")

    override val state: JsonElement
        get() {
            val answer = resolver?.current ?: Entitlement.INITIAL
            fun ms(at: Instant?): JsonElement = at?.let { JsonPrimitive(it.toEpochMilli()) } ?: JsonNull
            return obj(
                "entitlement" to obj(
                    "is_premium" to JsonPrimitive(answer.isPremium),
                    "state" to JsonPrimitive(answer.state.wire),
                    "source" to JsonPrimitive(answer.source.wire),
                    "product_id" to str(answer.productId),
                    "plan" to str(answer.plan?.wire),
                    "expires_at" to ms(answer.expiresAt),
                    "checked_at" to ms(answer.checkedAt),
                ),
                "cached_at" to ms(saved.record.cache?.readAt),
                "unsent" to JsonPrimitive(saved.record.unsent.size),
                "last_outcome" to lastOutcome,
            )
        }

    override fun run(op: String, args: JsonObject) {
        when (op) {
            "launch" -> {
                catalog = args["catalog"]?.let { PurchaseCatalog.of(it) } ?: PurchaseCatalog.EMPTY
                fake.storeEntitlement = (args["store_entitlement"] as? JsonObject)?.let { e ->
                    StoreEntitlement(e["product_id"].string ?: throw FlowError("bad_args", "product_id"), basePlan = e["base_plan"].string)
                }
                fake.transactions = (args["transactions"] as? JsonArray)?.map { transaction(it as JsonObject) } ?: emptyList()
                val stack = env.stack(null)
                val created = AppGrowStackPurchases(
                    stack, Purchasing { fake }, saved, { catalog },
                ).entitlements
                resolver = created
                lastOutcome = JsonNull
                runBlocking { created.foreground() }
            }
            "foreground" -> runBlocking { require().foreground() }
            "refresh" -> runBlocking { require().refresh(force = args["force"].bool == true) }
            "purchase" -> {
                val bought = transaction(args)
                val pkg = PurchasePackage(
                    id = args["package_id"].string ?: throw FlowError("bad_args", "package_id"),
                    productId = bought.productId,
                    plan = args["plan"].string?.let { PurchasePlan.of(it) } ?: throw FlowError("bad_args", "plan"),
                    price = "", priceAmountMicros = 0, currencyCode = "",
                    basePlan = bought.basePlan,
                )
                fake.purchaseOutcome = { _, _ ->
                    fake.storeEntitlement = StoreEntitlement(bought.productId, basePlan = bought.basePlan)
                    PurchaseOutcome.Purchased(bought)
                }
                val outcome = runBlocking { require().purchase(pkg) }
                lastOutcome = JsonPrimitive(if (outcome is PurchaseOutcome.Purchased) "purchased" else outcome.toString())
            }
            else -> throw FlowError("unknown_op", op)
        }
    }

    private fun transaction(o: JsonObject): StoreTransaction {
        val original = o["original_id"].string ?: throw FlowError("bad_args", "original_id")
        return StoreTransaction(
            store = o["store"].string?.let { PurchaseStore.of(it) } ?: throw FlowError("bad_args", "store"),
            productId = o["product_id"].string ?: throw FlowError("bad_args", "product_id"),
            originalId = original,
            purchasedAt = Instant.ofEpochMilli(o["purchased_at"].long ?: env.clock.nowMs()),
            signed = original,
            basePlan = o["base_plan"].string,
        )
    }

    private fun require(): EntitlementResolver = resolver ?: throw FlowError("op_failed", "launch first")
}

class PaywallStore(private val env: Env) : Store {
    private val saved = MemoryOfferWindowStorage()
    private var windows: OfferWindows? = null
    private var offers: List<CampaignTimedOffer> = emptyList()
    private var catalog = PurchaseCatalog.EMPTY
    override val name = "paywall"
    override val operations = listOf("launch", "open", "sync", "purchased")

    override val state: JsonElement
        get() {
            fun ms(at: Instant?): JsonElement = at?.let { JsonPrimitive(it.toEpochMilli()) } ?: JsonNull
            val current = windows
            return obj(
                "windows" to JsonArray(offers.mapNotNull { offer -> current?.window(offer.id) }.map { w ->
                    obj(
                        "offer_id" to JsonPrimitive(w.offerId),
                        "started_at" to ms(w.startedAt),
                        "ends_at" to ms(w.endsAt),
                        "state" to JsonPrimitive(w.state.wire),
                        "used_at" to ms(w.usedAt),
                    )
                }),
                "unsent" to JsonArray(saved.unsent.sorted().map { JsonPrimitive(it) }),
            )
        }

    override fun run(op: String, args: JsonObject) {
        when (op) {
            "launch" -> {
                catalog = args["catalog"]?.let { PurchaseCatalog.of(it) } ?: PurchaseCatalog.EMPTY
                offers = (args["offers"] as? JsonArray)?.map { offer(it as JsonObject) } ?: emptyList()
                windows = OfferWindows(saved, AppGrowStackOfferWindowServer(env.stack(null)), { Instant.ofEpochMilli(env.clock.nowMs()) }, { offers }, { catalog })
            }
            "open" -> runBlocking { require().open(args["offer"].string ?: throw FlowError("bad_args", "offer")) }
            "sync" -> runBlocking { require().sync() }
            "purchased" -> {
                val original = args["original_id"].string ?: "flow-transaction"
                val transaction = StoreTransaction(
                    store = args["store"].string?.let { PurchaseStore.of(it) } ?: throw FlowError("bad_args", "store"),
                    productId = args["product_id"].string ?: throw FlowError("bad_args", "product_id"),
                    originalId = original,
                    purchasedAt = Instant.ofEpochMilli(args["purchased_at"].long ?: env.clock.nowMs()),
                    signed = original,
                    basePlan = args["base_plan"].string,
                )
                runBlocking { require().purchased(transaction) }
            }
            else -> throw FlowError("unknown_op", op)
        }
    }

    private fun offer(o: JsonObject): CampaignTimedOffer {
        val store = o["store_offer"] as? JsonObject
        return CampaignTimedOffer(
            id = o["id"].string ?: throw FlowError("bad_args", "id"),
            offering = o["offering"].string ?: throw FlowError("bad_args", "offering"),
            windowMinutes = o["window_minutes"].long?.toInt() ?: throw FlowError("bad_args", "window_minutes"),
            storeOfferIos = store?.get("ios").string,
            storeOfferAndroid = store?.get("android").string,
        )
    }

    private fun require(): OfferWindows = windows ?: throw FlowError("op_failed", "launch first")
}

fun main() {
    val env = Env()
    val stores = listOf(EnvStore(env), ConfigStore(env), BundledStore(), SessionsStore(env), MediaStore(env), LinksStore(env), PurchasesStore(env), PaywallStore(env), DebugStore(env))
    val out = System.out
    fun write(value: JsonElement) {
        out.print(text(value) + "\n")
        out.flush()
    }
    fun store(request: JsonObject): Store {
        val name = request["store"].string
        return stores.firstOrNull { it.name == name } ?: throw FlowError("unknown_store", name ?: "")
    }
    write(obj("ready" to JsonPrimitive(true), "protocol" to JsonPrimitive(1)))
    while (true) {
        val line = readlnOrNull() ?: break
        val request = runCatching { parse(line) as JsonObject }.getOrNull()
        val id = request?.get("id")
        if (request == null || id == null) {
            write(obj("id" to JsonNull, "ok" to JsonPrimitive(false), "error" to obj("code" to JsonPrimitive("bad_request"), "message" to JsonPrimitive(line))))
            continue
        }
        try {
            val result: JsonElement = when (request["cmd"].string) {
                "ls" -> obj("protocol" to JsonPrimitive(1), "stores" to JsonArray(stores.map { s ->
                    obj("name" to JsonPrimitive(s.name), "state" to s.state,
                        "operations" to JsonArray(s.operations.map { obj("name" to JsonPrimitive(it), "input" to JsonObject(emptyMap())) }))
                }))
                "get" -> store(request).let { obj("name" to JsonPrimitive(it.name), "state" to it.state) }
                "do" -> {
                    val s = store(request)
                    val op = request["op"].string ?: throw FlowError("bad_request", "op")
                    if (op !in s.operations) throw FlowError("unknown_op", op)
                    s.run(op, request["args"] as? JsonObject ?: JsonObject(emptyMap()))
                    obj("name" to JsonPrimitive(s.name), "state" to s.state)
                }
                "quit" -> {
                    write(obj("id" to id, "ok" to JsonPrimitive(true), "result" to JsonObject(emptyMap())))
                    return
                }
                else -> throw FlowError("bad_request", request["cmd"].string ?: "")
            }
            write(obj("id" to id, "ok" to JsonPrimitive(true), "result" to result))
        } catch (e: FlowError) {
            write(obj("id" to id, "ok" to JsonPrimitive(false), "error" to obj("code" to JsonPrimitive(e.code), "message" to JsonPrimitive(e.message ?: ""))))
        } catch (e: Exception) {
            write(obj("id" to id, "ok" to JsonPrimitive(false), "error" to obj("code" to JsonPrimitive("op_failed"), "message" to JsonPrimitive(e.toString()))))
        }
    }
}
