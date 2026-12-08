package ru.nyxor.bookfetch

import android.content.Context
import ru.nyxor.bookfetch.provider.yandex.BuildConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class YandexProfile(val name: String, val avatarUrl: String?)
data class YandexIdState(val status: String = "loading", val profile: YandexProfile? = null)

object YandexProfileParser {
    fun parse(root: JSONObject, clientId: String): YandexProfile {
        require(root.opt("client_id") == clientId)
        require((root.opt("id") as? String)?.isNotBlank() == true)
        val name = sequenceOf("display_name", "real_name", "login")
            .mapNotNull { root.opt(it) as? String }
            .map { it.filterNot(Char::isISOControl).trim().take(200) }
            .firstOrNull { it.isNotBlank() }.orEmpty()
        val avatar = (root.opt("default_avatar_id") as? String)
            ?.takeIf { root.opt("is_avatar_empty") != true && it.matches(Regex("[A-Za-z0-9_-]{1,128}/[A-Za-z0-9_-]{1,128}|[A-Za-z0-9_-]{1,128}")) }
            ?.let { "https://avatars.yandex.net/get-yapic/$it/islands-retina-50" }
        return YandexProfile(name, avatar)
    }
}

class YandexIdAccount(context: Context, private val http: OkHttpClient) {
    private val vault = YandexTokenVault(context, profileOnly = true)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val _state = MutableStateFlow(YandexIdState())
    val state = _state.asStateFlow()

    init { refresh() }

    fun refresh() = scope.launch {
        lock.withLock {
            _state.value = YandexIdState("loading")
            refreshLocked()
        }
    }

    private fun refreshLocked() {
        try {
            val token = vault.token()
            if (token == null) {
                _state.value = YandexIdState(if (vault.status() == "expired") "expired" else "empty")
                return
            }
            if (vault.clientId() != BuildConfig.YANDEX_CLIENT_ID) {
                _state.value = YandexIdState("invalid")
                return
            }
            val request = Request.Builder().url("https://login.yandex.ru/info?format=json")
                .header("Authorization", "OAuth $token").header("Accept", "application/json").build()
            http.newCall(request).execute().use { response ->
                if (response.code == 401 || response.code == 403) {
                    _state.value = YandexIdState("invalid")
                    return
                }
                check(response.isSuccessful)
                val body = requireNotNull(response.body)
                val out = java.io.ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buffer = ByteArray(4096)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        check(out.size() + n <= 65536)
                        out.write(buffer, 0, n)
                    }
                }
                val profile = YandexProfileParser.parse(JSONObject(out.toString("UTF-8")), BuildConfig.YANDEX_CLIENT_ID)
                _state.value = YandexIdState("connected", profile)
            }
        } catch (_: Exception) {
            _state.value = YandexIdState("error")
        }
    }

    fun accept(token: String, expiresIn: Long) = scope.launch {
        lock.withLock {
            _state.value = YandexIdState("loading")
            try {
                require(token.length in 16..4096 && token.all { it.code in 33..126 })
                require(expiresIn in 1..315360000L)
                vault.save(BuildConfig.YANDEX_CLIENT_ID, YandexOAuth.Result(token, expiresIn))
                refreshLocked()
            } catch (_: Exception) { _state.value = YandexIdState("error") }
        }
    }

    // Only the token issued to our registered client; never substitute another client.
    suspend fun bookToken(): String? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (vault.clientId() != BuildConfig.YANDEX_CLIENT_ID) null
            else vault.token()
        }
    }

    fun disconnect() = scope.launch {
        lock.withLock {
            _state.value = YandexIdState("loading")
            try {
                vault.clear()
                _state.value = YandexIdState("empty")
            } catch (_: Exception) { _state.value = YandexIdState("error") }
        }
    }
}
