package com.appgrowstack.campaign

import com.appgrowstack.rules.AppVersion
import com.appgrowstack.rules.AppVersionRange
import com.appgrowstack.rules.RuleCondition
import com.appgrowstack.rules.RuleGrammar
import com.appgrowstack.rules.RuleRejection
import com.appgrowstack.experiment.Experiment
import com.appgrowstack.experiment.ExperimentBuckets
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

public object CampaignSetLoader {
    public const val SCHEMA_VERSION: Int = 1

    public data class Rejection(
        val campaign: String,
        val reason: CampaignRejectReason,
    )

    public sealed interface Result {
        public data class Loaded(val set: CampaignSet, val rejections: List<Rejection>) : Result
        public data class Unusable(val version: Int, val reason: CampaignRejectReason) : Result
    }

    public fun versionOf(text: String): Int = try {
        int((Json.parseToJsonElement(text) as? JsonObject)?.get("version")) ?: 0
    } catch (_: Exception) {
        0
    }

    public fun load(text: String, registry: CampaignRegistry): Result {
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return Result.Unusable(0, CampaignRejectReason.PARSE_ERROR)
        val version = int(root["version"])
        val schema = int(root["schema_version"]) ?: return Result.Unusable(version ?: 0, CampaignRejectReason.INVALID)
        if (schema > SCHEMA_VERSION) return Result.Unusable(version ?: 0, CampaignRejectReason.SCHEMA_TOO_NEW)
        val project = string(root["project"])
        val items = root["campaigns"] as? JsonArray
        val targetsJson = root["targets"] as? JsonObject
        if (project == null || version == null || version < 0 || items == null || targetsJson == null) {
            return Result.Unusable(version ?: 0, CampaignRejectReason.INVALID)
        }
        val targets = targetsJson.mapNotNull { (id, value) ->
            val obj = value as? JsonObject ?: return@mapNotNull null
            val name = string(obj["name"]) ?: return@mapNotNull null
            id to CampaignTarget(
                name = name,
                ascAppId = string((obj["ios"] as? JsonObject)?.get("asc_app_id")),
                playPackage = string((obj["android"] as? JsonObject)?.get("package")),
            )
        }.toMap()

        val screens = screensOf(root["screens"])
        val campaigns = mutableListOf<Campaign>()
        val rejections = mutableListOf<Rejection>()
        val seen = mutableSetOf<String>()
        val screenItems = root["screen_campaigns"]?.let { it as? JsonArray ?: return Result.Unusable(version, CampaignRejectReason.INVALID) }.orEmpty()
        for (item in items + screenItems) {
            try {
                val campaign = parseCampaign(item, registry, targets, screens, screen = item in screenItems)
                if (!seen.add(campaign.id)) throw CampaignRejection(CampaignRejectReason.INVALID)
                campaigns.add(campaign)
            } catch (rejection: CampaignRejection) {
                rejections.add(Rejection(rejectedId(item), rejection.reason))
            }
        }
        return Result.Loaded(
            CampaignSet(
                project, version, policy(root["policy"]), targets, campaigns, releasesOf(root["releases"]), screens, pricingOf(root["pricing"]),
                catalog = catalogOf(root), legal = legalOf(root["legal"]), placements = setPlacementsOf(root["placements"]), offers = offersOf(root["offers"]),
            ),
            rejections,
        )
    }

    public const val ON_EVENT: String = "on_event"
    public const val MAX_DELAY_SECONDS: Int = 30
    public const val MAX_SCREEN_TRIGGERS: Int = 10

    private val SHA256 = Regex("^[0-9a-f]{64}$")
    private val SCREEN_KINDS = setOf("paywall", "fullscreen", "sheet", "modal", "card", "banner")
    private val AI_TASK = Regex("^[a-z][a-z0-9_]{1,47}$")
    private val SCRIPT_SHA256 = Regex("^[A-Za-z0-9+/]{43}=$")

    private val OFFERING = Regex("^[a-z][a-z0-9_]{0,39}$")
    private val STEP_ID = Regex("^[a-z][a-z0-9_]{0,31}$")

    private fun catalogOf(root: JsonObject): JsonObject? {
        val offerings = root["offerings"] as? JsonObject ?: return null
        return JsonObject(buildMap {
            put("offerings", offerings)
            root["entitlement"]?.let { put("entitlement", it) }
        })
    }

    private fun legalOf(json: JsonElement?): CampaignLegal? {
        val obj = json as? JsonObject ?: return null
        val terms = string(obj["terms"])?.takeIf(CampaignNames::isHttpsUrl) ?: return null
        val privacy = string(obj["privacy"])?.takeIf(CampaignNames::isHttpsUrl) ?: return null
        return CampaignLegal(terms, privacy)
    }

    private fun setPlacementsOf(json: JsonElement?): Map<String, CampaignSetPlacement> {
        val obj = json as? JsonObject ?: return emptyMap()
        return obj.mapNotNull { (name, value) ->
            if (!CampaignNames.isName(name)) return@mapNotNull null
            val gate = PaywallGate.of(string((value as? JsonObject)?.get("fallback_gate"))) ?: return@mapNotNull null
            name to CampaignSetPlacement(gate)
        }.toMap()
    }

    private fun offersOf(json: JsonElement?): List<CampaignTimedOffer> {
        val items = json as? JsonArray ?: return emptyList()
        return items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val id = string(obj["id"])?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val offering = string(obj["offering"])?.takeIf { OFFERING.matches(it) } ?: return@mapNotNull null
            val minutes = int(obj["window_minutes"])?.takeIf { it in 1..10080 } ?: return@mapNotNull null
            val store = obj["store_offer"] as? JsonObject
            CampaignTimedOffer(id, offering, minutes, string(store?.get("ios")), string(store?.get("android")))
        }
    }

    private fun screenRefOf(raw: JsonElement?, screens: Map<String, CampaignScreen>): CampaignScreenRef = when (raw) {
        is JsonObject -> CampaignScreenRef.Param(CampaignParams.keyOf(raw) ?: invalid())
        else -> CampaignScreenRef.Id(string(raw)?.also { if (it !in screens) reject(CampaignRejectReason.UNKNOWN_VALUE) } ?: invalid())
    }

    private fun paywallOf(json: JsonElement?): CampaignPaywall? {
        if (json == null || json is JsonNull) return null
        val obj = json as? JsonObject ?: invalid()
        val gate = obj["gate"]?.let { PaywallGate.of(string(it)) ?: invalid() }
        val close = obj["close_button"]?.let { PaywallCloseButton.of(string(it)) ?: invalid() }
        val offering = obj["offering"]?.let { string(it)?.takeIf { o -> OFFERING.matches(o) } ?: invalid() }
        return CampaignPaywall(gate, close, offering)
    }

    private fun flowOf(json: JsonElement?, screens: Map<String, CampaignScreen>): ScreenFlow? {
        if (json == null || json is JsonNull) return null
        val obj = json as? JsonObject ?: invalid()
        val start = string(obj["start"])?.takeIf { STEP_ID.matches(it) && it != ScreenFlow.END } ?: invalid()
        val items = obj["steps"] as? JsonObject ?: invalid()
        if (items.isEmpty() || items.size > ScreenFlow.MAX_STEPS) invalid()
        val steps = items.mapValues { (id, value) ->
            if (!STEP_ID.matches(id) || id == ScreenFlow.END) invalid()
            val step = value as? JsonObject ?: invalid()
            val next = (step["next"] ?: JsonObject(emptyMap())).let { raw ->
                (raw as? JsonObject ?: invalid()).mapValues { (name, target) ->
                    if (!STEP_ID.matches(name)) invalid()
                    string(target)?.takeIf { it == ScreenFlow.END || STEP_ID.matches(it) } ?: invalid()
                }
            }
            ScreenFlowStep(
                screen = screenRefOf(step["screen"], screens),
                offering = step["offering"]?.let { string(it)?.takeIf { o -> OFFERING.matches(o) } ?: invalid() },
                offer = step["offer"]?.let { string(it)?.takeIf { o -> o.isNotEmpty() } ?: invalid() },
                next = next,
            )
        }
        if (start !in steps) invalid()
        return ScreenFlow(start, steps)
    }

    private fun pricingOf(json: JsonElement?): List<CampaignPriceTier> {
        val tiers = (json as? JsonObject)?.get("tiers") as? JsonArray ?: return emptyList()
        return tiers.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val id = string(obj["id"]) ?: return@mapNotNull null
            val offering = string(obj["offering"]) ?: return@mapNotNull null
            val default = (obj["default"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull() ?: false
            CampaignPriceTier(id, offering, default)
        }
    }

    private fun screensOf(json: JsonElement?): Map<String, CampaignScreen> {
        val obj = json as? JsonObject ?: return emptyMap()
        return obj.mapNotNull { (id, value) ->
            val entry = value as? JsonObject ?: return@mapNotNull null
            if (!CampaignNames.isName(id)) return@mapNotNull null
            val sha = string(entry["sha256"])?.takeIf { SHA256.matches(it) } ?: return@mapNotNull null
            val kind = string(entry["kind"])?.takeIf { it in SCREEN_KINDS } ?: return@mapNotNull null
            val fallback = string(entry["fallback"])?.takeIf { it == "skip" || CampaignNames.isName(it) } ?: "skip"
            val minHost = (entry["min_host"] as? JsonObject)?.mapNotNull { (os, v) -> string(v)?.let { os to it } }?.toMap().orEmpty()
            val facts = (entry["facts"] as? JsonArray)?.mapNotNull { string(it) }.orEmpty()
            val bytes = int(entry["bytes"])?.takeIf { it in 1..4_194_304 } ?: return@mapNotNull null
            val script = string(entry["script_sha256"])?.takeIf { SCRIPT_SHA256.matches(it) } ?: return@mapNotNull null
            val swipe = ((entry["dismiss"] as? JsonObject)?.get("swipe") as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull() ?: true
            val presentation = when (string(entry["presentation"])) {
                "sheet" -> "sheet"
                "overlay" if kind == "banner" -> "overlay"
                else -> "full"
            }
            val close = string(entry["close"])?.takeIf { it == "start" || it == "end" }
            val after = int((entry["dismiss"] as? JsonObject)?.get("after_seconds"))?.takeIf { it in 3..10 } ?: CampaignScreen.DISMISS_AFTER_SECONDS
            id to CampaignScreen(id, sha, kind, fallback, minHost, facts, bytes.toLong(), script, swipe, presentation, close, after, surfaceOf(entry["surface"], facts))
        }.toMap()
    }

    private fun surfaceOf(json: JsonElement?, facts: List<String>): AiSurfaceSpec? {
        val entry = json as? JsonObject ?: return null
        fun names(key: String): List<String>? = (entry[key] as? JsonArray)?.map { name -> string(name)?.takeIf { it in facts } ?: return null }
        val task = string(entry["task"])?.takeIf { AI_TASK.matches(it) } ?: return null
        val send = names("send")?.takeIf { it.isNotEmpty() } ?: return null
        return AiSurfaceSpec(task, send, names("private") ?: return null)
    }

    private fun parseScreenCampaign(obj: JsonObject, id: String, status: String, registry: CampaignRegistry, screens: Map<String, CampaignScreen>): Campaign {
        val priority = obj["priority"]?.let { int(it)?.takeIf { p -> p in 0..1000 } ?: invalid() } ?: 0
        val platforms = obj["platforms"]?.let { p -> (p as? JsonArray)?.map { string(it) ?: invalid() }?.takeIf { it.isNotEmpty() } ?: invalid() }
            ?: listOf("ios", "android")
        val appVersion = obj["app_version"]?.let { AppVersionRange.platforms(it) ?: invalid() }
        val layer = layerOf(obj["layer"])
        val holdout = holdoutOf(obj)
        val placements = (obj["placements"] as? JsonArray)?.map { string(it)?.takeIf(CampaignNames::isName) ?: invalid() }
            ?.takeIf { it.isNotEmpty() } ?: invalid()
        val flow = flowOf(obj["flow"], screens)
        if ((flow == null) == (obj["screen"] == null || obj["screen"] is JsonNull)) invalid()
        val screen = flow?.let { it.steps.getValue(it.start).screen } ?: screenRefOf(obj["screen"], screens)
        val paywall = paywallOf(obj["paywall"])
        val limits = obj["limits"]?.let { if (it is JsonNull) null else limitsOf(it, registry) }
        val onEvent = ON_EVENT in placements
        val triggers = if (!onEvent && obj["triggers"] == null) emptyList() else {
            val items = obj["triggers"] as? JsonArray
            if (!onEvent || placements.size != 1 || items == null || items.size > MAX_SCREEN_TRIGGERS) invalid()
            if (appVersion == null || limits == null || int(obj["priority"]) == null) invalid()
            if (obj["starts_at"] == null || obj["ends_at"] == null) invalid()
            triggersOf(items, registry)
        }
        return Campaign(
            id = id, type = CampaignType.SCREEN, status = status, title = string(obj["title"]) ?: id, priority = priority,
            platforms = platforms, appVersion = appVersion ?: emptyMap(), channels = channelsOf(obj["channels"]),
            startsAt = obj["starts_at"]?.let { if (it is JsonNull) null else string(it)?.let(CampaignTime::parse) ?: invalid() },
            endsAt = obj["ends_at"]?.let { if (it is JsonNull) null else string(it)?.let(CampaignTime::parse) ?: invalid() },
            triggers = triggers,
            audience = obj["audience"]?.let { audienceOf(it, registry) },
            limits = limits ?: CampaignLimits(Int.MAX_VALUE, null, 0.0, 0.0, 0.0),
            layer = layer, holdout = holdout, placement = CampaignType.SCREEN.code, values = emptyMap(), textKey = null,
            onTap = CampaignTap.Link(""),
            screen = CampaignScreenSpec(placements, screen, anyAppVersion = appVersion == null, paywall = paywall, flow = flow).also { spec ->
                spec.signalWhere = obj["signal_where"]?.let(::whereOf)
            },
        )
    }

    private fun releasesOf(json: JsonElement?): Map<String, List<CampaignRelease>> {
        val obj = json as? JsonObject ?: return emptyMap()
        return obj.mapNotNull { (platform, value) ->
            val items = value as? JsonArray ?: return@mapNotNull null
            platform to items.mapNotNull { item ->
                val row = item as? JsonObject ?: return@mapNotNull null
                val version = string(row["version"])?.let(AppVersion::parseAppVersion) ?: return@mapNotNull null
                val releasedAt = (CampaignValue.fromJson(row["released_at"]) as? CampaignValue.IntValue)?.value ?: return@mapNotNull null
                val halted = (row["halted"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull() ?: return@mapNotNull null
                CampaignRelease(version, releasedAt, halted)
            }
        }.toMap()
    }

    private fun rejectedId(item: JsonElement): String =
        string((item as? JsonObject)?.get("id"))?.takeIf(CampaignNames::isCampaignId) ?: "_invalid"

    private fun policy(json: JsonElement?): CampaignPolicy {
        val obj = json as? JsonObject ?: JsonObject(emptyMap())
        val defaults = CampaignPolicy()
        return CampaignPolicy(
            maxPerSession = int(obj["max_per_session"])?.takeIf { it >= 1 } ?: defaults.maxPerSession,
            maxPerDay = int(obj["max_per_day"])?.takeIf { it >= 1 } ?: defaults.maxPerDay,
            cacheHours = number(obj["cache_hours"])?.takeIf { it > 0 } ?: defaults.cacheHours,
            globalHoldout = (obj["global_holdout"] as? JsonPrimitive)?.takeIf { !it.isString }?.content == "true",
            minMinutesBetween = int(obj["min_minutes_between"])?.takeIf { it >= 0 } ?: defaults.minMinutesBetween,
        )
    }

    private fun invalid(): Nothing = throw CampaignRejection(CampaignRejectReason.INVALID)
    private fun reject(reason: CampaignRejectReason): Nothing = throw CampaignRejection(reason)

    private fun parseCampaign(json: JsonElement, registry: CampaignRegistry, targets: Map<String, CampaignTarget>, screens: Map<String, CampaignScreen>, screen: Boolean): Campaign {
        val obj = json as? JsonObject ?: invalid()
        val type = string(obj["type"])?.let(CampaignType::of) ?: invalid()
        if ((type == CampaignType.SCREEN) != screen) invalid()
        val schema = int(obj["schema_version"]) ?: if (type == CampaignType.SCREEN) SCHEMA_VERSION else invalid()
        if (schema > SCHEMA_VERSION) reject(CampaignRejectReason.SCHEMA_TOO_NEW)

        val id = string(obj["id"])?.takeIf { CampaignNames.isCampaignId(it) } ?: invalid()
        val status = string(obj["status"])?.takeIf { it in setOf("active", "paused", "draft") } ?: invalid()
        if (type == CampaignType.SCREEN) return parseScreenCampaign(obj, id, status, registry, screens)
        val title = string(obj["title"]) ?: invalid()
        string(obj["purpose"]) ?: invalid()
        val priority = int(obj["priority"])?.takeIf { it in 0..1000 } ?: invalid()
        val platforms = (obj["platforms"] as? JsonArray)?.map { string(it) ?: invalid() }?.takeIf { it.isNotEmpty() } ?: invalid()
        if ((obj["goals"] as? JsonArray).isNullOrEmpty()) invalid()
        val layer = layerOf(obj["layer"])
        val holdout = holdoutOf(obj)

        val appVersion = AppVersionRange.platforms(obj["app_version"]) ?: invalid()
        val channels = channelsOf(obj["channels"])
        val startsAt = timestamp(obj, "starts_at")
        val endsAt = timestamp(obj, "ends_at")
        val triggers = triggersOf(obj["triggers"], registry)
        val audience = audienceOf(obj["audience"], registry)
        val limits = limitsOf(obj["limits"], registry)
        val show = showOf(obj["show"], registry)
        val onTap = onTapOf(obj["on_tap"], registry, targets)

        return Campaign(
            id = id, type = type, status = status, title = title, priority = priority, platforms = platforms,
            appVersion = appVersion, channels = channels, startsAt = startsAt, endsAt = endsAt, triggers = triggers,
            audience = audience, limits = limits, layer = layer, holdout = holdout, placement = show.placement, values = show.values,
            textKey = show.textKey, onTap = onTap,
        )
    }

    private fun layerOf(json: JsonElement?): String = string(json)?.takeIf { Experiment.LAYER_NAME.matches(it) } ?: invalid()

    private fun holdoutOf(obj: JsonObject): ExperimentBuckets? = when (val raw = obj["holdout"]) {
        is JsonNull -> null
        is JsonArray -> {
            if (raw.size != 2) invalid()
            val from = int(raw[0]) ?: invalid()
            val to = int(raw[1]) ?: invalid()
            if (!Experiment.isHoldoutBuckets(from, to)) invalid()
            ExperimentBuckets(from, to)
        }
        else -> invalid()
    }

    private fun channelsOf(json: JsonElement?): List<String> {
        if (json == null) return listOf("appstore", "play")
        val items = (json as? JsonArray)?.takeIf { it.isNotEmpty() } ?: invalid()
        return items.map { string(it) ?: invalid() }
    }

    private fun timestamp(obj: JsonObject, key: String): Long? {
        val value = obj[key] ?: invalid()
        if (value is JsonNull) return null
        return string(value)?.let(CampaignTime::parse) ?: invalid()
    }

    private fun triggersOf(json: JsonElement?, registry: CampaignRegistry): List<CampaignTrigger> {
        val items = (json as? JsonArray)?.takeIf { it.isNotEmpty() } ?: invalid()
        return items.map { item ->
            val obj = item as? JsonObject ?: invalid()
            val id = string(obj["id"])?.takeIf(CampaignNames::isName) ?: invalid()
            val event = string(obj["event"])?.takeIf(CampaignNames::isEventName) ?: invalid()
            val wait = int(obj["wait_seconds"])?.takeIf { it in 0..600 } ?: invalid()
            val where = obj["where"] ?: invalid()
            val delay = obj["delay_seconds"]?.let { int(it)?.takeIf { d -> d in 0..MAX_DELAY_SECONDS } ?: invalid() } ?: 0
            val condition = whereOf(where)
            CampaignTrigger(id, event, condition, wait, triggerCountOf(obj["count"]), delay, CampaignJson.canonical(where))
        }
    }

    private fun triggerCountOf(json: JsonElement?): CampaignTriggerCount? {
        if (json == null) return null
        val obj = json as? JsonObject ?: invalid()
        val ops = CampaignTriggerCount.Op.entries.filter { it.code in obj }
        if (ops.size != 1 || obj.keys.any { it != ops[0].code && it != "within_days" }) invalid()
        val value = int(obj[ops[0].code])?.takeIf { it >= 1 } ?: invalid()
        val within = obj["within_days"]?.let { int(it)?.takeIf { d -> d in 1..RuleCondition.MAX_COUNT_DAYS } ?: invalid() }
        return CampaignTriggerCount(ops[0], value, within)
    }

    private fun whereOf(json: JsonElement): RuleCondition? = if (json is JsonNull) null else ruleOf(json, RuleGrammar.PROPS)

    private fun ruleOf(json: JsonElement, grammar: RuleGrammar): RuleCondition = try {
        RuleCondition.parse(json, grammar)
    } catch (rejection: RuleRejection) {
        reject(
            when (rejection.reason) {
                RuleRejection.Reason.INVALID -> CampaignRejectReason.INVALID
                RuleRejection.Reason.UNKNOWN_OPERATOR -> CampaignRejectReason.UNKNOWN_OPERATOR
                RuleRejection.Reason.UNKNOWN_FACT -> CampaignRejectReason.UNKNOWN_FACT
            },
        )
    }

    private fun audienceOf(json: JsonElement?, registry: CampaignRegistry): RuleCondition? {
        if (json == null) invalid()
        if (json is JsonNull) return null
        return ruleOf(json, RuleGrammar.facts(allowsCounts = true) { registry.fact(it) != null })
    }

    private fun limitsOf(json: JsonElement?, registry: CampaignRegistry): CampaignLimits {
        val obj = json as? JsonObject ?: invalid()
        val maxShown = int(obj["max_shown"])?.takeIf { it in 1..20 } ?: invalid()
        val perVersion = obj["max_per_app_version"]?.let { int(it)?.takeIf { n -> n in 1..20 } ?: invalid() }
        val between = number(obj["min_hours_between"])?.takeIf { it >= 0 } ?: invalid()
        val dismiss = number(obj["after_dismiss_days"])?.takeIf { it >= 0 } ?: invalid()
        val action = obj["after_action_days"] ?: invalid()
        val afterAction = if (action is JsonNull) null else number(action)?.takeIf { it >= 0 } ?: invalid()
        return CampaignLimits(maxShown, perVersion, between, dismiss, afterAction, launchEventsOf(obj["not_after_in_launch"], registry))
    }

    private fun launchEventsOf(json: JsonElement?, registry: CampaignRegistry): List<CampaignLaunchEvent> {
        if (json == null) return emptyList()
        val items = (json as? JsonArray)?.takeIf { it.size <= 20 } ?: invalid()
        return items.map { item ->
            val obj = item as? JsonObject ?: invalid()
            val event = string(obj["event"])?.takeIf(CampaignNames::isEventName) ?: invalid()
            val where = obj["where"] ?: invalid()
            val condition = whereOf(where)
            CampaignLaunchEvent(event, condition)
        }
    }

    private class Show(val placement: String, val values: Map<String, JsonElement>, val textKey: String?)

    private fun showOf(json: JsonElement?, registry: CampaignRegistry): Show {
        val obj = json as? JsonObject ?: invalid()
        val name = string(obj["placement"]) ?: invalid()
        val values = obj["values"] as? JsonObject ?: invalid()
        val textKey = obj["text_key"]?.let { string(it) ?: invalid() }
        val placement = registry.placements[name] ?: reject(CampaignRejectReason.UNKNOWN_PLACEMENT)
        if (values.keys.any { it !in placement.fields }) reject(CampaignRejectReason.UNKNOWN_VALUE)
        for ((key, field) in placement.fields) {
            val value = values[key]
            if (value == null) {
                if (field.required && !(field.type == CampaignFieldType.TEXT && textKey != null)) {
                    reject(CampaignRejectReason.MISSING_VALUE)
                }
                continue
            }
            check(value, field.type, registry)
        }
        return Show(name, values, textKey)
    }

    private fun check(value: JsonElement, type: CampaignFieldType, registry: CampaignRegistry) {
        val mismatch = CampaignRejectReason.TYPE_MISMATCH
        if (value is JsonObject && "param" in value) {
            if (CampaignParams.keyOf(value) == null || type == CampaignFieldType.IMAGE) reject(mismatch)
            return
        }
        when (type) {
            CampaignFieldType.TEXT -> {
                val texts = value as? JsonObject ?: reject(mismatch)
                if (texts.isEmpty() || texts.values.any { string(it).isNullOrEmpty() }) reject(mismatch)
            }
            CampaignFieldType.IMAGE -> {
                val image = CampaignImage.fromJson(value) ?: reject(mismatch)
                if (image is CampaignImage.Asset && image.name !in registry.assets) reject(CampaignRejectReason.UNKNOWN_ASSET)
            }
            CampaignFieldType.INT -> if (CampaignValue.fromJson(value) !is CampaignValue.IntValue) reject(mismatch)
            CampaignFieldType.BOOL -> if (CampaignValue.fromJson(value) !is CampaignValue.BoolValue) reject(mismatch)
            CampaignFieldType.STRING -> if (CampaignValue.fromJson(value) !is CampaignValue.StringValue) reject(mismatch)
        }
    }

    public const val OPEN_STORE_PAGE: String = "open_store_page"

    private fun onTapOf(json: JsonElement?, registry: CampaignRegistry, targets: Map<String, CampaignTarget>): CampaignTap {
        val obj = json as? JsonObject ?: invalid()
        obj["link"]?.let { link ->
            val url = string(link)
            if (obj.size != 1 || url == null || !CampaignNames.isHttpsUrl(url)) invalid()
            return CampaignTap.Link(url)
        }
        val name = string(obj["action"])
        val rawArgs = obj["args"] as? JsonObject
        if (obj.size != 2 || name == null || rawArgs == null) invalid()
        val spec = registry.actions[name] ?: reject(CampaignRejectReason.UNKNOWN_ACTION)
        val args = rawArgs.mapValues { (key, raw) ->
            val argument = spec[key] ?: reject(CampaignRejectReason.UNKNOWN_VALUE)
            val value = CampaignValue.fromJson(raw)
            if (value == null || !argument.type.accepts(value)) reject(CampaignRejectReason.TYPE_MISMATCH)
            value
        }
        if (spec.any { (key, argument) -> argument.required && key !in args }) reject(CampaignRejectReason.MISSING_VALUE)
        if (name == OPEN_STORE_PAGE) {
            val target = (args["target"] as? CampaignValue.StringValue)?.value
            if (target == null || target !in targets) reject(CampaignRejectReason.UNKNOWN_TARGET)
        }
        return CampaignTap.Action(name, args)
    }

    internal fun string(json: JsonElement?): String? = (json as? JsonPrimitive)?.takeIf { it.isString }?.content

    internal fun int(json: JsonElement?): Int? =
        (CampaignValue.fromJson(json) as? CampaignValue.IntValue)?.value?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

    internal fun number(json: JsonElement?): Double? = CampaignValue.fromJson(json)?.number
}

internal class CampaignRejection(val reason: CampaignRejectReason) : Exception(reason.code)
