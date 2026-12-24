package com.appgrowstack.config.testing

import com.appgrowstack.config.ConfigEvent
import com.appgrowstack.config.ConfigFetchResult
import com.appgrowstack.config.ConfigSetSource
import com.appgrowstack.rules.SigningKey

public class FakeConfigSetSource(
    vararg answers: ConfigFetchResult,
    override val signingKeys: List<SigningKey> = emptyList(),
) : ConfigSetSource {
    private val queue = ArrayDeque(answers.toList())
    public val asked: MutableList<String?> = mutableListOf()

    override suspend fun fetch(etag: String?): ConfigFetchResult {
        asked += etag
        return if (queue.size > 1) queue.removeFirst() else queue.firstOrNull() ?: ConfigFetchResult.NotModified
    }
}

public class ConfigEventRecorder {
    public val events: MutableList<ConfigEvent> = mutableListOf()

    public fun record(event: ConfigEvent) {
        events += event
    }

    public fun named(name: String): List<ConfigEvent> = events.filter { it.name == name }
}
