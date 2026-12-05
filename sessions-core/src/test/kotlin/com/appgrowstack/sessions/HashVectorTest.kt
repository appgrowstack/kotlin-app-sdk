package com.appgrowstack.sessions

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HashVectorTest {
    @Test
    fun hash32MatchesTheSharedVectors() {
        val text = File(requireNotNull(javaClass.getResource("/cases/experiment/hash32.json")).toURI()).readText()
        val vectors = Regex(""""input":\s*"([^"]*)",\s*"hash32":\s*(\d+)""").findAll(text).toList()
        assertTrue(vectors.isNotEmpty())
        assertEquals(Regex("\"input\"").findAll(text).count(), vectors.size)
        for (match in vectors) {
            val input = match.groupValues[1]
            assertEquals(match.groupValues[2].toLong(), SessionRules.hash32(input), input)
        }
    }
}
