package ru.nyxor.bookfetch.provider.litres

import org.json.JSONObject
import ru.nyxor.bookfetch.provider.CatalogFailure

internal data class FoundationAudioChapter(
    val id: String,
    val position: Int,
    val filename: String,
    val bytes: Long
)

/** Metadata normalization only. Playback metadata alone is not an export grant.
 * The caller must establish permission independently before invoking this parser.
 * Preserve source ordering and exclude preview and alternate container groups.
 */
internal object FoundationAudioExport {
    private fun positiveLong(value: Any?): Long {
        if (value !is Int && value !is Long) throw CatalogFailure("invalid")
        return (value as Number).toLong().takeIf { it > 0 }
            ?: throw CatalogFailure("invalid")
    }

    fun chapters(payload: JSONObject, exportPermitted: Boolean): List<FoundationAudioChapter> {
        if (!exportPermitted) throw CatalogFailure("unavailable")
        val groups = payload.optJSONArray("data") ?: throw CatalogFailure("invalid")
        val matching = (0 until groups.length()).map {
            groups.optJSONObject(it) ?: throw CatalogFailure("invalid")
        }.filter { it.optString("file_type") == "standard_quality_mp3" }
        val files = matching.singleOrNull()?.optJSONArray("files")
            ?: throw CatalogFailure("unavailable")
        if (files.length() == 0) throw CatalogFailure("unavailable")
        val seen = mutableSetOf<String>()
        var total = 0L
        return (0 until files.length()).map { index ->
            val file = files.optJSONObject(index) ?: throw CatalogFailure("invalid")
            if (file.opt("is_additional") != false ||
                file.opt("drm") == true || file.opt("encrypted") == true ||
                file.opt("allowed") == false || file.opt("can_be_downloaded") == false ||
                file.optString("mime") != "audio/mpeg")
                throw CatalogFailure("unavailable")
            val id = FoundationEbookExport.requireId(positiveLong(file.opt("id")).toString())
            if (!seen.add(id)) throw CatalogFailure("invalid")
            val name = file.opt("filename") as? String ?: throw CatalogFailure("invalid")
            if (!name.endsWith(".mp3", ignoreCase = true) ||
                name.any { it.isISOControl() || it == '/' || it == '\\' } ||
                name.isBlank()) throw CatalogFailure("invalid")
            val bytes = positiveLong(file.opt("size"))
            if (bytes > Long.MAX_VALUE - total) throw CatalogFailure("invalid")
            total += bytes
            FoundationAudioChapter(id, index + 1, name, bytes)
        }
    }
}
