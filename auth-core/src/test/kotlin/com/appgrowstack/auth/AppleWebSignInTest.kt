package com.appgrowstack.auth

import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppleWebSignInTest {
    private val returnUrl = "https://example.com/auth/apple"

    private class MapFile : SessionFile {
        val values = mutableMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun keys(): Set<String> = values.keys.toSet()
        override fun write(key: String, value: String) {
            values[key] = value
        }
        override fun remove(keys: Collection<String>) {
            values.keys.removeAll(keys.toSet())
        }
    }

    @Test
    fun `codeChallenge は base64url(SHA-256(codeVerifier)) のパディングなし（値は Python の hashlib で求めた）`() {
        assertEquals(
            "ngF5GsXcbwljx6u133FFr3Xht9xooA_DuaX_3QwODtc",
            AppleWebSignIn.codeChallenge("dBjftJeZ4CVP-mJ92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun `codeVerifier は 32 バイトの乱数の base64url で、毎回違う`() {
        val verifiers = (1..50).map { AppleWebSignIn.newCodeVerifier(SecureRandom()) }
        assertTrue(verifiers.all { Regex("^[A-Za-z0-9_-]{43}$").matches(it) })
        assertEquals(verifiers.size, verifiers.toSet().size)
    }

    @Test
    fun `start の URL は installId を符号化して platform=android と codeChallenge を付ける`() {
        val verifier = "dBjftJeZ4CVP-mJ92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals(
            "https://api.example.com/v1/auth/apple/web/start?installId=a+b%2Fc&platform=android&codeChallenge=ngF5GsXcbwljx6u133FFr3Xht9xooA_DuaX_3QwODtc",
            AppleWebSignIn.startUrl("https://api.example.com/", "a b/c", verifier),
        )
    }

    @Test
    fun `start の URL は https だけ（端末の中の確かめの loopback は除く）`() {
        assertFailsWith<IllegalArgumentException> { AppleWebSignIn.startUrl("http://api.example.com", "i", "v") }
        assertFailsWith<IllegalArgumentException> { AppleWebSignIn.startUrl("api.example.com", "i", "v") }
        assertTrue(AppleWebSignIn.startUrl("http://10.0.2.2:8787", "i", "v").startsWith("http://10.0.2.2:8787/v1/auth/apple/web/start?"))
    }

    @Test
    fun `戻ってきた URL の code と error を読み、code には codeVerifier を付ける`() {
        assertEquals(
            AppleWebReturn.Code(AppleWebCode("x/y", "v")),
            AppleWebSignIn.parseReturn("https://example.com/auth/apple?code=x%2Fy", returnUrl, "v"),
        )
        assertEquals(
            AppleWebReturn.Code(AppleWebCode("c", "v")),
            AppleWebSignIn.parseReturn("https://EXAMPLE.com/auth/apple?code=c", returnUrl, "v"),
        )
        assertEquals(
            AppleWebReturn.Failed(AppleWebFailure.UserCancelled),
            AppleWebSignIn.parseReturn("https://example.com/auth/apple?error=user_cancelled_authorize", returnUrl, "v"),
        )
        assertEquals(
            AppleWebReturn.Failed(AppleWebFailure.Unknown),
            AppleWebSignIn.parseReturn("https://example.com/auth/apple?error=something_new", returnUrl, "v"),
        )
        assertEquals("AppleWebCode", AppleWebCode("c", "v").toString())
    }

    @Test
    fun `returnUrl と scheme・ホスト・ポート・パスが違う URL は code があっても読まない`() {
        listOf(
            "http://example.com/auth/apple?code=c",
            "myapp://example.com/auth/apple?code=c",
            "https://evil.example/auth/apple?code=c",
            "https://example.com.evil.example/auth/apple?code=c",
            "https://example.com:8443/auth/apple?code=c",
            "https://example.com/app?code=c",
            "https://example.com/auth/apple/extra?code=c",
            "https://user@example.com/auth/apple?code=c",
        ).forEach { assertNull(AppleWebSignIn.parseReturn(it, returnUrl, "v"), it) }
    }

    @Test
    fun `code も error も無い URL は null`() {
        assertNull(AppleWebSignIn.parseReturn("https://example.com/auth/apple", returnUrl, "v"))
        assertNull(AppleWebSignIn.parseReturn("https://example.com/auth/apple?other=1", returnUrl, "v"))
        assertNull(AppleWebSignIn.parseReturn("https://example.com/auth/apple?code=", returnUrl, "v"))
        assertNull(AppleWebSignIn.parseReturn("not a url %%", returnUrl, "v"))
    }

    private var clock = 1_000_000L
    private val file = MapFile()
    private fun pending() = PendingAppleWebSignIn(file, "https://api.example.com", returnUrl, now = { clock })

    @Test
    fun `start で作った codeVerifier を保存し、プロセスが替わっても戻りで取り出して消す`() {
        val url = pending().start("install-1")
        val challenge = url.substringAfter("codeChallenge=")
        val returned = assertIs<AppleWebReturn.Code>(pending().receive("https://example.com/auth/apple?code=c-1"))
        assertEquals("c-1", returned.credential.code)
        assertEquals(challenge, AppleWebSignIn.codeChallenge(returned.credential.codeVerifier))
        assertTrue(file.values.isEmpty())
        assertNull(pending().receive("https://example.com/auth/apple?code=c-1"))
    }

    @Test
    fun `自分で開いていないのに届いた戻り（他人のコードを App Links で渡された）は捨てる`() {
        assertNull(pending().receive("https://example.com/auth/apple?code=attacker"))
    }

    @Test
    fun `戻りでない URL では codeVerifier を消さない`() {
        pending().start("install-1")
        assertNull(pending().receive("https://example.com/app?code=c"))
        assertIs<AppleWebReturn.Code>(pending().receive("https://example.com/auth/apple?code=c"))
    }

    @Test
    fun `10分を過ぎた戻りは捨てる`() {
        pending().start("install-1")
        clock += PendingAppleWebSignIn.MAX_AGE_MS + 1
        assertNull(pending().receive("https://example.com/auth/apple?code=c"))
        assertTrue(file.values.isEmpty())
    }

    @Test
    fun `続けて start したら後の codeVerifier だけを持つ`() {
        val first = pending().start("install-1").substringAfter("codeChallenge=")
        val second = pending().start("install-1").substringAfter("codeChallenge=")
        assertNotEquals(first, second)
        val returned = assertIs<AppleWebReturn.Code>(pending().receive("https://example.com/auth/apple?code=c"))
        assertEquals(second, AppleWebSignIn.codeChallenge(returned.credential.codeVerifier))
    }

    @Test
    fun `error の戻りも codeVerifier を消す`() {
        pending().start("install-1")
        assertEquals(
            AppleWebReturn.Failed(AppleWebFailure.UserCancelled),
            pending().receive("https://example.com/auth/apple?error=user_cancelled_authorize"),
        )
        assertTrue(file.values.isEmpty())
    }
}
