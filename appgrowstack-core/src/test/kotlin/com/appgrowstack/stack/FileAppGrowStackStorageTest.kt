package com.appgrowstack.stack

import com.appgrowstack.environment.AppEnvironment

import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class FileAppGrowStackStorageTest {
    private val directory: File = Files.createTempDirectory("stack").toFile()

    @Test
    fun valuesSurviveANewInstance() {
        val first = FileAppGrowStackStorage(directory)
        first.firstSeenAt = Instant.ofEpochMilli(1_800_000_000_123)
        first.deviceId = "device"
        first.segments = """{"segments":["a"]}"""
        first.personId = "uid:abc"
        first.segmentsFetchedAt = Instant.ofEpochMilli(1_800_000_100_000)

        val second = FileAppGrowStackStorage(directory)
        assertEquals(Instant.ofEpochMilli(1_800_000_000_123), second.firstSeenAt)
        assertEquals("device", second.deviceId)
        assertEquals("""{"segments":["a"]}""", second.segments)
        assertEquals("uid:abc", second.personId)
        assertEquals(Instant.ofEpochMilli(1_800_000_100_000), second.segmentsFetchedAt)
    }

    @Test
    fun clearingAValueRemovesItAndLeavesNoTemporaryFile() {
        val storage = FileAppGrowStackStorage(directory)
        storage.personId = "uid:abc"
        storage.personId = null
        assertNull(FileAppGrowStackStorage(directory).personId)
        assertFalse(File(storage.file.parentFile, "state.json.tmp").exists())
    }

    @Test
    fun aBrokenFileStartsEmpty() {
        val storage = FileAppGrowStackStorage(directory)
        storage.file.parentFile.mkdirs()
        storage.file.writeText("{not json")
        assertNull(FileAppGrowStackStorage(directory).deviceId)
    }

    @Test
    fun theStackKeepsItsDeviceAndFirstSeenAcrossLaunches() {
        val app = AppGrowStackApp(version = "1.0.0", build = "1", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja")
        val first = AppGrowStack("pk_x", installId = "A1", app = app, storage = FileAppGrowStackStorage(directory))
        val second = AppGrowStack("pk_x", installId = "A1", app = app, storage = FileAppGrowStackStorage(directory))
        assertEquals(first.deviceHash, second.deviceHash)
        assertEquals(first.firstSeenAt, second.firstSeenAt)
    }
}
