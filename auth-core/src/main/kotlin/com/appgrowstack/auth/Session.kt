package com.appgrowstack.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.io.encoding.Base64

@Serializable
public data class Session(
    val user: AuthUser,
    val accessToken: String,
    val accessTokenExpiresAt: Long,
    val refreshToken: String,
    @SerialName("appgrowstack") val person: SessionPerson? = null,
) {
    override fun toString(): String = "Session(user=$user, accessTokenExpiresAt=$accessTokenExpiresAt)"
}

@Serializable
public data class SessionPerson(
    @SerialName("person_id") val personId: String,
    val merged: Boolean,
    @SerialName("merged_from") val mergedFrom: String? = null,
)

@Serializable
public data class AuthUser(
    val id: String,
    val linkedProviders: List<String> = emptyList(),
    val createdAt: Long,
) {
    val providers: Set<Provider> get() = linkedProviders.mapNotNullTo(mutableSetOf()) { Provider.fromWire(it) }
}

public enum class Provider(public val wire: String) {
    Apple("apple"),
    Google("google"),
    ;

    public companion object {
        public fun fromWire(value: String): Provider? = entries.firstOrNull { it.wire == value }
    }
}

public sealed interface SignInCredential {
    public val provider: Provider
}

public data class ProviderCredential(override val provider: Provider, val token: String, val rawNonce: String) : SignInCredential {
    override fun toString(): String = "ProviderCredential(provider=$provider)"
}

public class SignInNonce private constructor(public val raw: String) {
    public val hashed: String get() = sha256Hex(raw)

    override fun toString(): String = "SignInNonce"

    public companion object {
        public fun create(random: SecureRandom = SecureRandom()): SignInNonce = SignInNonce(randomBase64Url(random))

        internal fun sha256Hex(value: String): String =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

internal fun randomBase64Url(random: SecureRandom): String =
    Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(ByteArray(32).also { random.nextBytes(it) })

public data class AppleWebCode(val code: String, val codeVerifier: String) : SignInCredential {
    override val provider: Provider get() = Provider.Apple

    override fun toString(): String = "AppleWebCode"
}

public enum class SignInMode(public val wire: String) {
    LinkOrSignIn("link_or_sign_in"),

    SignInExisting("sign_in_existing"),
}

public val AuthJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

@Serializable
internal data class InstallRequest(val installId: String)

@Serializable
internal data class RefreshRequest(val refreshToken: String)

@Serializable
internal data class AppleRequest(val identityToken: String, val nonce: String, val installId: String, val mode: String)

@Serializable
internal data class IdTokenRequest(val idToken: String, val nonce: String, val installId: String, val mode: String)

@Serializable
internal data class FirebaseRequest(val idToken: String? = null, val refreshToken: String? = null, val installId: String)

@Serializable
internal data class AppleWebExchangeRequest(val code: String, val installId: String, val codeVerifier: String, val mode: String)

@Serializable
internal data class ErrorBody(val error: Detail) {
    @Serializable
    data class Detail(val reason: String, val message: String? = null)
}
