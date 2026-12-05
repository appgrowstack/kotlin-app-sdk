package com.appgrowstack.auth

public sealed class AuthError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    public data object Offline : AuthError("offline")

    public data class Unauthorized(val reason: String?) : AuthError("unauthorized_${reason ?: "unknown"}")

    public data object CredentialAlreadyInUse : AuthError("credential_already_in_use")

    public data object AccountNotFound : AuthError("account_not_found")

    public data class Server(val status: Int, val reason: String) : AuthError("server_${status}_$reason")

    public data object MalformedResponse : AuthError("malformed_response")

    public data object SignedOut : AuthError("signed_out")

    public class Storage(cause: Throwable) : AuthError("storage_failed", cause) {
        override fun toString(): String = "AuthError.Storage(${cause?.javaClass?.simpleName})"
    }

    public data class LegacyUnreadable(val reason: String) : AuthError("legacy_unreadable_$reason")
}
