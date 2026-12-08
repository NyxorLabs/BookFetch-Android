package ru.nyxor.bookfetch.provider.litres

import okhttp3.Cookie
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Separate authenticated envelope; never accepts legacy CataLit sessions. */
internal object FoundationSessionCipher {
    private const val VERSION: Byte = 1
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val MAX_PLAIN_BYTES = 256 * 1024
    const val MAX_ENVELOPE_BYTES = 1 + IV_BYTES + MAX_PLAIN_BYTES + TAG_BITS / 8
    private const val MAX_COOKIES = 128
    private val aad = "BookFetch:LitRes:Foundation:session:v1".toByteArray(Charsets.UTF_8)
    private val allowedDomains = setOf("www.litres.ru", "api.litres.ru", "litres.ru")

    private fun token(value: String) = value.length in 1..4096 && value.all { it.code in 33..126 }

    private fun validate(session: FoundationSession) {
        require(session.appId.matches(Regex("[1-9][0-9]{0,17}")))
        require(token(session.sid) && token(session.supersid) && session.accountId > 0)
        require(session.cookies.size <= MAX_COOKIES)
        require(session.cookies.all {
            it.domain in allowedDomains && it.name.length in 1..256 &&
                it.name.all { c -> c.code in 33..126 && c !in ";=" } &&
                it.value.length <= 8192 &&
                it.value.all { c -> c.code in 32..126 && c != ';' } &&
                it.path.startsWith("/") && it.path.length <= 2048 &&
                it.path.none { c -> c.isISOControl() }
        })
    }

    private fun encode(session: FoundationSession): ByteArray {
        validate(session)
        val rows = JSONArray()
        for (c in session.cookies.filter { it.expiresAt > System.currentTimeMillis() }) {
            rows.put(JSONObject().put("name", c.name).put("value", c.value)
                .put("domain", c.domain).put("path", c.path).put("expiresAt", c.expiresAt)
                .put("hostOnly", c.hostOnly).put("secure", c.secure)
                .put("httpOnly", c.httpOnly).put("persistent", c.persistent))
        }
        return JSONObject().put("appId", session.appId).put("sid", session.sid)
            .put("supersid", session.supersid).put("accountId", session.accountId)
            .put("cookies", rows).toString().toByteArray(Charsets.UTF_8)
    }

    private fun decode(plain: ByteArray): FoundationSession {
        val text = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(plain)).toString()
        val root = JSONObject(text)
        val rows = root.getJSONArray("cookies")
        require(rows.length() <= MAX_COOKIES)
        val cookies = mutableListOf<Cookie>()
        val now = System.currentTimeMillis()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val domain = row.getString("domain")
            require(domain in allowedDomains)
            val expires = row.getLong("expiresAt")
            val builder = Cookie.Builder().name(row.getString("name"))
                .value(row.getString("value")).path(row.getString("path"))
            if (row.getBoolean("hostOnly")) builder.hostOnlyDomain(domain) else builder.domain(domain)
            if (row.getBoolean("secure")) builder.secure()
            if (row.getBoolean("httpOnly")) builder.httpOnly()
            if (row.getBoolean("persistent")) builder.expiresAt(expires)
            val cookie = builder.build()
            require(cookie.expiresAt == expires)
            cookies.add(cookie)
        }
        val session = FoundationSession(root.getString("appId"), root.getString("sid"),
            root.getString("supersid"), root.getLong("accountId"), cookies)
        validate(session)
        return FoundationSession(session.appId, session.sid, session.supersid, session.accountId,
            cookies.filter { it.expiresAt > now })
    }

    fun encrypt(session: FoundationSession, key: SecretKey): ByteArray {
        val plain = encode(session)
        try {
            require(plain.size in 1..MAX_PLAIN_BYTES)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            check(cipher.iv.size == IV_BYTES)
            cipher.updateAAD(aad)
            return byteArrayOf(VERSION) + cipher.iv + cipher.doFinal(plain)
        } finally {
            plain.fill(0)
        }
    }

    fun decrypt(envelope: ByteArray, key: SecretKey): FoundationSession {
        if (envelope.size !in (1 + IV_BYTES + TAG_BITS / 8 + 1)..MAX_ENVELOPE_BYTES ||
            envelope[0] != VERSION) throw GeneralSecurityException("Invalid Foundation session envelope")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, envelope, 1, IV_BYTES))
        cipher.updateAAD(aad)
        val plain = cipher.doFinal(envelope, 1 + IV_BYTES, envelope.size - 1 - IV_BYTES)
        try {
            return decode(plain)
        } finally {
            plain.fill(0)
        }
    }
}
