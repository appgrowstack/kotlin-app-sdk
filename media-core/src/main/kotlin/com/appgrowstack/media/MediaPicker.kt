package com.appgrowstack.media

public data class MediaDevice(
    val today: String,
    val lang: String?,
    val country: String?,
    val segments: Set<String>,
    val platform: String,
    val appearance: MediaAppearance,
    val avif: Boolean,
    val scale: Double,
    val displayWidth: Double?,
)

public data class MediaPick(val variant: Int, val file: MediaFile)

public object MediaPicker {
    public const val APPEARANCE_WEIGHT: Int = 8
    public const val SEGMENT_WEIGHT: Int = 4
    public const val COUNTRY_WEIGHT: Int = 2
    public const val LANG_WEIGHT: Int = 1

    public fun pick(entry: MediaEntry, device: MediaDevice): MediaPick? {
        val index = variant(entry.variants, device) ?: return null
        val file = file(entry.variants[index].files, device) ?: return null
        return MediaPick(index, file)
    }

    public fun variant(variants: List<MediaVariant>, device: MediaDevice): Int? {
        var best: Pair<Int, Int>? = null
        variants.forEachIndexed { index, variant ->
            if (!inPeriod(variant, device.today)) return@forEachIndexed
            val weight = weight(variant, device) ?: return@forEachIndexed
            if (best == null || weight > best!!.second) best = index to weight
        }
        return best?.first
    }

    public fun file(files: List<MediaFile>, device: MediaDevice): MediaFile? {
        val candidates = preferredFormat(files.filter { it.fileExtension != null }, device.avif)
        val sized = candidates.filter { it.width != null }.sortedBy { it.width }
        val largest = sized.lastOrNull() ?: return candidates.firstOrNull()
        val width = device.displayWidth ?: return largest
        val target = width * device.scale
        return sized.firstOrNull { it.width!!.toDouble() >= target } ?: largest
    }

    internal fun inPeriod(variant: MediaVariant, today: String): Boolean =
        (variant.from == null || variant.from <= today) && (variant.until == null || today <= variant.until)

    internal fun weight(variant: MediaVariant, device: MediaDevice): Int? {
        var weight = 0
        val condition = variant.`when`
        if (condition != null) {
            condition.country?.let { countries ->
                if (device.country == null || device.country !in countries) return null
                weight += COUNTRY_WEIGHT
            }
            condition.segment?.let { segments ->
                if (segments.none { it in device.segments }) return null
                weight += SEGMENT_WEIGHT
            }
            condition.platform?.let { platforms -> if (device.platform !in platforms) return null }
            condition.appearance?.let { appearance ->
                if (appearance != device.appearance) return null
                weight += APPEARANCE_WEIGHT
            }
        }
        variant.langs?.let { langs ->
            if (!MediaLang.matches(langs, device.lang)) return null
            weight += LANG_WEIGHT
        }
        return weight
    }

    private fun preferredFormat(files: List<MediaFile>, avif: Boolean): List<MediaFile> {
        val avifFiles = files.filter { it.type == "image/avif" }
        val webpFiles = files.filter { it.type == "image/webp" }
        if (avif && avifFiles.isNotEmpty()) return avifFiles
        if (webpFiles.isNotEmpty()) return webpFiles
        return files
    }
}

public object MediaLang {
    internal data class Tag(val language: String, val script: String?, val region: String?)

    private val LEGACY = mapOf("in" to "id", "iw" to "he", "ji" to "yi", "jw" to "jv", "tl" to "fil", "mo" to "ro", "no" to "nb")
    private val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")
    private val LANGUAGE = Regex("[a-z]{2,3}")
    private val SCRIPT = Regex("[A-Za-z]{4}")
    private val REGION = Regex("[A-Za-z]{2}|[0-9]{3}")

    public fun matches(available: List<String>, tag: String?): Boolean {
        val want = tag?.let { parse(it, guessScript = true) } ?: return false
        return available.any { key ->
            val offered = parse(key, guessScript = false) ?: return@any false
            offered.language == want.language && (offered.script == null || want.script == null || offered.script == want.script)
        }
    }

    internal fun parse(tag: String, guessScript: Boolean): Tag? {
        val parts = tag.trim().replace('_', '-').split('-').filter { it.isNotEmpty() }
        val head = parts.firstOrNull()?.lowercase() ?: return null
        if (!LANGUAGE.matches(head)) return null
        val language = LEGACY[head] ?: head
        var script: String? = null
        var region: String? = null
        for (part in parts.drop(1)) {
            if (script == null && region == null && SCRIPT.matches(part)) {
                script = part.substring(0, 1).uppercase() + part.substring(1).lowercase()
            } else if (region == null && REGION.matches(part)) {
                region = part.uppercase()
            }
        }
        if (language == "zh" && script == null && (guessScript || region != null)) {
            script = if (region != null && region in TRADITIONAL_CHINESE_REGIONS) "Hant" else "Hans"
        }
        return Tag(language, script, region)
    }
}
