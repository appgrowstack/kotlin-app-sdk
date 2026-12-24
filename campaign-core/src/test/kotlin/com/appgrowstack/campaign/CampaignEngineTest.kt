package com.appgrowstack.campaign

import com.appgrowstack.campaign.testing.CampaignEventRecorder
import com.appgrowstack.campaign.testing.FakeCampaignClock
import com.appgrowstack.campaign.testing.FakeCampaignParams
import com.appgrowstack.campaign.testing.FakeCampaignSetFetcher
import com.appgrowstack.campaign.testing.FakeImagePrefetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Serializable
data class TrialOfferValues(
    val headline: String,
    val body: String,
    @SerialName("primary_label") val primaryLabel: String,
    @SerialName("secondary_label") val secondaryLabel: String,
    val image: CampaignImage? = null,
)

class CampaignEngineTest {
    private val start = CampaignTime.parse("2026-12-10T12:00:00+09:00")!!
    private val trialOffer = CampaignPlacement.of(
        "trial_offer", TrialOfferValues.serializer(),
        mapOf(
            "headline" to CampaignField.text(maxChars = 24), "body" to CampaignField.text(maxChars = 120),
            "primary_label" to CampaignField.text(maxChars = 24), "secondary_label" to CampaignField.text(maxChars = 12),
            "image" to CampaignField.image(),
        ),
    )
    private fun plain(name: String, fields: Map<String, CampaignField>) =
        CampaignPlacement(name, CampaignPlacementKind.MODAL, fields) { it }
    private val banner = plain("banner", mapOf(
        "title" to CampaignField.text(maxChars = 30), "note" to CampaignField.text(required = false),
        "badge" to CampaignField.string(), "count" to CampaignField.int(), "emphasize" to CampaignField.bool(),
        "image" to CampaignField.image(),
    ))
    private val paywallClosed = ObservedEvent("paywall_closed", mapOf("result" to CampaignValue.of("continue_free"), "source" to CampaignValue.of("habit_limit")))

    private fun caseSet(name: String, change: (JsonObject) -> JsonObject = { it }): String {
        val file = File(SharedCasesTest.directory, "inapp/$name.json")
        return change(SharedCasesTest.read(file).getValue("set").jsonObject).toString()
    }

    private inner class Harness(
        val person: String = "user-6",
        val busy: () -> Boolean = { false },
        appVersion: String = "3.3.0",
        stored: CampaignStoredState? = CampaignStoredState(firstSeenAt = start - 10 * 86_400_000L, lastAppVersion = appVersion),
        firstSeenAt: Long? = null,
        val params: CampaignParams = CampaignParams.None,
    ) {
        val fetcher = FakeCampaignSetFetcher()
        val storage = InMemoryCampaignStorage(state = stored)
        val clock = FakeCampaignClock(start)
        val recorder = CampaignEventRecorder()
        val reviews = mutableListOf<CampaignActionRequest>()
        val trials: MutableList<CampaignActionRequest> = java.util.concurrent.CopyOnWriteArrayList()
        var trialThrows: Exception? = null
        val context = CampaignContext("3.3.0", "330", "play", "ja", "JP", ZoneId.of("Asia/Tokyo"), firstSeenAt = firstSeenAt)
        val engine = engine(appVersion)

        fun engine(appVersion: String) = CampaignEngine(
            context = context.copy(appVersion = appVersion),
            person = { person },
            placements = listOf(trialOffer, banner, CampaignPlacement.system("review_ask"), CampaignSurvey.placement),
            facts = listOf(
                CampaignFact.device("is_premium", CampaignFactType.BOOL) { CampaignValue.of(false) },
                CampaignFact.device("has_trial_grant", CampaignFactType.BOOL) { CampaignValue.of(false) },
                CampaignFact.device("achieved_days", CampaignFactType.INT) { CampaignValue.of(5) },
                CampaignFact.server("trial_eligible", CampaignFactType.BOOL) { CampaignValue.of(true) },
            ),
            actions = listOf(
                CampaignAction("start_trial") { trialThrows?.let { e -> throw e }; trials.add(it); CampaignActionResult.COMPLETED },
                CampaignAction("request_review") { reviews.add(it); CampaignActionResult.COMPLETED },
                CampaignAction.submitAnswer(),
                CampaignAction("open_habit", mapOf(
                    "habit" to CampaignArgument(CampaignArgumentType.STRING, true),
                    "days" to CampaignArgument(CampaignArgumentType.INT, false),
                )) { CampaignActionResult.COMPLETED },
            ),
            assets = setOf("trial_gift"),
            storage = storage,
            record = recorder.record,
            fetcher = fetcher,
            isBusy = busy,
            clock = clock,
            images = FakeImagePrefetcher(),
            params = params,
        )

        suspend fun load(body: String) {
            fetcher.enqueueSet(body, "\"v7\"")
            engine.refresh()
        }
    }

    @Test
    fun appsOwnFirstSeenDateCountsWhenEarlier() = runTest {
        val tenDaysAgo = start - 10 * 86_400_000L
        suspend fun storedAfterLaunch(h: Harness): Long? {
            h.load(caseSet("show-after-paywall"))
            return h.storage.loadState()?.firstSeenAt
        }
        assertEquals(tenDaysAgo, storedAfterLaunch(Harness(stored = null, firstSeenAt = tenDaysAgo)))
        assertEquals(start, storedAfterLaunch(Harness(stored = null)))
        assertEquals(tenDaysAgo, storedAfterLaunch(Harness(stored = CampaignStoredState(firstSeenAt = start, lastAppVersion = "3.3.0"), firstSeenAt = tenDaysAgo)))
        assertEquals(tenDaysAgo, storedAfterLaunch(Harness(firstSeenAt = start)))
    }

    @Test
    fun showsTheOfferAndTapRunsTheAction() = runTest {
        val h = Harness()
        h.load(caseSet("show-after-paywall"))
        h.engine.receive(paywallClosed)

        val offer = assertNotNull(h.engine.offer(trialOffer))
        assertEquals("プレミアムを2日間、無料で", offer.values.headline)
        assertEquals(listOf("campaigns_loaded", "campaign_eligible", "campaign_shown"), h.recorder.events.map { it.name })

        h.engine.tap(offer.presentation)
        assertNull(h.engine.presenting.value)
        assertEquals(1, h.trials.size)
        assertEquals("after_paywall", h.trials.single().trigger)
        val record = h.engine.history.record("trial-2days-after-feature")
        assertEquals(1, record.shownCount)
        assertEquals(mapOf("3.3.0" to 1), record.shownByAppVersion)
        assertNotNull(record.actionCompletedAt)
        assertEquals(listOf("campaigns_loaded", "campaign_eligible", "campaign_shown", "campaign_tapped", "campaign_action_completed"), h.recorder.events.map { it.name })
    }

    private fun headlineFromParam(set: JsonObject): JsonObject {
        val campaign = set.getValue("campaigns").jsonArray.single().jsonObject
        val show = campaign.getValue("show").jsonObject
        val values = JsonObject(show.getValue("values").jsonObject + ("headline" to JsonObject(mapOf("param" to JsonPrimitive("trial.headline")))))
        val changed = JsonObject(campaign + ("show" to JsonObject(show + ("values" to values))))
        return JsonObject(set + ("campaigns" to JsonArray(listOf(changed))))
    }

    @Test
    fun aParamInTheValuesIsReadFromConfigAndExposedWhenShown() = runTest {
        val params = FakeCampaignParams(mapOf("trial.headline" to CampaignValue.of("2日間、ぜんぶ使えます")))
        val h = Harness(params = params)
        h.load(caseSet("show-after-paywall", ::headlineFromParam))
        h.engine.receive(paywallClosed)

        val offer = assertNotNull(h.engine.offer(trialOffer))
        assertEquals("2日間、ぜんぶ使えます", offer.values.headline)
        assertEquals(listOf("trial.headline"), offer.presentation.params)
        assertEquals(listOf("trial.headline"), params.exposed)
        assertTrue(h.recorder.events.none { "variant" in it.params })
    }

    @Test
    fun aParamWithNoValueFallsBackToTheTextKey() = runTest {
        val params = FakeCampaignParams()
        val h = Harness(params = params)
        h.load(caseSet("show-after-paywall", ::headlineFromParam))
        h.engine.receive(paywallClosed)

        assertNull(h.engine.offer(trialOffer))
        assertTrue(params.exposed.isEmpty())
        assertEquals(CampaignValue.of("missing_locale"), h.recorder.named("campaign_skipped").single().params["reason"])
    }

    @Test
    fun aCancelledActionIsNotRecordedAsFailed() = runTest {
        val h = Harness()
        h.load(caseSet("show-after-paywall"))
        h.engine.receive(paywallClosed)
        val offer = assertNotNull(h.engine.offer(trialOffer))
        h.trialThrows = CancellationException("the screen went away")
        assertFailsWith<CancellationException> { h.engine.tap(offer.presentation) }
        assertEquals(listOf("campaigns_loaded", "campaign_eligible", "campaign_shown", "campaign_tapped"), h.recorder.events.map { it.name })
    }

    @Test
    fun aThrowingActionIsRecordedAsFailed() = runTest {
        val h = Harness()
        h.load(caseSet("show-after-paywall"))
        h.engine.receive(paywallClosed)
        val offer = assertNotNull(h.engine.offer(trialOffer))
        h.trialThrows = IllegalStateException("billing unavailable")
        h.engine.tap(offer.presentation)
        val completed = h.recorder.named("campaign_action_completed").single()
        assertEquals(CampaignValue.of("failed"), completed.params["result"])
    }

    @Test
    fun heldOutTurnsCountLikeShownOnes() = runTest {
        val h = Harness(person = "user-1")
        h.load(withHoldout("show-after-paywall", userOneHeldOut))
        h.engine.receive(paywallClosed)

        assertNull(h.engine.presenting.value)
        val eligible = h.recorder.named("campaign_eligible").single()
        assertEquals(CampaignValue.of("holdout"), eligible.params["side"])
        assertEquals(1, h.engine.history.record("trial-2days-after-feature").shownCount)
        assertTrue(h.engine.history.shownAt.isEmpty())
    }

    private val userOneHeldOut = JsonArray(listOf(JsonPrimitive(260), JsonPrimitive(460)))

    private fun withHoldout(name: String, holdout: JsonElement): String = caseSet(name) { set ->
        JsonObject(set + ("campaigns" to JsonArray(set.getValue("campaigns").jsonArray.map { campaign ->
            JsonObject(campaign.jsonObject + ("holdout" to holdout))
        })))
    }

    @Test
    fun aSideOnceDecidedStaysWhenTheHoldoutChanges() = runTest {
        val h = Harness(person = "user-1")
        h.load(withHoldout("show-after-paywall", userOneHeldOut))
        h.engine.receive(paywallClosed)
        assertEquals(mapOf("trial-2days-after-feature" to CampaignSide.HOLDOUT), h.engine.sides)
        assertEquals(mapOf("trial-2days-after-feature" to CampaignSide.HOLDOUT), h.storage.loadState()?.sides)

        h.clock.advance(25 * 3_600_000L)
        h.load(withHoldout("show-after-paywall", JsonNull))
        h.engine.receive(paywallClosed)

        assertNull(h.engine.presenting.value)
        assertEquals(listOf(CampaignValue.of("holdout"), CampaignValue.of("holdout")), h.recorder.named("campaign_eligible").map { it.params["side"] })
    }

    @Test
    fun theSideIsKeptAsTheSwiftSdkKeepsIt() {
        val state = CampaignStoredState(firstSeenAt = 0, sides = mapOf("a" to CampaignSide.HOLDOUT, "b" to CampaignSide.TREATMENT))
        val text = Json.encodeToString(CampaignStoredState.serializer(), state)
        assertTrue(""""sides":{"a":"holdout","b":"treatment"}""" in text, text)
        assertEquals(state, Json.decodeFromString(CampaignStoredState.serializer(), text))
    }

    @Test
    fun aTapAndADismissalAtOnceRecordOnlyOne() = runBlocking {
        repeat(300) { round ->
            val h = Harness()
            h.load(caseSet("show-after-paywall"))
            h.engine.receive(paywallClosed)
            val presentation = assertNotNull(h.engine.presenting.value)
            val go = CountDownLatch(1)
            val callers = listOf(
                thread { go.await(); runBlocking { h.engine.tap(presentation) } },
                thread { go.await(); runBlocking { h.engine.dismiss(presentation, CampaignDismissal.SECONDARY) } },
                thread { go.await(); runBlocking { h.engine.tap(presentation) } },
            )
            go.countDown()
            callers.forEach { it.join() }
            val closed = h.recorder.events.count { it.name == "campaign_tapped" || it.name == "campaign_dismissed" }
            assertEquals(1, closed, "round $round: ${h.recorder.events.map { it.name }}")
            assertTrue(h.trials.size <= 1, "round $round: the action ran ${h.trials.size} times")
        }
    }

    @Test
    fun waitsWhileBusyThenShows() = runTest {
        var busyUntil = start + 120_000
        lateinit var h: Harness
        h = Harness(busy = { h.clock.now() < busyUntil })
        h.load(caseSet("show-after-paywall"))
        h.engine.receive(ObservedEvent("exchange_completed"))

        assertNotNull(h.engine.presenting.value)
        assertTrue(h.clock.now() >= busyUntil)
    }

    @Test
    fun busyLongerThanTheWaitSkips() = runTest {
        val h = Harness(busy = { true })
        h.load(caseSet("show-after-paywall"))
        h.engine.receive(paywallClosed)

        assertNull(h.engine.presenting.value)
        val skipped = h.recorder.named("campaign_skipped").single()
        assertEquals(CampaignValue.of("busy"), skipped.params["reason"])
    }

    @Test
    fun aSystemPlacementRunsItsActionWithoutATap() = runTest {
        val h = Harness()
        h.load(caseSet("type-review-ask-show") { set ->
            val releases = set.getValue("releases").jsonObject
            JsonObject(set + ("releases" to JsonObject(releases + ("android" to releases.getValue("ios")))))
        })
        h.engine.receive(ObservedEvent("exchange_completed", mapOf("count" to CampaignValue.of(3))))

        assertNull(h.engine.presenting.value)
        assertEquals(1, h.reviews.size)
        assertEquals(listOf("campaigns_loaded", "campaign_eligible", "campaign_shown", "campaign_action_completed"), h.recorder.events.map { it.name })
        assertEquals(1, h.engine.history.record("review-after-third-exchange").shownByAppVersion["3.3.0"])
    }

    @Test
    fun dismissingKeepsItAwayAndTheSessionLimitHolds() = runTest {
        val h = Harness()
        h.load(caseSet("show-after-paywall"))
        h.engine.receive(paywallClosed)
        h.engine.dismiss(h.engine.presenting.value!!, CampaignDismissal.SECONDARY)
        h.clock.advance(25 * 3_600_000L)
        h.fetcher.enqueueNotModified()
        h.engine.refresh()
        h.engine.receive(paywallClosed)

        assertNull(h.engine.presenting.value)
        assertEquals(1, h.recorder.named("campaign_shown").size)
        assertEquals("\"v7\"", h.fetcher.etags.last())
    }

    @Test
    fun aBrokenCampaignIsReportedOnceAndTheRestIsUsed() = runTest {
        val h = Harness()
        val body = caseSet("rejected-unknown-placement")
        h.load(body)
        h.fetcher.enqueueSet(body, "\"v7\"")
        h.engine.refresh()

        assertEquals(1, h.recorder.named("campaign_rejected").size)
        assertEquals(listOf("aaa-offer"), h.engine.set?.campaigns?.map { it.id })
        h.engine.receive(paywallClosed)
        assertEquals("banner", h.engine.presenting.value?.placement)
    }

    private fun Harness.loads(): List<Map<String, CampaignValue>> = recorder.named("campaigns_loaded").map { it.params }

    private fun loaded(version: Int, result: String, age: Long = 0): Map<String, CampaignValue> = mapOf(
        "set_version" to CampaignValue.of(version), "result" to CampaignValue.of(result), "age_seconds" to CampaignValue.of(age),
    )

    @Test
    fun theFirstLoadOfALaunchIsRecorded() = runTest {
        val h = Harness()
        h.load(caseSet("show-after-paywall"))
        assertEquals(listOf(loaded(7, "fetched")), h.loads())

        h.recorder.events.clear()
        h.clock.advance(3_600_000L)
        h.engine("3.3.0").refresh()
        assertEquals(listOf(loaded(7, "cached", 3_600)), h.loads())
    }

    @Test
    fun aNewVersionIsRecordedAgain() = runTest {
        val h = Harness()
        h.load(caseSet("show-after-paywall"))
        h.fetcher.enqueueSet(caseSet("show-after-paywall") { JsonObject(it + ("version" to JsonPrimitive(8))) }, "\"v8\"")
        h.engine.refresh()
        assertEquals(listOf(loaded(7, "fetched"), loaded(8, "fetched")), h.loads())
    }

    @Test
    fun repeated304sOfTheSameVersionAreRecordedOnce() = runTest {
        val h = Harness()
        h.load(caseSet("show-after-paywall"))
        repeat(3) {
            h.clock.advance(600_000L)
            h.fetcher.enqueueNotModified()
            h.engine.refresh()
        }
        assertEquals(listOf(loaded(7, "fetched"), loaded(7, "not_modified")), h.loads())
    }

    @Test
    fun aLaunchWithNothingOnHandRecordsNone() = runTest {
        val h = Harness()
        h.engine.refresh()
        h.engine.refresh()
        assertEquals(listOf(loaded(0, "none")), h.loads())
    }

    @Test
    fun offlineTheSetOnHandIsUsedUntilCacheHours() = runTest {
        val h = Harness()
        h.load(caseSet("show-after-paywall"))
        h.clock.advance(73 * 3_600_000L)
        h.engine.refresh()
        h.engine.receive(paywallClosed)
        h.engine.receive(paywallClosed)

        assertNull(h.engine.presenting.value)
        assertEquals(1, h.recorder.named("campaigns_stale").size)
    }

    private fun screenChoice(campaign: String, placement: String): CampaignScreenChoice {
        val spec = RemoteScreenSpec("a", "a".repeat(64), RemoteScreenKind.PAYWALL, "A".repeat(43) + "=")
        val read = CampaignSetLoader.load(ScreenSet(listOf(spec), emptyList()).json, CampaignRegistry(emptyMap(), emptyMap(), emptyMap(), emptySet()))
        return CampaignScreenChoice(campaign, (read as CampaignSetLoader.Result.Loaded).set.screens.getValue("a"), 7, placement)
    }

    @Test
    fun aClosedRemoteScreenIsRecordedTheWayItWasClosed() = runTest {
        val h = Harness()
        h.load(caseSet("show-after-paywall"))
        val choice = screenChoice("trial-2days-after-feature", "locked_feature")
        h.engine.screenFinished(choice, RemoteScreenCloseHow.SWIPE)
        h.engine.screenFinished(choice, RemoteScreenCloseHow.PURCHASED)
        val dismissed = h.recorder.named("campaign_dismissed").single()
        assertEquals(CampaignValue.of("swipe_down"), dismissed.params["via"])
        assertEquals(CampaignValue.of("locked_feature"), dismissed.params["trigger"])
        assertEquals(CampaignValue.of("purchase"), h.recorder.named("campaign_action_completed").single().params["action"])
        assertNotNull(h.engine.history.record("trial-2days-after-feature").dismissedAt)
    }

    @Test
    fun theStateAndTheSetSurviveARelaunch() = runTest {
        val h = Harness()
        h.load(caseSet("show-after-paywall"))
        h.engine.receive(paywallClosed)
        h.engine.dismiss(h.engine.presenting.value!!, CampaignDismissal.CLOSE_BUTTON)

        val again = h.engine("3.3.0")
        again.receive(paywallClosed)
        assertNull(again.presenting.value)
        assertNotNull(again.history.record("trial-2days-after-feature").dismissedAt)
    }

    @Test
    fun anUpdateRecordsAppUpdated() = runTest {
        val h = Harness(appVersion = "3.2.0")
        h.load(caseSet("show-after-paywall"))
        h.recorder.events.clear()

        val updated = h.engine("3.3.0")
        h.fetcher.enqueueNotModified()
        updated.refresh()

        val event = h.recorder.named("app_updated").single()
        assertEquals(CampaignValue.of("3.2.0"), event.params["from_version"])
        assertEquals(CampaignValue.of("3.3.0"), event.params["to_version"])
    }

    @Test
    fun valuesTheAppCannotDecodeAreATypeMismatch() = runTest {
        @Serializable data class Wrong(val headline: Int)
        val wrong = CampaignPlacement.of("trial_offer", Wrong.serializer(), trialOffer.fields)
        val recorder = CampaignEventRecorder()
        val fetcher = FakeCampaignSetFetcher()
        val engine = CampaignEngine(
            context = CampaignContext("3.3.0", "330", "play", "ja", "JP", ZoneId.of("Asia/Tokyo")),
            person = { "user-6" },
            placements = listOf(wrong),
            facts = listOf(
                CampaignFact.device("is_premium", CampaignFactType.BOOL) { CampaignValue.of(false) },
                CampaignFact.device("has_trial_grant", CampaignFactType.BOOL) { CampaignValue.of(false) },
                CampaignFact.device("achieved_days", CampaignFactType.INT) { CampaignValue.of(5) },
                CampaignFact.server("trial_eligible", CampaignFactType.BOOL) { CampaignValue.of(true) },
            ),
            actions = listOf(CampaignAction("start_trial") { CampaignActionResult.COMPLETED }),
            storage = InMemoryCampaignStorage(),
            record = recorder.record,
            fetcher = fetcher,
            clock = FakeCampaignClock(start),
            images = FakeImagePrefetcher(),
        )
        fetcher.enqueueSet(caseSet("show-after-paywall"))
        engine.refresh()
        engine.receive(paywallClosed)

        assertNull(engine.presenting.value)
        assertEquals(CampaignValue.of("type_mismatch"), recorder.named("campaign_rejected").single().params["reason"])
    }

    @Test
    fun campaignEventsAreNotTriggers() = runTest {
        val h = Harness()
        h.load(caseSet("show-after-paywall") { set ->
            val campaigns = set.getValue("campaigns").jsonArray.map { campaign ->
                val obj = campaign.jsonObject
                val trigger = JsonObject(mapOf(
                    "id" to JsonPrimitive("after_shown"), "event" to JsonPrimitive("campaign_shown"),
                    "where" to kotlinx.serialization.json.JsonNull, "wait_seconds" to JsonPrimitive(0),
                ))
                JsonObject(obj + ("triggers" to JsonArray(listOf(trigger))))
            }
            JsonObject(set + ("campaigns" to JsonArray(campaigns)))
        })
        h.engine.receive(ObservedEvent("campaign_shown"))
        assertEquals(listOf("campaigns_loaded"), h.recorder.events.map { it.name })
    }

    private val bookAdded = ObservedEvent("book_added")

    private fun surveySet(values: String = """{"question":{"ja":"今は Premium にしない理由は？"},"choice_1":{"ja":"値段"},"choice_2":{"ja":"まだ分からない"},"choice_3":{"ja":"ほか"},"free_text":true}""", trigger: String = "book_added"): String {
        val survey = Json.parseToJsonElement("""
            {"schema_version":1,"id":"survey-why-not-premium","type":"survey","status":"active","title":"理由を聞く","purpose":"理由",
             "priority":40,"platforms":["ios","android"],"app_version":{"ios":{"min":"3.3.0","exclude":[]},"android":{"min":"3.3.0","exclude":[]}},
             "starts_at":null,"ends_at":null,
             "triggers":[{"id":"after","event":"$trigger","where":null,"wait_seconds":0}],
             "audience":null,
             "limits":{"max_shown":1,"min_hours_between":0,"after_dismiss_days":30,"after_action_days":null,"not_after_in_launch":[{"event":"paywall_closed","where":null}]},
             "layer":"survey-why-not-premium","holdout":null,
             "show":{"placement":"survey","values":$values},
             "on_tap":{"action":"submit_answer","args":{}},
             "goals":[{"event":"survey_answered","where":null,"within_hours":1}]}
        """).jsonObject
        return caseSet("show-after-paywall") { JsonObject(it + ("campaigns" to JsonArray(listOf(survey)))) }
    }

    @Test
    fun surveyIsASheetAndAnAnswerIsRecordedOnce() = runTest {
        val h = Harness()
        h.load(surveySet())
        h.engine.receive(bookAdded)

        val offer = assertNotNull(h.engine.offer(CampaignSurvey.placement))
        assertEquals("今は Premium にしない理由は？", offer.values.question)
        assertEquals(listOf("choice_1", "choice_2", "choice_3"), offer.values.choices.map { it.id })
        assertTrue(offer.values.asksForText)

        h.engine.answer(offer.presentation, "choice_5")
        h.engine.answer(offer.presentation, "7")
        assertNotNull(h.engine.presenting.value)
        assertTrue(h.recorder.named("survey_answered").isEmpty())

        h.engine.answer(offer.presentation, "choice_2")
        assertNull(h.engine.presenting.value)
        val answered = h.recorder.named("survey_answered").single()
        assertEquals(CampaignValue.of("choice_2"), answered.params["choice"])
        assertEquals(CampaignValue.of("survey-why-not-premium"), answered.params["campaign"])
        val done = h.recorder.named("campaign_action_completed").single()
        assertEquals(CampaignValue.of("submit_answer"), done.params["action"])
        assertEquals(CampaignValue.of("completed"), done.params["result"])

        h.engine.answer(offer.presentation, "choice_1")
        assertEquals(1, h.recorder.named("survey_answered").size)
    }

    @Test
    fun surveyScaleAnswersAreNumbersUpToTheScale() = runTest {
        val h = Harness()
        h.load(surveySet("""{"question":{"ja":"友達に勧めますか？"},"choice_1":{"ja":"勧めない"},"choice_2":{"ja":"勧める"},"scale":10}"""))
        h.engine.receive(bookAdded)
        val offer = assertNotNull(h.engine.offer(CampaignSurvey.placement))
        assertEquals(11, offer.values.choices.size)
        assertEquals("勧めない", offer.values.choices.first().label)
        assertEquals("勧める", offer.values.choices.last().label)
        h.engine.answer(offer.presentation, "11")
        h.engine.answer(offer.presentation, "choice_1")
        assertTrue(h.recorder.named("survey_answered").isEmpty())
        h.engine.answer(offer.presentation, "10")
        assertEquals(CampaignValue.of("10"), h.recorder.named("survey_answered").single().params["choice"])
    }

    @Test
    fun noSurveyInTheLaunchThePaywallWasClosed() = runTest {
        val h = Harness()
        h.load(surveySet())
        h.engine.receive(paywallClosed)
        h.engine.receive(bookAdded)
        assertNull(h.engine.presenting.value)
        assertTrue(h.recorder.named("campaign_eligible").isEmpty())

        val next = h.engine("3.3.0")
        h.fetcher.enqueueSet(surveySet(), "\"v7\"")
        next.refresh()
        next.receive(bookAdded)
        assertNotNull(next.offer(CampaignSurvey.placement))
    }

    @Test
    fun surveyAnswersNeverTrigger() = runTest {
        val h = Harness()
        h.load(surveySet(trigger = "survey_answered"))
        h.engine.receive(ObservedEvent("survey_answered", mapOf("choice" to CampaignValue.of("choice_1"))))
        assertNull(h.engine.presenting.value)
        assertTrue(h.recorder.named("campaign_eligible").isEmpty())
    }

    @Test
    fun aPresentationRecordsItsStepsAndLeavesOutWhatWasNotMeasured() = runTest {
        val h = Harness()
        h.engine.screenPresented(screenChoice("paywall-a", "locked"), CampaignScreenPresented(
            "a", CampaignScreenPresented.Render.FALLBACK, CampaignScreenPresented.Miss.KEY_MISMATCH, registerMs = 30, decideMs = 45,
        ))
        assertEquals(
            mapOf(
                "campaign" to CampaignValue.of("paywall-a"), "set_version" to CampaignValue.of(7), "trigger" to CampaignValue.of("locked"),
                "placement" to CampaignValue.of("locked"), "screen" to CampaignValue.of("a"), "render" to CampaignValue.of("fallback"),
                "miss" to CampaignValue.of("key_mismatch"), "register_ms" to CampaignValue.of(30L), "decide_ms" to CampaignValue.of(45L),
            ),
            h.recorder.named("campaign_presented").single().params,
        )
    }

    @Test
    fun aFallbackSaysWhyAndOnlyAFallbackDoes() = runTest {
        val h = Harness()
        h.engine.screenPresented(screenChoice("paywall-a", "locked"), CampaignScreenPresented(
            "a", CampaignScreenPresented.Render.FALLBACK, CampaignScreenPresented.Miss.NOT_PREPARED, registerMs = 30, decideMs = 45,
            presentMs = 60, fallbackReason = CampaignScreenPresented.FallbackReason.NOT_READY,
        ))
        h.engine.screenPresented(screenChoice("paywall-a", "locked"), CampaignScreenPresented(
            "a", CampaignScreenPresented.Render.OPENED, CampaignScreenPresented.Miss.NONE, registerMs = 30, decideMs = 45,
            fallbackReason = CampaignScreenPresented.FallbackReason.FAILED,
        ))
        val (fellBack, opened) = h.recorder.named("campaign_presented")
        assertEquals(CampaignValue.of("not_ready"), fellBack.params["fallback_reason"])
        assertNull(opened.params["fallback_reason"])
    }
}
