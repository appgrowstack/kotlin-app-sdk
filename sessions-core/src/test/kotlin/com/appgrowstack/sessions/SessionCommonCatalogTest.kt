package com.appgrowstack.sessions

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SessionCommonCatalogTest {
    private val catalogFile = File(System.getProperty("user.dir")).resolve("../../swift/Schema/common/common.yaml")

    @Test
    fun everyCommonCatalogEventKeepsItsProps() {
        assertTrue(catalogFile.exists(), catalogFile.path)
        val prefix = "  - name: "
        val names = catalogFile.readLines().filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet()
        assertEquals(names, SessionRules.COMMON_CATALOG)
    }
}
