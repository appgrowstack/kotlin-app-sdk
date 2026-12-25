package com.appgrowstack.campaign

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

public enum class AiSurfaceState(public val wire: String) {
    LIVE("live"), DONE("done"), FAILED("failed");

    public companion object {
        public fun of(wire: String?): AiSurfaceState? = entries.firstOrNull { it.wire == wire }
    }
}

public data class AiSurfaceContent(val state: AiSurfaceState, val operations: List<JsonObject> = emptyList()) {
    public fun toJson(): JsonObject = buildJsonObject {
        put("state", state.wire)
        put("operations", JsonArray(operations))
    }
}

public data class AiSurfaceSpec(val task: String, val send: List<String>, val privateNames: List<String> = emptyList()) {
    public fun request(lang: String, facts: Map<String, JsonPrimitive>): AiSurfaceRequest {
        val known = facts.filterValues { it !is JsonNull }
        return AiSurfaceRequest(
            task = task,
            lang = lang,
            facts = known.filterKeys { it in send && it !in privateNames },
            privateNames = privateNames.filter { known[it]?.takeIf { value -> value.isString && value.content.isNotBlank() } != null }.toSet(),
        )
    }
}

public data class AiSurfaceRequest(
    val task: String,
    val lang: String,
    val facts: Map<String, JsonPrimitive>,
    val privateNames: Set<String>,
) {
    public fun toJson(): JsonObject = buildJsonObject {
        put("task", task)
        put("input", buildJsonObject {
            put("lang", lang)
            put("facts", JsonObject(facts.toSortedMap()))
            put("private", JsonArray(privateNames.sorted().map(::JsonPrimitive)))
        })
    }

    internal fun key(screenSha256: String): String = RemoteScreenBundles.sha256("$screenSha256\n${toJson()}".toByteArray(Charsets.UTF_8))
}
