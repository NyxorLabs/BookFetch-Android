package ru.nyxor.bookfetch

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** The eight public book_tags fields used by server/prepare_audio.py.
 * No raw provider response, credentials, or signed media URLs are exported. */
internal object AudioMetadata {
    const val MAX_BYTES = 65536L

    private fun clean(value: Any?, limit: Int = 300): String =
        (value as? String).orEmpty().map { if (it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()) ' ' else it }
            .joinToString("").replace(Regex("\\s+")," ").trim().take(limit)
            .let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }

    private fun labels(value: Any?, split: Boolean = false): List<String> {
        val raw = when (value) {
            is String -> if (split) value.split(',').take(100) else listOf(value)
            is JSONArray -> (0 until minOf(value.length(),100)).map { value.opt(it) }
            else -> emptyList()
        }
        return raw.map { if (it is JSONObject) clean(it.opt("name")).ifBlank { clean(it.opt("title")) } else clean(it) }
            .filter { it.isNotBlank() }
    }

    private fun people(root: JSONObject, book: JSONObject, role: String): String =
        listOf(root,book).map { obj ->
            (labels(obj.opt(role+"_objects")) + labels(obj.opt(role),true)).distinct().take(30)
        }.firstOrNull { it.isNotEmpty() }.orEmpty().joinToString(", ")

    fun tags(root: JSONObject, uid: String, fallbackTitle: String = ""): JSONObject {
        require(uid.matches(Regex("[A-Za-z0-9_-]{1,160}")))
        val book = root.optJSONObject("audiobook") ?: root
        val normalized = EpubMetadata.fromYandex(JSONObject(root.toString()).put("book",book))
        val series = normalized.series.singleOrNull()
        return JSONObject()
            .put("book_title",clean(book.opt("title")).ifBlank { clean(book.opt("name")) }
                .ifBlank { clean(root.opt("title")) }.ifBlank { clean(root.opt("name")) }
                .ifBlank { clean(fallbackTitle) })
            .put("authors",people(root,book,"authors"))
            .put("narrator",people(root,book,"narrators"))
            .put("series",series?.title.orEmpty())
            .put("series_index",series?.position.orEmpty())
            .put("date",clean(book.opt("publication_date"),40))
            .put("description",clean(book.opt("annotation"),2000))
            .put("source","https://books.yandex.ru/audiobooks/" + uid)
    }

    fun write(root: JSONObject, uid: String, target: File, fallbackTitle: String = ""): File {
        require(target.name == "metadata.json")
        val data = tags(root,uid,fallbackTitle).toString(2).toByteArray(Charsets.UTF_8)
        if (data.size.toLong() !in 1..MAX_BYTES) throw EpubFailure("audio_metadata")
        try {
            target.outputStream().use { out -> out.write(data); out.fd.sync() }
            return target
        } catch (_: java.io.IOException) {
            target.delete()
            throw EpubFailure("audio_metadata")
        }
    }
}
