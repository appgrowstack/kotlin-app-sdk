package com.appgrowstack.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

public class SessionManager(
    private val api: AuthApi,
    private val store: SessionStore,
    private val installId: suspend () -> String,
    private val legacy: LegacySessionSource? = null,
    private val createsAnonymous: Boolean = true,
    private val now: () -> Long = System::currentTimeMillis,
) : AccessTokenProvider {
    private val lock = Mutex()

    @Volatile
    private var cached: Session? = null

    private var loaded = false

    private var legacyClosed = false

    private val userFlow = MutableStateFlow<AuthUser?>(null)

    public val user: StateFlow<AuthUser?> = userFlow.asStateFlow()

    public suspend fun currentUser(): AuthUser? = (cached ?: storage { store.load() })?.user

    public suspend fun session(): Session {
        cached?.let { if (isFresh(it)) return it }
        return lock.withLock {
            val current = loadedSession()
            when {
                current == null -> establish()
                isFresh(current) -> current
                else -> refreshBeforeExpiry(current)
            }
        }
    }

    override suspend fun accessToken(rejected: String?): String {
        if (rejected == null) return session().accessToken
        return lock.withLock {
            val current = loadedSession()
            when {
                current == null -> establish()
                current.accessToken != rejected -> current
                else -> refreshAfterRejection(current)
            }
        }.accessToken
    }

    public suspend fun abandonLegacy(): Unit = lock.withLock { legacyClosed = true }

    public suspend fun <T> authorized(isUnauthorized: (T) -> Boolean, request: suspend (accessToken: String) -> T): T {
        val token = accessToken(rejected = null)
        val first = request(token)
        if (!isUnauthorized(first)) return first
        return request(accessToken(rejected = token))
    }

    public suspend fun link(credential: SignInCredential): LinkResult {
        val token = accessToken(rejected = null)
        return try {
            link(credential, token)
        } catch (error: AuthError.Unauthorized) {
            if (error.reason !in BEARER_REJECTED) throw error
            link(credential, accessToken(rejected = token))
        }
    }

    public suspend fun signIn(credential: SignInCredential): AuthUser = lock.withLock {
        switchTo(exchange(credential, accessToken = null, mode = SignInMode.LinkOrSignIn)).user
    }

    public suspend fun signInExisting(credential: SignInCredential): AuthUser? = existing(credential, currentAccessToken())?.commit()

    public suspend fun findExisting(credential: SignInCredential): PendingSwitch? = existing(credential, accessToken = null)

    private suspend fun existing(credential: SignInCredential, accessToken: String?): PendingSwitch? = try {
        PendingSwitch(this, exchange(credential, accessToken, SignInMode.SignInExisting))
    } catch (_: AuthError.AccountNotFound) {
        null
    }

    private suspend fun currentAccessToken(): String? = lock.withLock {
        val current = loadedSession() ?: return@withLock null
        if (isFresh(current)) return@withLock current.accessToken
        try {
            adopt(api.refresh(current.refreshToken)).accessToken
        } catch (_: AuthError) {
            current.accessToken.takeIf { now() < current.accessTokenExpiresAt }
        }
    }

    public suspend fun signInWith(session: Session): AuthUser = commit(session)

    internal suspend fun commit(pending: Session): AuthUser = lock.withLock { switchTo(pending).user }

    internal suspend fun discard(pending: Session) {
        try {
            api.signOut(pending.accessToken)
        } catch (_: AuthError) {
        }
    }

    public suspend fun unlink(provider: Provider): AuthUser {
        val token = accessToken(rejected = null)
        val user = try {
            api.unlink(provider, token)
        } catch (error: AuthError.Unauthorized) {
            if (error.reason !in BEARER_REJECTED) throw error
            api.unlink(provider, accessToken(rejected = token))
        }
        return lock.withLock {
            loadedSession()?.takeIf { it.user.id == user.id }?.let { adopt(it.copy(user = user)) }
            user
        }
    }

    public suspend fun signOut(): Unit = lock.withLock {
        loadedSession()?.let { current ->
            try {
                api.signOut(current.accessToken)
            } catch (_: AuthError) {
            }
        }
        forget()
    }

    public suspend fun clear(): Unit = lock.withLock { forget() }

    private suspend fun loadedSession(): Session? {
        if (!loaded) {
            cached = storage { store.load() }
            loaded = true
            userFlow.value = cached?.user
        }
        return cached
    }

    private suspend fun establish(): Session {
        val credential = legacyCredential()
        if (credential != null) {
            val exchanged = try {
                api.firebase(credential, installId())
            } catch (error: AuthError) {
                if (!isLegacyRejected(error)) throw error
                null
            }
            exchanged?.let { adopt(it) }
            closeLegacy()
            if (exchanged != null) return exchanged
        }
        return startFresh()
    }

    private suspend fun legacyCredential(): LegacyCredential? {
        val source = legacy ?: return null
        if (legacyClosed) return null
        return try {
            source.legacyCredential()
        } catch (error: LegacyCredentialUnreadable) {
            throw AuthError.LegacyUnreadable(error.reason)
        }
    }

    private suspend fun closeLegacy() {
        legacyClosed = true
        try {
            legacy?.clearLegacy()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
        }
    }

    private suspend fun startFresh(): Session {
        if (!createsAnonymous) throw AuthError.SignedOut
        return adopt(api.anonymous(installId()))
    }

    private suspend fun refreshBeforeExpiry(current: Session): Session {
        val refreshed = try {
            api.refresh(current.refreshToken)
        } catch (_: AuthError.Unauthorized) {
            return startOver()
        } catch (error: AuthError) {
            if (now() < current.accessTokenExpiresAt) return current
            throw error
        }
        return adopt(refreshed)
    }

    private suspend fun refreshAfterRejection(current: Session): Session {
        val refreshed = try {
            api.refresh(current.refreshToken)
        } catch (_: AuthError.Unauthorized) {
            return startOver()
        }
        return adopt(refreshed)
    }

    private suspend fun startOver(): Session {
        forget()
        return startFresh()
    }

    private suspend fun link(credential: SignInCredential, accessToken: String): LinkResult = try {
        LinkResult.Linked(lock.withLock { adopt(exchange(credential, accessToken, SignInMode.LinkOrSignIn)) }.user)
    } catch (_: AuthError.CredentialAlreadyInUse) {
        LinkResult.AlreadyInUse(credential)
    }

    private suspend fun switchTo(next: Session): Session {
        val previous = loadedSession()
        adopt(next)
        legacyClosed = true
        if (previous != null && previous.user.id != next.user.id) {
            try {
                api.signOut(previous.accessToken)
            } catch (_: AuthError) {
            }
        }
        return next
    }

    private suspend fun exchange(credential: SignInCredential, accessToken: String?, mode: SignInMode): Session = when (credential) {
        is ProviderCredential -> when (credential.provider) {
            Provider.Apple -> api.apple(credential.token, credential.rawNonce, installId(), accessToken, mode)
            Provider.Google -> api.google(credential.token, credential.rawNonce, installId(), accessToken, mode)
        }
        is AppleWebCode -> api.appleWebExchange(credential.code, credential.codeVerifier, installId(), accessToken, mode)
    }

    private suspend fun adopt(session: Session): Session {
        cached = session
        loaded = true
        userFlow.value = session.user
        storage { store.save(session) }
        return session
    }

    private suspend fun forget() {
        cached = null
        loaded = true
        legacyClosed = true
        userFlow.value = null
        storage { store.clear() }
    }

    private suspend fun <T> storage(block: suspend () -> T): T = try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: AuthError) {
        throw error
    } catch (error: Exception) {
        throw AuthError.Storage(error)
    }

    private fun isLegacyRejected(error: AuthError): Boolean = when (error) {
        is AuthError.Unauthorized -> error.reason == AuthApiClient.INVALID_FIREBASE_REFRESH_TOKEN
        is AuthError.Server -> error.status == 410 && error.reason == AuthApiClient.ACCOUNT_DELETED
        else -> false
    }

    private fun isFresh(session: Session): Boolean = session.accessTokenExpiresAt - now() > REFRESH_MARGIN_MS

    public companion object {
        public const val REFRESH_MARGIN_MS: Long = 5 * 60 * 1000L

        private val BEARER_REJECTED = setOf("missing_token", "invalid_token", null)
    }
}

public class PendingSwitch internal constructor(private val manager: SessionManager, private val session: Session) {
    private val once = Mutex()
    private var done = false

    public val user: AuthUser get() = session.user

    public suspend fun commit(): AuthUser = once.withLock {
        if (!done) {
            done = true
            manager.commit(session)
        } else {
            session.user
        }
    }

    public suspend fun cancel(): Unit = once.withLock {
        if (!done) {
            done = true
            manager.discard(session)
        }
    }

    override fun toString(): String = "PendingSwitch(user=${session.user})"
}

public sealed interface LinkResult {
    public data class Linked(val user: AuthUser) : LinkResult

    public data class AlreadyInUse(val credential: SignInCredential) : LinkResult
}
