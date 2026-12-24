package com.appgrowstack.campaign.testing

import com.appgrowstack.campaign.CampaignClock
import com.appgrowstack.campaign.CampaignEvent
import com.appgrowstack.campaign.CampaignFetchResult
import com.appgrowstack.campaign.CampaignImagePrefetching
import com.appgrowstack.campaign.CampaignParamType
import com.appgrowstack.campaign.CampaignParams
import com.appgrowstack.campaign.CampaignValue
import com.appgrowstack.campaign.CampaignSetFetching
import com.appgrowstack.rules.SigningKey
import kotlinx.coroutines.yield
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

public class FakeCampaignSetFetcher(override val signingKeys: List<SigningKey> = emptyList()) : CampaignSetFetching {
    private val queue = ConcurrentLinkedQueue<Result<CampaignFetchResult>>()
    public val etags: MutableList<String?> = CopyOnWriteArrayList()

    public fun enqueueSet(body: String, etag: String? = null) { queue.add(Result.success(CampaignFetchResult.Fetched(body, etag))) }
    public fun enqueueBundled(body: String, etag: String? = null) { queue.add(Result.success(CampaignFetchResult.Bundled(body, etag))) }
    public fun enqueueNotModified() { queue.add(Result.success(CampaignFetchResult.NotModified)) }
    public fun enqueueFailure() { queue.add(Result.failure(IllegalStateException("offline"))) }

    override suspend fun fetch(etag: String?): CampaignFetchResult {
        etags.add(etag)
        return (queue.poll() ?: Result.failure(IllegalStateException("offline"))).getOrThrow()
    }
}

public class FakeCampaignClock(start: Long) : CampaignClock {
    private val millis = AtomicLong(start)
    override fun now(): Long = millis.get()
    public fun advance(millis: Long) { this.millis.addAndGet(millis) }
    override suspend fun sleep(millis: Long) {
        advance(millis)
        yield()
    }
}

public class CampaignEventRecorder {
    public val events: MutableList<CampaignEvent> = CopyOnWriteArrayList()
    public val record: (CampaignEvent) -> Unit = { events.add(it) }
    public fun named(name: String): List<CampaignEvent> = events.filter { it.name == name }
}

public class FakeImagePrefetcher(private val ready: Boolean = true) : CampaignImagePrefetching {
    override suspend fun prefetch(url: String): Boolean = ready
}

public class FakeCampaignParams(private val values: Map<String, CampaignValue> = emptyMap()) : CampaignParams {
    public val read: MutableList<String> = CopyOnWriteArrayList()
    public val exposed: MutableList<String> = CopyOnWriteArrayList()

    override fun read(key: String, type: CampaignParamType): CampaignValue? {
        read += key
        return values[key]
    }

    override fun expose(key: String) {
        exposed += key
    }
}
