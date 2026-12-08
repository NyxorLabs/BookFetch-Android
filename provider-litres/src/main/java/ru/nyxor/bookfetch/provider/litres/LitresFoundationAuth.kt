package ru.nyxor.bookfetch.provider.litres

import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Native Foundation API session, distinct from legacy CataLit and WebView sessions.
 * Do not log, expose in UI, or serialize outside encrypted app-private storage.
 */
internal class FoundationSession(
    val appId: String,
    val sid: String,
    val supersid: String,
    val accountId: Long,
    val cookies: List<Cookie>
)

internal sealed interface FoundationAuthResult {
    class Verified(val session: FoundationSession) : FoundationAuthResult
    data object ConfigurationRequired : FoundationAuthResult
    data object InvalidInput : FoundationAuthResult
    data class Rejected(val status: Int) : FoundationAuthResult
    data object ChallengeRequired : FoundationAuthResult
    data object InvalidResponse : FoundationAuthResult
    data object TransportFailure : FoundationAuthResult
}

/** Synchronous, isolated transport. Call on Dispatchers.IO.
 * appId must be assigned to this application by LitRes.
 */
internal class LitresFoundationAuth(
    private val appId: String,
    private val execute: (Request) -> Response = defaultTransport()
) {
    private enum class Endpoint(val url: HttpUrl) {
        HOME("https://www.litres.ru/".toHttpUrl()),
        GUEST("https://api.litres.ru/foundation/api/auth/socials".toHttpUrl()),
        AVAILABLE("https://api.litres.ru/foundation/api/auth/login-available".toHttpUrl()),
        LOGIN("https://api.litres.ru/foundation/api/auth/login".toHttpUrl()),
        PROFILE("https://api.litres.ru/foundation/api/users/me".toHttpUrl())
    }

    private class State {
        var sid = ""
        var supersid = ""
        val cookies = mutableListOf<Cookie>()

        fun receive(url: HttpUrl, response: Response) {
            for (cookie in Cookie.parseAll(url, response.headers)) {
                if (cookie.domain !in allowedDomains) continue
                cookies.removeAll {
                    it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path
                }
                if (cookie.expiresAt > System.currentTimeMillis()) cookies.add(cookie)
            }
        }

        fun cookiesFor(url: HttpUrl): List<Cookie> =
            cookies.filter { it.expiresAt > System.currentTimeMillis() && it.matches(url) }
                .sortedByDescending { it.path.length }
    }

    private class ProtocolError(val result: FoundationAuthResult) : Exception()

    private fun validAppId() = appId.matches(Regex("[1-9][0-9]{0,17}"))

    fun login(login: String, password: String): FoundationAuthResult {
        if (!validAppId()) return FoundationAuthResult.ConfigurationRequired
        if (login.isBlank() || password.isEmpty()) return FoundationAuthResult.InvalidInput
        return guarded {
            val state = State()
            request(state, Endpoint.HOME)
            state.supersid = state.cookiesFor(Endpoint.HOME.url)
                .firstOrNull { it.name == "supersid" }?.value ?: invalid()
            if (!headerValue(state.supersid)) invalid()

            request(state, Endpoint.GUEST)
            if (!headerValue(state.sid)) invalid()
            val available = data(request(state, Endpoint.AVAILABLE, JSONObject().put("login", login)))
            if (available.opt("available") != false) invalid()
            val result = data(request(state, Endpoint.LOGIN,
                JSONObject().put("login", login).put("password", password)))
            state.sid = result.opt("sid") as? String ?: invalid()
            if (!headerValue(state.sid)) invalid()
            val uid = profile(state)
            verified(state, uid)
        }
    }

    /** Restore a session obtained by this adapter; never submit a password. */
    fun restore(session: FoundationSession): FoundationAuthResult {
        if (!validAppId()) return FoundationAuthResult.ConfigurationRequired
        if (session.appId != appId || session.accountId <= 0 ||
            !headerValue(session.sid) || !headerValue(session.supersid))
            return FoundationAuthResult.InvalidInput
        return guarded {
            val state = State()
            state.sid = session.sid
            state.supersid = session.supersid
            state.cookies.addAll(session.cookies.filter {
                it.domain in allowedDomains && it.expiresAt > System.currentTimeMillis()
            })
            val uid = profile(state)
            if (uid != session.accountId) invalid()
            verified(state, uid)
        }
    }

    private fun profile(state: State): Long {
        val raw = data(request(state, Endpoint.PROFILE)).opt("id")
        val id = when (raw) {
            is Int -> raw.toLong()
            is Long -> raw
            else -> invalid()
        }
        if (id <= 0) invalid()
        return id
    }

    private fun verified(state: State, uid: Long) =
        FoundationAuthResult.Verified(FoundationSession(appId, state.sid, state.supersid,
            uid, state.cookies.filter { it.expiresAt > System.currentTimeMillis() }))

    private fun request(state: State, endpoint: Endpoint, payload: JSONObject? = null): String {
        val builder = Request.Builder().url(endpoint.url)
            .header("User-Agent", "BookFetch-Android/1.0")
            .header("Accept-Language", "ru-RU,ru;q=0.9")
            .header("Accept", if (endpoint == Endpoint.HOME) "text/html,application/xhtml+xml"
                else "application/json")
        if (endpoint != Endpoint.HOME && endpoint != Endpoint.GUEST) {
            if (!headerValue(state.sid) || !headerValue(state.supersid)) invalid()
            builder.header("Accept", "application/json, text/plain, */*")
                .header("Content-Type", "application/json")
                .header("Session-Id", state.sid)
                .header("supersid", state.supersid)
                .header("app-id", appId)
        }
        val cookies = state.cookiesFor(endpoint.url)
        if (cookies.isNotEmpty())
            builder.header("Cookie", cookies.joinToString("; ") { it.name + "=" + it.value })
        if (payload != null) builder.post(payload.toString().toRequestBody(jsonType))
        else builder.get()
        return execute(builder.build()).use { response ->
            if (response.header("Captcha-Required") != null || response.header("MFA-Required") != null)
                throw ProtocolError(FoundationAuthResult.ChallengeRequired)
            if (response.code != 200)
                throw ProtocolError(FoundationAuthResult.Rejected(response.code))
            state.receive(endpoint.url, response)
            if (endpoint != Endpoint.HOME) response.header("Request-Session-Id")?.let {
                if (!headerValue(it)) invalid()
                state.sid = it
            }
            val source = response.body?.source() ?: invalid()
            if (source.request(MAX_RESPONSE_BYTES + 1)) invalid()
            source.readUtf8()
        }
    }

    private fun data(raw: String): JSONObject {
        val root = JSONObject(raw)
        val status = root.opt("status")
        if (status !is Int) invalid()
        if (status != 200) {
            if (status in 400..599) throw ProtocolError(FoundationAuthResult.Rejected(status))
            invalid()
        }
        if (!root.isNull("error")) invalid()
        return root.optJSONObject("payload")?.optJSONObject("data") ?: invalid()
    }

    private inline fun guarded(block: () -> FoundationAuthResult): FoundationAuthResult =
        try { block() }
        catch (e: ProtocolError) { e.result }
        catch (_: IOException) { FoundationAuthResult.TransportFailure }
        catch (_: JSONException) { FoundationAuthResult.InvalidResponse }
        catch (_: IllegalArgumentException) { FoundationAuthResult.InvalidResponse }

    private fun invalid(): Nothing = throw ProtocolError(FoundationAuthResult.InvalidResponse)

    private companion object {
        val allowedDomains = setOf("www.litres.ru", "api.litres.ru", "litres.ru")
        val jsonType = "application/json; charset=utf-8".toMediaType()
        const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024
        fun headerValue(value: String) = value.length in 1..4096 &&
            value.all { it.code in 33..126 }
        fun defaultTransport(): (Request) -> Response {
            val http = OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .callTimeout(30, TimeUnit.SECONDS)
                .build()
            return { request -> http.newCall(request).execute() }
        }
    }
}
