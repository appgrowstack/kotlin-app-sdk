package com.appgrowstack.analytics

public object AnalyticsSdk {
    public const val NAME: String = "kotlin-app-analytics"
    public const val VERSION: String = "0.13.0"
}

public sealed interface AnalyticsValue {
    public data class Text(val value: String) : AnalyticsValue
    public data class Count(val value: Long) : AnalyticsValue
    public data class Number(val value: Double) : AnalyticsValue
    public data class Flag(val value: Boolean) : AnalyticsValue
}

public interface AnalyticsEvent {
    public val name: String
    public val parameters: Map<String, AnalyticsValue>
    public val occurredAtMs: Long? get() = null
}

public data class AnalyticsRecord(
    override val name: String,
    override val parameters: Map<String, AnalyticsValue> = emptyMap(),
    override val occurredAtMs: Long? = null,
) : AnalyticsEvent

public fun interface AnalyticsClient {
    public fun track(event: AnalyticsEvent)
}

public class MultiplexAnalytics(private val clients: List<AnalyticsClient>) : AnalyticsClient {
    override fun track(event: AnalyticsEvent) {
        clients.forEach { it.track(event) }
    }
}

public enum class AnalyticsChannel(public val wire: String) { DEBUG("debug"), PLAY_TEST("play_test"), PLAY("play") }
