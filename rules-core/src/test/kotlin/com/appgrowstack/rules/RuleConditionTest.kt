package com.appgrowstack.rules

import com.appgrowstack.rules.RuleRejection.Reason
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RuleConditionTest {
    private val facts = RuleGrammar.facts(allowsCounts = true) { it != "unheard" }

    private fun parse(text: String, grammar: RuleGrammar = facts) = RuleCondition.parse(Json.parseToJsonElement(text), grammar)

    private fun rejection(text: String, grammar: RuleGrammar = facts) = assertFailsWith<RuleRejection>(text) { parse(text, grammar) }.reason

    @Test
    fun aSegmentTakesOnlyNotTrue() {
        assertEquals(RuleCondition.Segment("paid"), parse("""{"segment":"paid"}"""))
        assertEquals(RuleCondition.Segment("paid", not = true), parse("""{"segment":"paid","not":true}"""))
        for (broken in listOf("""{"segment":"paid","not":false}""", """{"segment":"paid","not":null}""", """{"segment":"paid","not":"true"}""", """{"segment":"1paid"}""", """{"segment":3}""", """{"segment":"paid","eq":1}""")) {
            assertEquals(Reason.INVALID, rejection(broken), broken)
        }
        assertEquals(Reason.INVALID, rejection("""{"segment":"paid"}""", RuleGrammar.PROPS))
    }

    @Test
    fun saysWhyALeafIsRejected() {
        assertEquals(Reason.UNKNOWN_FACT, rejection("""{"fact":"unheard","eq":1}"""))
        assertEquals(Reason.UNKNOWN_OPERATOR, rejection("""{"fact":"lang","like":"ja"}"""))
        for (broken in listOf(
            "{}", "3", """{"fact":"lang"}""", """{"fact":"lang","eq":null}""", """{"fact":"lang","eq":[1]}""", """{"fact":"lang","in":[]}""",
            """{"fact":"lang","in":[1,"a"]}""", """{"fact":"days","gte":"3"}""", """{"fact":"days","exists":1}""", """{"all":[]}""", """{"prop":"lang","eq":"ja"}""",
        )) assertEquals(Reason.INVALID, rejection(broken), broken)
    }

    @Test
    fun nestsThreeDeep() {
        val leaf = """{"fact":"lang","eq":"ja"}"""
        fun nested(depth: Int): String = if (depth == 0) leaf else """{"all":[${nested(depth - 1)}]}"""
        parse(nested(3))
        assertEquals(Reason.INVALID, rejection(nested(4)))
    }

    @Test
    fun countsAreReadOnlyWhereTheyAreAllowed() {
        val text = """{"event_count":{"event":"task_done","where":{"prop":"kind","eq":"habit"},"within_days":7},"gte":3}"""
        val count = parse("""{"any":[$text]}""").counts.single()
        assertEquals(RuleCount.Measure.EVENT_COUNT to 7, count.measure to count.withinDays)
        assertEquals("task_done", count.key.event)
        assertEquals(Reason.INVALID, rejection(text, RuleGrammar.facts(allowsCounts = false)))
        assertEquals(Reason.INVALID, rejection("""{"event_count":{"event":"a","within_days":91},"gte":3}"""))
        assertEquals(Reason.INVALID, rejection("""{"event_count":{"event":"a"},"exists":true}"""))
        assertEquals(Reason.INVALID, rejection("""{"days_since_event":{"event":"a","within_days":3},"gte":3}"""))
        assertEquals(Reason.INVALID, rejection("""{"event_count":{"event":"a"},"gte":-1}"""))
        assertEquals(Reason.UNKNOWN_OPERATOR, rejection("""{"event_count":{"event":"a"},"like":3}"""))
    }

    @Test
    fun comparesByKind() {
        fun matches(operator: String, value: JsonPrimitive?) = (parse("""{"fact":"f",$operator}""") as RuleCondition.Leaf).operator.matches(value)
        assertEquals(true, matches(""""eq":3""", JsonPrimitive(3.0)))
        assertEquals(false, matches(""""eq":9007199254740993""", JsonPrimitive(9007199254740992)))
        assertNull(matches(""""eq":3""", JsonPrimitive("3")))
        assertNull(matches(""""ne":true""", JsonPrimitive("true")))
        assertEquals(true, matches(""""not_in":[1,2]""", JsonPrimitive(3)))
        assertNull(matches(""""in":["a"]""", JsonPrimitive(1)))
        assertNull(matches(""""gte":1""", JsonPrimitive("2")))
        assertEquals(false, matches(""""ne":1""", null))
        assertEquals(true, matches(""""exists":false""", null))
        assertEquals(true, matches(""""exists":false""", Json.parseToJsonElement("null").jsonPrimitive))
    }

    @Test
    fun holdsOverFactsPropsAndSegments() {
        val rule = parse("""{"all":[{"fact":"lang","eq":"ja"},{"any":[{"segment":"paid"},{"fact":"days","gte":3}]}]}""")
        val given = mapOf("lang" to JsonPrimitive("ja"), "days" to JsonPrimitive(1))
        assertFalse(rule.holds(facts = given::get))
        assertTrue(rule.holds(facts = given::get, segments = setOf("paid")))
        assertTrue(rule.holds(facts = (given + ("days" to JsonPrimitive(3)))::get))
        assertTrue(parse("""{"prop":"result","ne":"bought"}""", RuleGrammar.PROPS).holds(props = { JsonPrimitive("closed") }))
    }
}
