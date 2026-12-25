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

public data class AiSurfaceContent(
    val state: AiSurfaceState,
    val operations: List<JsonObject> = emptyList(),
    val turns: Map<Int, AiSurfaceContent> = emptyMap(),
) {
    public fun toJson(): JsonObject = buildJsonObject {
        put("state", state.wire)
        put("operations", JsonArray(operations))
        if (turns.isNotEmpty()) put("turns", JsonObject(turns.entries.associate { (n, turn) -> n.toString() to turn.toJson() }))
    }

    internal fun adding(arrived: AiSurfaceContent, turn: Int?): AiSurfaceContent? {
        if (turn == null) return copy(state = arrived.state, operations = operations + arrived.operations)
        val asked = turns[turn]?.adding(arrived, null) ?: return null
        return copy(turns = turns + (turn to asked))
    }
}

public data class AiSurfaceTurn(val step: String, val answers: JsonObject, val thread: String, val after: String) {
    public fun toJson(): JsonObject = buildJsonObject {
        put("step", step)
        put("answers", JsonObject(answers.toSortedMap()))
        put("thread", thread)
        put("after", after)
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
    val turn: AiSurfaceTurn? = null,
) {
    public fun toJson(): JsonObject = buildJsonObject {
        put("task", task)
        put("input", buildJsonObject {
            put("lang", lang)
            put("facts", JsonObject(facts.toSortedMap()))
            put("private", JsonArray(privateNames.sorted().map(::JsonPrimitive)))
            turn?.let { put("turn", it.toJson()) }
        })
    }

    internal fun key(screenSha256: String): String = RemoteScreenBundles.sha256("$screenSha256\n${toJson()}".toByteArray(Charsets.UTF_8))
}
