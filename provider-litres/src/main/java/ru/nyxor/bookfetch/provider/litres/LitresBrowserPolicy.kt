package ru.nyxor.bookfetch.provider.litres

import java.net.URI
import java.util.Locale

internal object LitresBrowserPolicy {
    const val HOME = "https://www.litres.ru/"
    fun allows(raw: String): Boolean {
        val uri = try { URI(raw) } catch (_: Exception) { return false }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.rawUserInfo == null && (uri.port == -1 || uri.port == 443) &&
            (host == "litres.ru" || host.endsWith(".litres.ru"))
    }
}
