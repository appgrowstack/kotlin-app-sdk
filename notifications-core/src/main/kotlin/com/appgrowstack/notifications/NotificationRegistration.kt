package com.appgrowstack.notifications

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex

public class NotificationRegistration(
    private val store: RegistrationStore,
    private val context: () -> DeviceContext,
    private val permission: NotificationPermission,
    private val fetchToken: suspend () -> String?,
    private val send: suspend (DeviceRegistration) -> Unit,
    private val unregister: suspend (String) -> Unit,
    private val onFailure: (RegistrationFailure) -> Unit = {},
) {
    private val syncing = Mutex()
    @Volatile private var device: DeviceRegistration? = null
    @Volatile private var syncAgain = false

    public val account: String? get() = store.account

    public suspend fun authorization(): NotificationAuthorization = permission.authorization()

    public suspend fun requestAuthorization(): NotificationAuthorization {
        permission.request()
        return refresh()
    }

    public suspend fun signIn(account: String): NotificationAuthorization {
        store.account = account
        return refresh()
    }

    public suspend fun signOut() {
        (store.registered?.registration?.token ?: store.token)?.let { store.tokenToUnregister = it }
        store.account = null
        store.registered = null
        sync()
    }

    public fun forgetAccount() {
        store.account = null
        store.registered = null
    }

    public suspend fun refresh(): NotificationAuthorization {
        val authorization = permission.authorization()
        val token = if (authorization.allowsDelivery) currentToken() else store.token
        submit(token, authorization)
        return authorization
    }

    public suspend fun didReceiveToken(token: String) {
        store.token = token
        submit(token, permission.authorization())
    }

    private suspend fun currentToken(): String? = try {
        fetchToken()?.also { store.token = it } ?: store.token
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        onFailure(RegistrationFailure.Token(error))
        store.token
    }

    private suspend fun submit(token: String?, authorization: NotificationAuthorization) {
        val context = context()
        device = DeviceRegistration(token, context.timeZone, context.locale, context.appVersion, authorization)
        sync()
    }

    private suspend fun sync() {
        if (!syncing.tryLock()) {
            syncAgain = true
            return
        }
        try {
            do {
                syncAgain = false
                unregisterLeftover()
                registerIfChanged()
            } while (syncAgain)
        } finally {
            syncing.unlock()
        }
    }

    private suspend fun unregisterLeftover() {
        val token = store.tokenToUnregister ?: return
        try {
            unregister(token)
            if (store.tokenToUnregister == token) store.tokenToUnregister = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onFailure(RegistrationFailure.Unregister(error))
        }
    }

    private suspend fun registerIfChanged() {
        val account = store.account ?: return
        val device = device ?: return
        val next = RegisteredDevice(account, device)
        if (next == store.registered) return
        try {
            send(device)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onFailure(RegistrationFailure.Send(error))
            return
        }
        if (store.account != account) return
        store.registered = next
        if (store.tokenToUnregister == device.token) store.tokenToUnregister = null
    }
}
