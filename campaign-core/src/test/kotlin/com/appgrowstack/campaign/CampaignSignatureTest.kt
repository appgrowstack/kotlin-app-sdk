package com.appgrowstack.campaign

import com.appgrowstack.campaign.testing.CampaignEventRecorder
import com.appgrowstack.campaign.testing.FakeCampaignClock
import com.appgrowstack.campaign.testing.FakeCampaignSetFetcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CampaignSignatureTest {
    private val recorder = CampaignEventRecorder()
    private val signed = SharedSigning.signedSet
    private val changed = signed.replace("\"version\":12", "\"version\":13")

    private fun engine(storage: CampaignStorage, answer: FakeCampaignSetFetcher.() -> Unit) = CampaignEngine(
        context = CampaignContext(appVersion = "3.3.0", build = "330", channel = "play", lang = "ja", region = "JP"),
        person = { "user-6" }, placements = emptyList(), storage = storage, record = recorder.record,
        fetcher = FakeCampaignSetFetcher(SharedSigning.keys).apply(answer), clock = FakeCampaignClock(0),
    )

    private fun rejected() = recorder.events.filter { it.name == "campaign_rejected" }.map { it.params["reason"] to it.params["set_version"] }

    @Test
    fun aSignedSetIsUsedAndStored() = runTest {
        val storage = InMemoryCampaignStorage()
        val engine = engine(storage) { enqueueSet(signed, "\"v12\"") }
        engine.refresh()
        assertEquals(12, engine.set?.version)
        assertEquals(signed, storage.loadSet())
        assertEquals("\"v12\"", storage.loadState()?.etag)
        assertEquals(emptyList(), rejected())
    }

    @Test
    fun aChangedSetIsNeitherUsedNorStored() = runTest {
        val storage = InMemoryCampaignStorage()
        val engine = engine(storage) { enqueueSet(changed) }
        engine.refresh()
        assertNull(engine.set)
        assertNull(storage.loadSet())
        assertEquals(listOf<Pair<CampaignValue?, CampaignValue?>>(CampaignValue.of("bad_signature") to CampaignValue.of(13)), rejected())
    }

    @Test
    fun aStoredSetThatWasChangedIsNotUsed() = runTest {
        val engine = engine(InMemoryCampaignStorage(changed)) { enqueueFailure() }
        engine.refresh()
        assertNull(engine.set)
    }

    @Test
    fun aBundledSetWithoutASignatureIsUsedButNotStored() = runTest {
        val storage = InMemoryCampaignStorage()
        val engine = engine(storage) { enqueueBundled(changed, "\"bundled\"") }
        engine.refresh()
        assertEquals(13, engine.set?.version)
        assertNull(storage.loadSet())
        assertNull(storage.loadState()?.etag)
        assertEquals(emptyList(), rejected())
    }
}
