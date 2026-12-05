package com.appgrowstack.stack

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

public object AppGrowStackOwnerClaim {
    public const val PATH: String = "/app/owner-claim/"
    public const val HEADER: String = "AppGrowStack-Owner-Claim"
    private val TOKEN = Regex("[A-Za-z0-9]{32}")

    public fun token(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        val path = uri.path ?: return null
        if (!path.startsWith(PATH)) return null
        return path.removePrefix(PATH).takeIf(TOKEN::matches)
    }
}

public suspend fun AppGrowStack.claimOwner(url: String): Boolean {
    val token = AppGrowStackOwnerClaim.token(url) ?: return false
    return withContext(Dispatchers.IO) {
        runCatching {
            val base = request("GET", AppGrowStackSegments.PATH, AppGrowStackSdk.NAME, AppGrowStackSdk.VERSION)
            send(AppGrowStackRequest(base.method, base.url, base.headers + (AppGrowStackOwnerClaim.HEADER to token), null))
        }.getOrNull()?.let { AppGrowStackAnswer.of(it.status) == AppGrowStackAnswer.Accepted } ?: false
    }
}
