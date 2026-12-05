package com.appgrowstack.support

import java.net.URLEncoder

public class MailSupportTransport(
    public val to: String,
    private val open: suspend (String) -> Boolean,
) : SupportTransport {
    override val capabilities: SupportCapabilities = SupportCapabilities(replies = false, images = false)

    override suspend fun submit(request: SupportRequest, context: SupportContext, lang: String): SupportSubmission {
        if (!open(mailtoUri(request, context))) throw SupportError.Transport("no mail app")
        return SupportSubmission("mail")
    }

    override suspend fun tickets(): List<SupportTicket> = emptyList()

    override suspend fun reply(body: String, ticketId: String): SupportMessage = throw SupportError.Unsupported

    public fun mailtoUri(request: SupportRequest, context: SupportContext): String {
        val subject = request.subject?.trim()?.takeIf { it.isNotEmpty() }?.take(120) ?: "[${request.category.wire}]"
        val body = request.body.trim().take(4000) + "\n\n---\n" + context.readableLines.joinToString("\n")
        return "mailto:$to?subject=${encode(subject)}&body=${encode(body)}"
    }

    private fun encode(text: String): String = URLEncoder.encode(text, Charsets.UTF_8).replace("+", "%20")
}
