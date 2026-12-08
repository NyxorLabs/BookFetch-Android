package ru.nyxor.bookfetch.provider.litres

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Versioned, authenticated session envelope. No credentials other than the SID are stored. */
internal object LitresSessionCipher {
    private const val VERSION: Byte = 1
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val MAX_SID_BYTES = 16 * 1024
    const val MAX_ENVELOPE_BYTES = 1 + IV_BYTES + MAX_SID_BYTES + TAG_BITS / 8
    private val aad = "BookFetch:LitRes:session:v1".toByteArray(Charsets.UTF_8)

    fun encrypt(session: LitresSession, key: SecretKey): ByteArray {
        val plain = session.sid.toByteArray(Charsets.UTF_8)
        try {
            require(session.sid.isNotBlank() && plain.size <= MAX_SID_BYTES)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            check(cipher.iv.size == IV_BYTES)
            cipher.updateAAD(aad)
            return byteArrayOf(VERSION) + cipher.iv + cipher.doFinal(plain)
        } finally {
            plain.fill(0)
        }
    }

    @Throws(GeneralSecurityException::class)
    fun decrypt(envelope: ByteArray, key: SecretKey): LitresSession {
        if (envelope.size !in (1 + IV_BYTES + TAG_BITS / 8 + 1)..MAX_ENVELOPE_BYTES ||
            envelope[0] != VERSION) {
            throw GeneralSecurityException("Invalid LitRes session envelope")
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, envelope, 1, IV_BYTES))
        cipher.updateAAD(aad)
        val plain = cipher.doFinal(envelope, 1 + IV_BYTES, envelope.size - 1 - IV_BYTES)
        try {
            val sid = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(plain)).toString()
            if (sid.isBlank()) throw GeneralSecurityException("Empty LitRes session")
            return LitresSession(sid)
        } finally {
            plain.fill(0)
        }
    }
}
