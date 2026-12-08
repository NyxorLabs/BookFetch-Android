package ru.nyxor.bookfetch.provider.litres

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONException
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Supplied by an authorized application registration; never embed its secret in an APK. */
internal fun interface LitresRequestFields {
    fun fields(): Map<String, String>
}

internal fun interface LitresAuthTransport {
    @Throws(IOException::class)
    fun post(body: JSONObject): String
}

internal class CatalitAuthTransport : LitresAuthTransport {
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    override fun post(body: JSONObject): String {
        val request = Request.Builder()
            .url("https://catalit.litres.ru/catalitv2")
            .post(FormBody.Builder().add("jdata", body.toString()).build())
            .build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("LitRes HTTP " + response.code)
            response.body?.string() ?: throw IOException("Empty LitRes response")
        }
    }
}

/** Session values are opaque, and must not be logged. */
internal class LitresSession(val sid: String)

internal sealed interface LitresAuthResult {
    class Authenticated(val session: LitresSession) : LitresAuthResult
    data class Rejected(val code: Int?) : LitresAuthResult
    data object TransportFailure : LitresAuthResult
    data object InvalidResponse : LitresAuthResult
    data object InvalidInput : LitresAuthResult
    data object ConfigurationRequired : LitresAuthResult
}

/** Synchronous protocol adapter. Invoke on an IO dispatcher, not the UI thread. */
internal class LitresAuth(
    private val requestFields: LitresRequestFields,
    private val transport: LitresAuthTransport = CatalitAuthTransport(),
    private val unsignedQa: Boolean = false
) {
    fun password(login: String, password: String): LitresAuthResult {
        if (login.isBlank() || password.isEmpty()) return LitresAuthResult.InvalidInput
        return call("w_create_sid", JSONObject().put("login", login).put("pwd", password))
    }

    fun pin(pin: String): LitresAuthResult {
        if (pin.isEmpty() || pin.any { it !in '0'..'9' }) return LitresAuthResult.InvalidInput
        return call("w_pin_authorise", JSONObject().put("otpin", pin))
    }

    private fun call(method: String, params: JSONObject): LitresAuthResult {
        val fields = requestFields.fields()
        val expected = if (unsignedQa) setOf("time") else setOf("app", "time", "sha")
        if (fields.keys != expected || fields.values.any { it.isBlank() }) {
            return LitresAuthResult.ConfigurationRequired
        }
        val payload = JSONObject()
        fields.forEach { (key, value) -> payload.put(key, value) }
        payload.put("requests", JSONArray().put(
            JSONObject().put("func", method).put("id", "auth").put("param", params)
        ))
        val raw = try {
            transport.post(payload)
        } catch (_: IOException) {
            return LitresAuthResult.TransportFailure
        }
        return try {
            val root = JSONObject(raw)
            when {
                root.opt("success") == false -> rejected(root)
                root.opt("success") != true -> LitresAuthResult.InvalidResponse
                else -> {
                    val auth = root.optJSONObject("auth") ?: return LitresAuthResult.InvalidResponse
                    when (auth.opt("success")) {
                        false -> rejected(auth)
                        true -> {
                            val sid = auth.opt("sid") as? String
                            if (sid.isNullOrBlank()) LitresAuthResult.InvalidResponse
                            else LitresAuthResult.Authenticated(LitresSession(sid))
                        }
                        else -> LitresAuthResult.InvalidResponse
                    }
                }
            }
        } catch (_: JSONException) {
            LitresAuthResult.InvalidResponse
        }
    }

    private fun rejected(json: JSONObject): LitresAuthResult.Rejected =
        LitresAuthResult.Rejected(json.optInt("error_code", -1).takeIf { it >= 0 })
}
