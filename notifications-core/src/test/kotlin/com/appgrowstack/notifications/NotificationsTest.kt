package com.appgrowstack.notifications

import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class NotificationsTest {
    private class FakePermission(var current: NotificationAuthorization = NotificationAuthorization.NOT_DETERMINED, var answer: NotificationAuthorization = NotificationAuthorization.AUTHORIZED) : NotificationPermission {
        var asked = 0
        override suspend fun authorization(): NotificationAuthorization = current
        override suspend fun request(): NotificationAuthorization {
            asked += 1
            current = answer
            return current
        }
    }

    private val context = DeviceContext("Asia/Tokyo", "ja-JP", "3.3.0")
    private val sent = mutableListOf<DeviceRegistration>()
    private val unregistered = mutableListOf<String>()
    private val failures = mutableListOf<RegistrationFailure>()

    private fun registration(
        store: RegistrationStore,
        permission: NotificationPermission,
        token: suspend () -> String? = { "fcm-1" },
        send: suspend (DeviceRegistration) -> Unit = { sent += it },
    ) = NotificationRegistration(store, { context }, permission, token, send, { unregistered += it }, { failures += it })

    @Test
    fun askingRegistersTheDeviceOnceForTheAccount() = runTest {
        val permission = FakePermission()
        val store = InMemoryRegistrationStore()
        val notifications = registration(store, permission)
        notifications.signIn("uid:1")
        assertEquals(listOf(DeviceRegistration(null, "Asia/Tokyo", "ja-JP", "3.3.0", NotificationAuthorization.NOT_DETERMINED)), sent)
        assertEquals(NotificationAuthorization.AUTHORIZED, notifications.requestAuthorization())
        notifications.refresh()
        assertEquals(2, sent.size)
        assertEquals(DeviceRegistration("fcm-1", "Asia/Tokyo", "ja-JP", "3.3.0", NotificationAuthorization.AUTHORIZED), sent.last())
        assertEquals("fcm-1", store.token)
    }

    @Test
    fun nothingIsSentWithoutAnAccount() = runTest {
        registration(InMemoryRegistrationStore(), FakePermission(NotificationAuthorization.AUTHORIZED)).refresh()
        assertEquals(emptyList(), sent)
    }

    @Test
    fun aNewTokenIsSentAndSignOutUnregistersIt() = runTest {
        val store = InMemoryRegistrationStore(account = "uid:1")
        val notifications = registration(store, FakePermission(NotificationAuthorization.AUTHORIZED))
        notifications.refresh()
        notifications.didReceiveToken("fcm-2")
        assertEquals(listOf("fcm-1", "fcm-2"), sent.map { it.token })
        notifications.signOut()
        assertEquals(listOf("fcm-2"), unregistered)
        assertNull(store.tokenToUnregister)
        assertNull(store.registered)
    }

    @Test
    fun aFailedSendIsTriedAgainNextTime() = runTest {
        var fail = true
        val store = InMemoryRegistrationStore(account = "uid:1")
        val notifications = registration(store, FakePermission(NotificationAuthorization.AUTHORIZED), send = { if (fail) error("offline") else sent += it })
        notifications.refresh()
        assertIs<RegistrationFailure.Send>(failures.single())
        assertNull(store.registered)
        fail = false
        notifications.refresh()
        assertEquals(1, sent.size)
    }

    @Test
    fun aTokenFailureKeepsTheStoredToken() = runTest {
        val store = InMemoryRegistrationStore(account = "uid:1", token = "old")
        registration(store, FakePermission(NotificationAuthorization.AUTHORIZED), token = { error("no play services") }).refresh()
        assertIs<RegistrationFailure.Token>(failures.single())
        assertEquals("old", sent.single().token)
    }

    @Test
    fun theFileStoreKeepsTheRegistration() {
        val directory: File = Files.createTempDirectory("notify").toFile()
        val device = RegisteredDevice("uid:1", DeviceRegistration("t", "UTC", "en", "1.0.0", NotificationAuthorization.DENIED))
        FileRegistrationStore(directory).apply {
            token = "t"
            account = "uid:1"
            registered = device
            tokenToUnregister = "old"
        }
        val again = FileRegistrationStore(directory)
        assertEquals("t", again.token)
        assertEquals("uid:1", again.account)
        assertEquals(device, again.registered)
        assertEquals("old", again.tokenToUnregister)
        again.tokenToUnregister = null
        assertNull(FileRegistrationStore(directory).tokenToUnregister)
    }

    @Test
    fun opensThatFailAreKeptAndRetried() = runTest {
        var online = false
        val reported = mutableListOf<String>()
        val directory = Files.createTempDirectory("opens").toFile()
        val opens = NotificationOpens({ if (online) reported += it else error("offline") }, FilePendingOpenStore(directory), limit = 2)
        opens.opened(NotificationOpen.of(mapOf("send_id" to "s1", "route" to "home")))
        opens.opened(NotificationOpen("s2", null))
        opens.opened(NotificationOpen("s3", null))
        opens.opened(NotificationOpen(null, "home"))
        assertEquals(listOf("s2", "s3"), FilePendingOpenStore(directory).load())
        online = true
        opens.opened(NotificationOpen("s4", null))
        assertEquals(listOf("s4", "s2", "s3"), reported)
        assertEquals(emptyList(), opens.pendingSendIds)
    }

    @Test
    fun localNotificationsRoundTrip() {
        val all = listOf(LocalNotification("r1", 1_800_000_000_000, "Title", "Body", "habit/1", mapOf("kind" to "reminder")), LocalNotification("r2", 1, "", "b"))
        assertEquals(all, NotificationCodec.decode(NotificationCodec.encode(all)))
        assertEquals(emptyList(), NotificationCodec.decode("{broken"))
    }

    @Test
    fun registrationJsonSaysAndroidForTheServer() {
        val registration = DeviceRegistration("fcm:token", "Asia/Tokyo", "ja-JP", "3.3.4", NotificationAuthorization.AUTHORIZED)
        val json = NotificationCodec.json(registration)
        assertEquals(
            """{"token":"fcm:token","platform":"android","tz":"Asia/Tokyo","locale":"ja-JP","appVersion":"3.3.4","authorization":"authorized"}""",
            json.toString(),
        )
        assertEquals(registration, NotificationCodec.registration(json))
    }
}
