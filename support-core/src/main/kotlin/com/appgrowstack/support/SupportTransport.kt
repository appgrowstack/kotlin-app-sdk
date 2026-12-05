package com.appgrowstack.support

public data class SupportCapabilities(
    val replies: Boolean,
    val images: Boolean,
)

public interface SupportTransport {
    public val capabilities: SupportCapabilities

    public suspend fun submit(request: SupportRequest, context: SupportContext, lang: String): SupportSubmission

    public suspend fun tickets(): List<SupportTicket>

    public suspend fun reply(body: String, ticketId: String): SupportMessage
}

public data class SupportSubmission(
    val ticketId: String,
    val unsentImages: List<SupportImage> = emptyList(),
)

public fun interface HelpArticleSource {
    public suspend fun articles(lang: String): List<HelpArticle>
}

public sealed class SupportError(message: String) : Exception(message) {
    public data object RateLimited : SupportError("rate limited")

    public data object NotFound : SupportError("not found")

    public data class Rejected(val status: Int, val code: String, val reason: String) : SupportError("$status $code: $reason")

    public data class Transport(val reason: String) : SupportError(reason)

    public data object Unsupported : SupportError("unsupported")
}
