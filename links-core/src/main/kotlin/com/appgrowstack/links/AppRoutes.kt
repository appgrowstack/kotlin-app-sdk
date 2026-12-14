package com.appgrowstack.links

import java.net.URI
import java.net.URISyntaxException

public data class AppUrlMatch(
    val path: String,
    val code: String?,
    val destination: AppRouteDestination?,
)

public data class FilledLinkPreview(
    val title: String?,
    val description: String?,
    val image: String?,
)

public class AppRoutes(
    public val webDomain: String,
    public val scheme: String? = null,
    public val routes: List<AppRoute>,
) {
    public constructor(webDomain: String, file: AppRoutesFile) : this(webDomain, file.scheme, file.routes)

    public companion object {
        public const val PATH_PREFIX: String = "/app/"

        private val PLACEHOLDER = Regex("""\{([a-z][a-z0-9_]{0,31})\}""")

        internal fun bareHost(host: String): String = host.lowercase().removePrefix("www.")
    }

    public fun route(id: String): AppRoute? = routes.firstOrNull { it.id == id }

    public fun match(url: String): AppUrlMatch? {
        val uri = try {
            URI(httpsForm(url))
        } catch (_: URISyntaxException) {
            return null
        }
        if (uri.scheme?.lowercase() != "https") return null
        val host = uri.host ?: return null
        if (bareHost(host) != bareHost(webDomain)) return null
        val rawPath = uri.rawPath ?: return null
        if (rawPath != "/app" && !rawPath.startsWith(PATH_PREFIX)) return null
        val path = rawPath.drop(PATH_PREFIX.length).trimEnd('/')
        val c = queryValue(uri.rawQuery, "c")
        val code = c?.takeIf(LinkText::isLinkCode)
        val decoded = if (path.isEmpty()) emptyList() else path.split("/").map(LinkText::decodeComponent)
        if (decoded.any { it == null }) return AppUrlMatch(path, code, null)
        val parts = decoded.filterNotNull()
        var best: Pair<AppRoute, Map<String, String>>? = null
        for (route in routes) {
            val params = paramsOf(route, parts) ?: continue
            if (best == null || route.literalCount > best.first.literalCount) best = route to params
        }
        return AppUrlMatch(path, code, best?.let { AppRouteDestination(it.first.id, it.second) })
    }

    public fun problems(destination: AppRouteDestination): List<String> {
        val route = route(destination.route) ?: return listOf("unknown route ${destination.route}")
        val out = mutableListOf<String>()
        for (name in route.paramNames) {
            val value = destination.params[name]
            if (value == null) {
                out += "missing $name"
                continue
            }
            if (route.params[name]?.accepts(value) != true) out += "$name does not accept $value"
        }
        for (name in destination.params.keys.sorted()) if (name !in route.params) out += "$name is not a parameter of ${route.id}"
        return out
    }

    public fun url(destination: AppRouteDestination, code: String? = null): String? {
        if (problems(destination).isNotEmpty()) return null
        val route = route(destination.route) ?: return null
        val base = "https://$webDomain$PATH_PREFIX${appPath(route, destination.params)}"
        return if (code == null) base else "$base?c=${LinkText.encodeComponent(code)}"
    }

    public fun preview(destination: AppRouteDestination, override: LinkPreview? = null): FilledLinkPreview {
        val fallback = route(destination.route)?.og
        fun pick(read: (LinkPreview) -> String?): String? =
            fill(override?.let(read), destination.params) ?: fill(fallback?.let(read), destination.params)
        val image = pick { it.image }?.let { if (it.startsWith("https://")) it else "https://$webDomain/$it" }
        return FilledLinkPreview(pick { it.title }, pick { it.description }, image)
    }

    internal fun httpsForm(url: String): String {
        val scheme = scheme ?: return url
        val prefix = "$scheme://app"
        if (!url.lowercase().startsWith(prefix)) return url
        val rest = url.substring(prefix.length)
        if (rest.isNotEmpty() && rest[0] != '/' && rest[0] != '?') return url
        return "https://$webDomain/app$rest"
    }

    private fun queryValue(rawQuery: String?, name: String): String? {
        if (rawQuery == null) return null
        for (pair in rawQuery.split("&")) {
            val key = pair.substringBefore("=")
            if (key != name) continue
            val value = if ('=' in pair) pair.substringAfter("=") else ""
            return LinkText.decodeComponent(value.replace("+", " "))
        }
        return null
    }

    private fun paramsOf(route: AppRoute, parts: List<String>): Map<String, String>? {
        val segments = route.segments
        if (segments.size != parts.size) return null
        val params = mutableMapOf<String, String>()
        for ((segment, part) in segments.zip(parts)) {
            when (segment) {
                is AppRoute.Segment.Literal -> if (segment.text != part) return null
                is AppRoute.Segment.Param -> {
                    val spec = route.params[segment.name] ?: return null
                    if (!spec.accepts(part)) return null
                    params[segment.name] = part
                }
            }
        }
        return params
    }

    private fun appPath(route: AppRoute, params: Map<String, String>): String = route.segments.joinToString("/") {
        when (it) {
            is AppRoute.Segment.Literal -> it.text
            is AppRoute.Segment.Param -> LinkText.encodeComponent(params[it.name].orEmpty())
        }
    }

    private fun fill(text: String?, params: Map<String, String>): String? {
        if (text == null) return null
        var missing = false
        val out = PLACEHOLDER.replace(text) { match ->
            params[match.groupValues[1]] ?: run {
                missing = true
                ""
            }
        }
        return if (missing) null else out
    }
}
