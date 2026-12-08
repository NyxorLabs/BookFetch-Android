package ru.nyxor.bookfetch.provider.litres

import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.*
import org.junit.Test

class LitresSessionCipherTest {
    private fun key(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test fun roundTripAndRandomizedEncryption() {
        val key = key()
        val session = LitresSession("synthetic-session-012345")
        val first = LitresSessionCipher.encrypt(session, key)
        val second = LitresSessionCipher.encrypt(session, key)
        assertFalse(first.contentEquals(second))
        assertEquals(session.sid, LitresSessionCipher.decrypt(first, key).sid)
        assertEquals(session.sid, LitresSessionCipher.decrypt(second, key).sid)
        assertFalse(first.toString(Charsets.ISO_8859_1).contains(session.sid))
    }

    @Test fun wrongKeyAndTamperingFailClosed() {
        val key = key()
        val envelope = LitresSessionCipher.encrypt(LitresSession("synthetic"), key)
        assertThrows(Exception::class.java) { LitresSessionCipher.decrypt(envelope, key()) }
        for (index in envelope.indices) {
            val changed = envelope.copyOf()
            changed[index] = (changed[index].toInt() xor 1).toByte()
            assertThrows(Exception::class.java) { LitresSessionCipher.decrypt(changed, key) }
        }
    }

    @Test fun invalidEnvelopeAndBlankSessionRejected() {
        val key = key()
        val envelope = LitresSessionCipher.encrypt(LitresSession("synthetic"), key)
        for (n in 0 until envelope.size) {
            assertThrows(Exception::class.java) {
                LitresSessionCipher.decrypt(envelope.copyOf(n), key)
            }
        }
        assertThrows(Exception::class.java) {
            LitresSessionCipher.decrypt(ByteArray(LitresSessionCipher.MAX_ENVELOPE_BYTES + 1), key)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LitresSessionCipher.encrypt(LitresSession(" "), key)
        }
    }

    @Test fun nonAsciiOpaqueSessionRoundTrips() {
        val key = key()
        val session = LitresSession("synthetic-тест-🔑")
        assertEquals(session.sid,
            LitresSessionCipher.decrypt(LitresSessionCipher.encrypt(session, key), key).sid)
    }
}
