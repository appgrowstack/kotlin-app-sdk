package com.appgrowstack.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SessionPersonTest {
    @Test
    fun readsTheAppGrowStackPersonTheServerAttached() {
        val json = """{"user":{"id":"u1","linkedProviders":["anonymous"],"createdAt":1},"accessToken":"a","accessTokenExpiresAt":2,"refreshToken":"d.s","appgrowstack":{"person_id":"uid:u1","merged":false}}"""
        val session = AuthJson.decodeFromString(Session.serializer(), json)
        assertEquals(SessionPerson("uid:u1", merged = false), session.person)
        assertEquals(session, AuthJson.decodeFromString(Session.serializer(), AuthJson.encodeToString(Session.serializer(), session)))
    }

    @Test
    fun readsThePersonThatWasMergedIntoThisOne() {
        fun read(mergedFrom: String) = AuthJson.decodeFromString(
            Session.serializer(),
            """{"user":{"id":"u1","createdAt":1},"accessToken":"a","accessTokenExpiresAt":2,"refreshToken":"d.s","appgrowstack":{"person_id":"uid:u1","merged":true,"merged_from":$mergedFrom}}""",
        ).person
        assertEquals(SessionPerson("uid:u1", merged = true, mergedFrom = "uid:u0"), read("\"uid:u0\""))
        assertEquals(SessionPerson("uid:u1", merged = true), read("null"))
    }

    @Test
    fun noPersonWhenTheServerSendsNone() {
        val json = """{"user":{"id":"u1","linkedProviders":[],"createdAt":1},"accessToken":"a","accessTokenExpiresAt":2,"refreshToken":"d.s"}"""
        assertNull(AuthJson.decodeFromString(Session.serializer(), json).person)
    }
}
