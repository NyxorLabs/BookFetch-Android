package ru.nyxor.bookfetch

import java.net.URI
import java.net.URLDecoder
import java.security.SecureRandom
import java.security.MessageDigest
import java.util.Base64

object YandexOAuth {
    private const val REDIRECT = "https://oauth.yandex.ru/verification_code"
    fun validClientId(value: String) = value.matches(Regex("[a-zA-Z0-9_-]{1,128}"))
    fun newState(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    fun authorizationUrl(clientId: String, state: String): String {
        require(validClientId(clientId))
        require(state.matches(Regex("[A-Za-z0-9_-]{43}")))
        return "https://oauth.yandex.ru/authorize?response_type=token&client_id=$clientId&redirect_uri=https%3A%2F%2Foauth.yandex.ru%2Fverification_code&state=$state"
    }

    data class Result(val token: String, val expiresIn: Long)

    fun parseResult(raw: String, expectedState: String): Result {
        require(raw.length in 1..8192 && raw.all { it.code in 33..126 } && '\\' !in raw)
        require(expectedState.matches(Regex("[A-Za-z0-9_-]{43}")))
        val uri = URI(raw)
        require(uri.scheme == "https" && uri.host == "oauth.yandex.ru" &&
            uri.rawUserInfo == null && (uri.port == -1 || uri.port == 443) &&
            uri.rawPath == "/verification_code" && uri.rawQuery == null)
        val fields = mutableMapOf<String, String>()
        val parts = requireNotNull(uri.rawFragment).split('&')
        require(parts.size <= 16)
        parts.forEach {
            val pair = it.split('=', limit = 2)
            require(pair.size == 2)
            val key = URLDecoder.decode(pair[0], "UTF-8")
            val value = URLDecoder.decode(pair[1], "UTF-8")
            require(fields.put(key, value) == null)
        }
        require(MessageDigest.isEqual(requireNotNull(fields["state"]).toByteArray(), expectedState.toByteArray()))
        require("error" !in fields)
        require(fields["token_type"]?.equals("bearer", ignoreCase = true) != false)
        val token = requireNotNull(fields["access_token"])
        require(token.length in 16..4096 && token.all { it.code in 33..126 })
        val expiry = requireNotNull(fields["expires_in"]?.toLongOrNull())
        require(expiry in 1..315360000L)
        return Result(token, expiry)
    }
}
