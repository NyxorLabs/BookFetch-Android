package ru.nyxor.bookfetch.provider.litres

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.KeyGenerator

class FoundationSessionCipherTest {
    private fun key() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun session(cookies: List<Cookie> = emptyList()) =
        FoundationSession("999", "fixture-sid", "fixture-super", 42, cookies)

    @Test fun roundTripPreservesScopeAndAttributes() {
        val key = key()
        val a = Cookie.Builder().name("supersid").value("fixture").hostOnlyDomain("www.litres.ru")
            .secure().httpOnly().path("/").build()
        val b = Cookie.Builder().name("context").value("fixture").domain("litres.ru")
            .secure().path("/foundation").expiresAt(System.currentTimeMillis() + 600000).build()
        val input = session(listOf(a, b))
        val encrypted = FoundationSessionCipher.encrypt(input, key)
        val output = FoundationSessionCipher.decrypt(encrypted, key)
        assertEquals(input.sid, output.sid)
        assertEquals(input.supersid, output.supersid)
        assertEquals(input.appId, output.appId)
        assertEquals(input.accountId, output.accountId)
        assertEquals(input.cookies, output.cookies)
        assertFalse(output.cookies[0].matches("https://api.litres.ru/".toHttpUrl()))
        assertTrue(output.cookies[1].matches("https://api.litres.ru/foundation/api/users/me".toHttpUrl()))
        assertFalse(output.cookies[1].matches("http://api.litres.ru/foundation/api/users/me".toHttpUrl()))
        assertFalse(encrypted.contentEquals(FoundationSessionCipher.encrypt(input, key)))
        assertFalse(encrypted.toString(Charsets.ISO_8859_1).contains(input.sid))
    }

    @Test fun expiredCookiesAreNotPersisted() {
        val key = key()
        val expired = Cookie.Builder().name("expired").value("fixture")
            .hostOnlyDomain("www.litres.ru").expiresAt(1).build()
        val restored = FoundationSessionCipher.decrypt(
            FoundationSessionCipher.encrypt(session(listOf(expired)), key), key)
        assertTrue(restored.cookies.isEmpty())
    }

    @Test fun tamperingWrongKeyAndLegacyEnvelopeFailClosed() {
        val key = key()
        val encrypted = FoundationSessionCipher.encrypt(session(), key)
        assertThrows(Exception::class.java) { FoundationSessionCipher.decrypt(encrypted, key()) }
        val legacy = LitresSessionCipher.encrypt(LitresSession("fixture"), key)
        assertThrows(Exception::class.java) { FoundationSessionCipher.decrypt(legacy, key) }
        for (i in encrypted.indices) {
            val changed = encrypted.copyOf()
            changed[i] = (changed[i].toInt() xor 1).toByte()
            assertThrows(Exception::class.java) { FoundationSessionCipher.decrypt(changed, key) }
        }
        assertThrows(Exception::class.java) { FoundationSessionCipher.decrypt(encrypted.copyOf(10), key) }
    }

    @Test fun rejectsInvalidScopeAndOversizedState() {
        val key = key()
        val foreign = Cookie.Builder().name("fixture").value("fixture").domain("example.org").build()
        assertThrows(IllegalArgumentException::class.java) {
            FoundationSessionCipher.encrypt(session(listOf(foreign)), key)
        }
        val cookie = Cookie.Builder().name("fixture").value("x").domain("litres.ru").build()
        assertThrows(IllegalArgumentException::class.java) {
            FoundationSessionCipher.encrypt(session(List(129) { cookie }), key)
        }
        assertThrows(IllegalArgumentException::class.java) {
            FoundationSessionCipher.encrypt(FoundationSession("999", "bad\nsid", "super", 42, emptyList()), key)
        }
    }
}
