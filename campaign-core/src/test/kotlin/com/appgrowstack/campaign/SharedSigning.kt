package com.appgrowstack.campaign

import com.appgrowstack.rules.SigningKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal object SharedSigning {
    private fun case(path: String): JsonObject =
        Json.parseToJsonElement(requireNotNull(javaClass.getResource("/cases/$path")) { "run scripts/sync-cases.sh" }.readText()).jsonObject

    val keys: List<SigningKey> by lazy {
        val case = case("signing/set.json")
        listOf(requireNotNull(SigningKey.of(case.getValue("key_id").jsonPrimitive.content, case.getValue("public_key").jsonPrimitive.content)))
    }

    val signedSet: String by lazy { case("paywall/bundle-file/ios.json").getValue("set").toString() }
}
