package ru.nyxor.bookfetch.provider.litres

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

internal enum class LitresBrowserCheckResult {
    NOT_CHECKED, CHECKING, VERIFIED, SIGN_IN_REQUIRED, REFUSED, UNAVAILABLE, UNRECOGNIZED
}

/** Process-local observation; never persists a verified flag or any account credentials. */
internal object LitresBrowserCheck {
    var result by mutableStateOf(LitresBrowserCheckResult.NOT_CHECKED)
        private set

    fun update(value: LitresBrowserCheckResult) { result = value }
}

internal object LitresBrowserCheckProtocol {
    const val URL = "https://api.litres.ru/foundation/api/users/me"

    fun http(status: Int): LitresBrowserCheckResult = when (status) {
        401 -> LitresBrowserCheckResult.SIGN_IN_REQUIRED
        403, 429 -> LitresBrowserCheckResult.REFUSED
        in 500..599 -> LitresBrowserCheckResult.UNAVAILABLE
        else -> LitresBrowserCheckResult.UNRECOGNIZED
    }

    /** The browser returns only a boolean or a numeric status, not the account payload. */
    fun response(raw: String?): LitresBrowserCheckResult {
        return when (raw) {
            "true" -> LitresBrowserCheckResult.VERIFIED
            "false" -> LitresBrowserCheckResult.UNRECOGNIZED
            else -> LitresBrowserCheckResult.UNRECOGNIZED
        }
    }

    // Same exact shape is checked inside the browser; this fixture helper tests the expected contract.
    fun hasAccount(raw: String): Boolean = try {
        val root = JSONObject(raw)
        val data = root.optJSONObject("payload")?.optJSONObject("data")
        val id = data?.opt("id")
        val login = data?.opt("login") as? String
        val profile = data?.optJSONObject("profile")
        val email = profile?.opt("email") as? String
        val nickname = profile?.opt("nickname") as? String
        root.optInt("status", -1) == 200 && data != null &&
            ((id is Number && id.toLong() > 0) || !login.isNullOrBlank() ||
                !email.isNullOrBlank() || !nickname.isNullOrBlank())
    } catch (_: Exception) { false }
}
