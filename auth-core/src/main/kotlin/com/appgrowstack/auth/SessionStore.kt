package com.appgrowstack.auth

public interface SessionStore {
    public suspend fun load(): Session?
    public suspend fun save(session: Session)
    public suspend fun clear()
}

public class InMemorySessionStore(@Volatile private var session: Session? = null) : SessionStore {
    override suspend fun load(): Session? = session

    override suspend fun save(session: Session) {
        this.session = session
    }

    override suspend fun clear() {
        session = null
    }
}

public sealed interface LegacyCredential {
    public data class IdToken(val token: String) : LegacyCredential {
        override fun toString(): String = "LegacyCredential.IdToken"
    }

    public data class RefreshToken(val token: String) : LegacyCredential {
        override fun toString(): String = "LegacyCredential.RefreshToken"
    }
}

public fun interface LegacySessionSource {
    public suspend fun legacyCredential(): LegacyCredential?

    public suspend fun clearLegacy() {}
}

public open class LegacyCredentialUnreadable(public val reason: String, cause: Throwable? = null) : Exception("legacy_unreadable_$reason", cause)

public fun interface AccessTokenProvider {
    public suspend fun accessToken(rejected: String?): String
}
