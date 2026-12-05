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
    fun noPersonWhenTheServerSendsNone() {
        val json = """{"user":{"id":"u1","linkedProviders":[],"createdAt":1},"accessToken":"a","accessTokenExpiresAt":2,"refreshToken":"d.s"}"""
        assertNull(AuthJson.decodeFromString(Session.serializer(), json).person)
    }
}
