package com.appgrowstack.links

import java.net.URI

public class ShortLink private constructor(public val domain: String, public val code: String) {
    public enum class Kind(public val path: String) {
        GENERATED("l"),
        NAMED("go"),
    }

    public val kind: Kind get() = if (isGenerated(code)) Kind.GENERATED else Kind.NAMED

    public val url: String get() = "https://$domain/${kind.path}/$code"

    override fun equals(other: Any?): Boolean = other is ShortLink && other.domain == domain && other.code == code
    override fun hashCode(): Int = 31 * domain.hashCode() + code.hashCode()
    override fun toString(): String = url

    public companion object {
        public fun of(domain: String, code: String): ShortLink? =
            if ((isGenerated(code) || isNamed(code)) && domain.isNotEmpty()) ShortLink(domain.lowercase(), code) else null

        public fun parse(url: String): ShortLink? {
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            if (uri.scheme != "https") return null
            val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
            val parts = (uri.rawPath ?: "").split("/").filter { it.isNotEmpty() }
            if (parts.size != 2) return null
            val kind = Kind.entries.firstOrNull { it.path == parts[0] } ?: return null
            val code = parts[1]
            val ok = when (kind) {
                Kind.GENERATED -> isGenerated(code)
                Kind.NAMED -> isNamed(code) && !isGenerated(code)
            }
            return if (ok && host.isNotEmpty()) ShortLink(host, code) else null
        }

        internal fun isGenerated(code: String): Boolean =
            code.length == 8 && code.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } && code.any { it in 'A'..'Z' }

        internal fun isNamed(code: String): Boolean {
            if (code.length !in 2..40) return false
            fun lowerOrDigit(c: Char) = c in 'a'..'z' || c in '0'..'9'
            return lowerOrDigit(code[0]) && code.drop(1).all { lowerOrDigit(it) || it == '-' }
        }
    }
}
