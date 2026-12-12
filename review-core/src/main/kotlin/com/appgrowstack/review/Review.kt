package com.appgrowstack.review

import kotlinx.coroutines.CancellationException
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean

public object ReviewSdk {
    public const val NAME: String = "kotlin-app-review"
    public const val VERSION: String = "0.20.2"
}

public enum class ReviewAbandonment(public val wire: String) {
    NO_HOST("no_host"), ALREADY_PENDING("already_pending"), INTERRUPTED("interrupted"), FAILED("failed"),
}

public sealed interface ReviewAskOutcome {
    public data object Requested : ReviewAskOutcome
    public data class Abandoned(val reason: ReviewAbandonment) : ReviewAskOutcome
}

public fun interface ReviewPrompt {
    public suspend fun show(): ReviewAskOutcome
}

public class ReviewRequests(private val prompt: ReviewPrompt) {
    private val pending = AtomicBoolean(false)

    public suspend fun request(): ReviewAskOutcome {
        if (!pending.compareAndSet(false, true)) return ReviewAskOutcome.Abandoned(ReviewAbandonment.ALREADY_PENDING)
        return try {
            prompt.show()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ReviewAskOutcome.Abandoned(ReviewAbandonment.FAILED)
        } finally {
            pending.set(false)
        }
    }
}

public object WriteReviewLink {
    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    public fun market(packageName: String): String = "market://details?id=${checked(packageName)}"

    public fun web(packageName: String): String =
        "https://play.google.com/store/apps/details?id=${URLEncoder.encode(checked(packageName), Charsets.UTF_8)}"

    private fun checked(packageName: String): String {
        require(PACKAGE.matches(packageName)) { "package name: $packageName" }
        return packageName
    }
}
