package com.appgrowstack.stack

import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList

public data class AppGrowStackPreviewLink(
    val campaigns: List<Campaign> = emptyList(),
    val experiments: List<Experiment> = emptyList(),
) {
    public data class Campaign(val campaign: String, val screen: String? = null)

    public data class Experiment(val experiment: String, val variant: String)

    public val variants: Map<String, String>
        get() = buildMap { experiments.forEach { putIfAbsent(it.experiment, it.variant) } }

    public companion object {
        public const val PATH: String = "/app/preview/"
        private const val EXPERIMENT = "experiment"
        private val ID = Regex("[A-Za-z0-9_-]{1,128}")

        public fun parse(url: String): AppGrowStackPreviewLink? {
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            val raw = uri.rawPath ?: return null
            if (!raw.startsWith(PATH)) return null
            val encoded = raw.removePrefix(PATH)
            if (encoded.contains("/")) return null
            val payload = runCatching { URLDecoder.decode(encoded.replace("+", "%2B"), Charsets.UTF_8) }.getOrNull() ?: return null
            return parsePayload(payload)
        }

        public fun parsePayload(payload: String): AppGrowStackPreviewLink? {
            val campaigns = mutableListOf<Campaign>()
            val experiments = mutableListOf<Experiment>()
            for (item in payload.split(",")) {
                val parts = item.split("=", limit = 2).map { it.trim() }
                val key = parts[0]
                if (!ID.matches(key)) continue
                when {
                    key == EXPERIMENT -> {
                        val pair = parts.getOrNull(1)?.split(":")?.map { it.trim() } ?: emptyList()
                        if (pair.size == 2 && ID.matches(pair[0]) && ID.matches(pair[1])) experiments += Experiment(pair[0], pair[1])
                    }
                    parts.size == 1 -> campaigns += Campaign(key)
                    ID.matches(parts[1]) -> campaigns += Campaign(key, parts[1])
                }
            }
            if (campaigns.isEmpty() && experiments.isEmpty()) return null
            return AppGrowStackPreviewLink(campaigns, experiments)
        }
    }
}

internal class AppGrowStackPreviewBox {
    @Volatile
    internal var link: AppGrowStackPreviewLink? = null
        private set
    private val listeners = CopyOnWriteArrayList<(AppGrowStackPreviewLink) -> Unit>()

    @Synchronized
    internal fun set(link: AppGrowStackPreviewLink) {
        this.link = link
        listeners.forEach { it(link) }
    }

    @Synchronized
    internal fun listen(listener: (AppGrowStackPreviewLink) -> Unit) {
        listeners += listener
        link?.let(listener)
    }
}

public val AppGrowStack.previewLink: AppGrowStackPreviewLink? get() = previewBox.link

public fun AppGrowStack.handlePreview(url: String): Boolean {
    if (!app.environment.isSandbox) return false
    val link = AppGrowStackPreviewLink.parse(url) ?: return false
    previewBox.set(link)
    return true
}

public fun AppGrowStack.onPreview(listener: (AppGrowStackPreviewLink) -> Unit) {
    previewBox.listen(listener)
}

public fun AppGrowStack.pinExperiments(variants: Map<String, String>) {
    val current = previewBox.link ?: AppGrowStackPreviewLink()
    val pinned = variants.map { (experiment, variant) -> AppGrowStackPreviewLink.Experiment(experiment, variant) }
    if (pinned == current.experiments) return
    previewBox.set(current.copy(experiments = pinned))
}
