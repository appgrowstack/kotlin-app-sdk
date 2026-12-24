package com.appgrowstack.rules


import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SetSignatureTest {
    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun rfc8032Vectors() {
        val pub1 = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        val sig1 = hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b")
        assertTrue(Ed25519.verify(pub1, ByteArray(0), sig1))
        assertFalse(Ed25519.verify(pub1, byteArrayOf(1), sig1))
        val pub2 = hex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c")
        val sig2 = hex("92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00")
        assertTrue(Ed25519.verify(pub2, byteArrayOf(0x72), sig2))
        assertFalse(Ed25519.verify(pub2, byteArrayOf(0x72), sig2.copyOf().also { it[63] = (it[63] + 1).toByte() }))
    }

    private class JdkKey {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val raw: ByteArray = pair.public.encoded.takeLast(32).toByteArray()
        fun sign(message: ByteArray): ByteArray = Signature.getInstance("Ed25519").run { initSign(pair.private); update(message); sign() }
    }

    @Test
    fun agreesWithTheJdk() {
        val key = JdkKey()
        repeat(10) {
            val message = Random.nextBytes(Random.nextInt(0, 300))
            val signature = key.sign(message)
            assertTrue(Ed25519.verify(key.raw, message, signature))
            assertFalse(Ed25519.verify(key.raw, message + byteArrayOf(0), signature))
        }
    }

    private fun signed(set: String, key: JdkKey, keyId: String = "k1"): String {
        val canonical = SetSignature.canonical(Json.parseToJsonElement(set))
        val signature = Base64.getEncoder().encodeToString(key.sign(canonical.toByteArray()))
        return set.trimEnd().removeSuffix("}") + ""","signature":"$signature","key_id":"$keyId"}"""
    }

    @Test
    fun aSetVerifiesWithEitherKeyAndWhateverItsKeyOrder() {
        val current = JdkKey()
        val next = JdkKey()
        val set = """{"version":4,"schema_version":1,"project":"p","flags":{"b":{"type":"string","default":"é\n"},"a":{"type":"int","default":3}}}"""
        val keys = listOf(SigningKey("k1", current.raw), SigningKey("k2", next.raw))
        assertTrue(SetSignature.verify(signed(set, current), keys))
        assertTrue(SetSignature.verify(signed(set, next, "k2"), keys))
        assertFalse(SetSignature.verify(signed(set, next, "k1"), keys))
        assertFalse(SetSignature.verify(signed(set, current, "k9"), keys))
        val reordered = signed(set, current).replace("{\"version\":4,\"schema_version\":1,", "{ \"schema_version\": 1, \"version\": 4, ")
        assertTrue(SetSignature.verify(reordered, keys))
        assertFalse(SetSignature.verify(signed(set, current).replace("\"default\":3", "\"default\":4"), keys))
        assertFalse(SetSignature.verify(set, keys))
        assertFalse(SetSignature.verify("not json", keys))
        assertTrue(SetSignature.verify(set, emptyList()))
        assertFalse(SetSignature.verify(signed(set, JdkKey()), keys))
    }

    @Test
    fun theSharedSigningCase() {
        val case = Json.parseToJsonElement(File(javaClass.getResource("/cases/signing/set.json")!!.toURI()).readText()).jsonObject
        val set = case.getValue("set").jsonObject
        val canonical = SetSignature.canonical(set)
        assertEquals(case.getValue("canonical").jsonPrimitive.content, canonical)
        assertEquals(case.getValue("canonical_utf8_hex").jsonPrimitive.content, canonical.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) })
        val signed = JsonObject(set + mapOf("signature" to case.getValue("signature"), "key_id" to case.getValue("key_id"))).toString()
        val keys = listOf(SigningKey.of(case.getValue("key_id").jsonPrimitive.content, case.getValue("public_key").jsonPrimitive.content)!!)
        assertTrue(SetSignature.verify(signed, keys))
        assertFalse(SetSignature.verify(signed.replace("gamification-app", "gamification-apq"), keys))
    }

    @Test
    fun canonicalForm() {
        assertEquals("""{"a":[1,2.5,true,null],"b":"x\"y"}""", SetSignature.canonical(Json.parseToJsonElement("""{ "b": "x\"y", "a": [1.0, 2.50, true, null] }""")))
    }
}
