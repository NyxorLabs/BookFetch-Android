package ru.nyxor.bookfetch

import org.json.JSONObject
import ru.nyxor.bookfetch.provider.YandexCatalogProvider

/** Source-specific metadata and public image allowlist. */
internal object YandexCoverPolicy {
    fun cover(provider: String, raw: String?): String? =
        if (provider == "yandex" && raw != null) YandexCatalogProvider.publicCover(raw) else null

    fun sourceCover(root: JSONObject): String? {
        val resource = root.optJSONObject("book") ?: root.optJSONObject("audiobook") ?: root.optJSONObject("comicbook") ?: root
        val artwork = resource.optJSONObject("cover") ?: return null
        return listOf("large", "medium", "small", "url").firstNotNullOfOrNull {
            cover("yandex", artwork.opt(it) as? String)
        }
    }
}
