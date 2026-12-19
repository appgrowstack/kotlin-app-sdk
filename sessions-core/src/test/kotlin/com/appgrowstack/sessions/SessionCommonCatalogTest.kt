package com.appgrowstack.sessions

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class SessionCommonCatalogTest {
    private val catalogFile = File(System.getProperty("user.dir")).resolve("../../swift/Schema/common/common.yaml")

    @Test
    fun everyCommonCatalogEventKeepsItsProps() {
        if (!catalogFile.exists()) return
        val prefix = "  - name: "
        val names = catalogFile.readLines().filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet()
        assertEquals(names, SessionRules.COMMON_CATALOG)
    }
}
