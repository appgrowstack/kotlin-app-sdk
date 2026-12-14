package com.appgrowstack.links.android

import android.content.Context
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import com.appgrowstack.links.InstallReferrer
import com.appgrowstack.links.InstallReferrerSource
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

public class PlayInstallReferrerSource(context: Context) : InstallReferrerSource {
    private val context = context.applicationContext

    override suspend fun read(): InstallReferrer = suspendCancellableCoroutine { continuation ->
        val client = InstallReferrerClient.newBuilder(context).build()
        fun finish(result: InstallReferrer) {
            runCatching { client.endConnection() }
            if (continuation.isActive) continuation.resume(result)
        }
        continuation.invokeOnCancellation { runCatching { client.endConnection() } }
        runCatching {
            client.startConnection(object : InstallReferrerStateListener {
                override fun onInstallReferrerSetupFinished(responseCode: Int) {
                    finish(answer(responseCode) { client.installReferrer.installReferrer })
                }

                override fun onInstallReferrerServiceDisconnected() {
                    finish(InstallReferrer.RetryLater)
                }
            })
        }.onFailure { finish(InstallReferrer.RetryLater) }
    }

    internal companion object {
        fun answer(responseCode: Int, referrer: () -> String?): InstallReferrer = when (responseCode) {
            InstallReferrerClient.InstallReferrerResponse.OK ->
                runCatching(referrer).fold(
                    onSuccess = { text -> text?.takeIf { it.isNotBlank() }?.let(InstallReferrer::Found) ?: InstallReferrer.None },
                    onFailure = { InstallReferrer.RetryLater },
                )
            InstallReferrerClient.InstallReferrerResponse.SERVICE_UNAVAILABLE,
            InstallReferrerClient.InstallReferrerResponse.SERVICE_DISCONNECTED -> InstallReferrer.RetryLater
            else -> InstallReferrer.None
        }
    }
}
