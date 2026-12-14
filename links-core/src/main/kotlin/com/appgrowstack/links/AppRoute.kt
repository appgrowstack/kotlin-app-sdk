package com.appgrowstack.links

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
public enum class AppRouteNeed {
    @SerialName("onboarded") ONBOARDED,
    @SerialName("signed_in") SIGNED_IN,
    @SerialName("premium") PREMIUM,
}

@Serializable
public data class AppRouteParam(
    val type: Kind,
    val values: List<String>? = null,
) {
    @Serializable
    public enum class Kind {
        @SerialName("enum") ENUM,
        @SerialName("int") INT,
        @SerialName("id") ID,
    }

    internal fun accepts(value: String): Boolean = when (type) {
        Kind.ENUM -> values?.contains(value) ?: false
        Kind.INT -> LinkText.isInt(value)
        Kind.ID -> LinkText.isId(value)
    }
}

@Serializable
public data class LinkPreview(
    val title: String? = null,
    val description: String? = null,
    val image: String? = null,
)

@Serializable
public data class AppRoute(
    val id: String,
    val path: String,
    val title: String = "",
    val params: Map<String, AppRouteParam> = emptyMap(),
    val needs: Set<AppRouteNeed> = emptySet(),
    val og: LinkPreview? = null,
    @SerialName("web_fallback") val webFallback: String? = null,
) {
    internal sealed interface Segment {
        data class Literal(val text: String) : Segment

        data class Param(val name: String) : Segment
    }

    internal val segments: List<Segment>
        get() = path.split("/").map { part ->
            if (part.length > 2 && part.startsWith("{") && part.endsWith("}")) Segment.Param(part.substring(1, part.length - 1)) else Segment.Literal(part)
        }

    internal val paramNames: List<String> get() = segments.filterIsInstance<Segment.Param>().map { it.name }

    internal val literalCount: Int get() = segments.count { it is Segment.Literal }
}

@Serializable
public data class AppRouteDestination(
    val route: String,
    val params: Map<String, String> = emptyMap(),
)

@Serializable
public data class AppRoutesFile(
    val scheme: String? = null,
    val routes: List<AppRoute>,
) {
    public companion object {
        private val json = Json { ignoreUnknownKeys = true }

        public fun parse(text: String): AppRoutesFile = json.decodeFromString(serializer(), text)
    }
}

internal object LinkText {
    private const val COMPONENT_SAFE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.!~*'()"

    fun isDigit(c: Char): Boolean = c in '0'..'9'

    fun isLowerOrDigit(c: Char): Boolean = c in 'a'..'z' || isDigit(c)

    fun isAlnum(c: Char): Boolean = isLowerOrDigit(c) || c in 'A'..'Z'

    fun isInt(value: String): Boolean =
        value.length in 1..16 && value.all(::isDigit) && (value.length == 1 || value[0] != '0')

    fun isId(value: String): Boolean = value.length in 1..64 && value.all { isAlnum(it) || it == '-' }

    fun isLinkCode(value: String): Boolean {
        if ((value.length == 8 || value.length == 16) && value.all(::isAlnum)) return true
        if (value.length !in 2..40 || !isLowerOrDigit(value[0])) return false
        return value.drop(1).all { isLowerOrDigit(it) || it == '-' }
    }

    fun encodeComponent(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val c = (byte.toInt() and 0xff).toChar()
            if (c.code < 0x80 && c in COMPONENT_SAFE) append(c) else append('%').append("%02X".format(byte.toInt() and 0xff))
        }
    }

    fun decodeComponent(value: String): String? {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%') {
                if (i + 2 >= value.length) return null
                val hex = value.substring(i + 1, i + 3).toIntOrNull(16) ?: return null
                out.write(hex)
                i += 3
            } else {
                out.write(c.toString().toByteArray(Charsets.UTF_8))
                i += 1
            }
        }
        val decoder = Charsets.UTF_8.newDecoder()
        return try {
            decoder.decode(java.nio.ByteBuffer.wrap(out.toByteArray())).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            null
        }
    }
}
