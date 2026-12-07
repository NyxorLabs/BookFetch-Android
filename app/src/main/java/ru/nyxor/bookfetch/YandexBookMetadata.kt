package ru.nyxor.bookfetch

import org.json.JSONArray
import org.json.JSONObject

/** Maps source-specific JSON to common metadata without exporting raw responses. */
internal object YandexBookMetadata {
    private fun clean(value: Any?, limit: Int = 300): String =
        (value as? String).orEmpty().map { if (it.isISOControl()) ' ' else it }.joinToString("")
            .replace(Regex("\\s+"), " ").trim().take(limit).let {
                if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it
            }

    private fun labels(value: Any?, split: Boolean = false): List<String> {
        val raw = when (value) {
            is String -> if (split) value.split(',') else listOf(value)
            is JSONArray -> (0 until minOf(value.length(), 100)).map { value.opt(it) }
            else -> emptyList()
        }
        return raw.map { if (it is JSONObject) clean(it.opt("name")).ifBlank { clean(it.opt("title")) }
            else clean(it) }.filter { it.isNotBlank() }.distinct().take(30)
    }

    fun epub(root: JSONObject): EpubDetails {
        val book = root.optJSONObject("book") ?: root.optJSONObject("comicbook") ?: root
        val authors = listOf(root, book).map { obj ->
            (labels(obj.opt("authors_objects")) + labels(obj.opt("authors"), true)).distinct().take(30)
        }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val seriesArray = book.optJSONArray("series_list") ?: root.optJSONArray("series_list")
        val series = (0 until minOf(seriesArray?.length() ?: 0, 30)).mapNotNull { i ->
            val item = seriesArray?.optJSONObject(i) ?: return@mapNotNull null
            val title = clean(item.opt("title"))
            if (title.isBlank()) return@mapNotNull null
            val raw = item.opt("position_label").let {
                if (it == null || it == JSONObject.NULL || it == "") item.opt("position") else it
            }
            EpubSeries(title, clean(if (raw is Number || raw is String) raw.toString() else "", 40))
        }
        val year = book.opt("original_year")
        val fallbackYear = when (year) {
            is Number -> year.toString().takeIf { it.matches(Regex("[0-9]{4}")) }.orEmpty()
            is String -> year.takeIf { it.matches(Regex("[0-9]{4}")) }.orEmpty()
            else -> ""
        }
        return EpubDetails(clean(book.opt("title")), authors, clean(book.opt("annotation"), 4000),
            clean(book.opt("language"), 40), clean(book.opt("publication_date"), 40).ifBlank { fallbackYear },
            labels(book.opt("publishers")), labels(book.opt("topics")).filterNot { it in listOf("Виртуальный рассказчик", "Аудио") }, series)
    }

    private fun audioClean(value: Any?, limit: Int = 300): String =
        (value as? String).orEmpty().map { if (it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()) ' ' else it }
            .joinToString("").replace(Regex("\\s+")," ").trim().take(limit)
            .let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }

    private fun audioLabels(value: Any?, split: Boolean = false): List<String> {
        val raw = when (value) {
            is String -> if (split) value.split(',').take(100) else listOf(value)
            is JSONArray -> (0 until minOf(value.length(),100)).map { value.opt(it) }
            else -> emptyList()
        }
        return raw.map { if (it is JSONObject) audioClean(it.opt("name")).ifBlank { audioClean(it.opt("title")) } else audioClean(it) }
            .filter { it.isNotBlank() }
    }

    private fun people(root: JSONObject, book: JSONObject, role: String): String =
        listOf(root,book).map { obj ->
            (audioLabels(obj.opt(role+"_objects")) + audioLabels(obj.opt(role),true)).distinct().take(30)
        }.firstOrNull { it.isNotEmpty() }.orEmpty().joinToString(", ")

    fun audio(root: JSONObject, uid: String, fallbackTitle: String = ""): AudioBookTags {
        require(uid.matches(Regex("[A-Za-z0-9_-]{1,160}")))
        val book = root.optJSONObject("audiobook") ?: root
        val normalized = epub(JSONObject(root.toString()).put("book",book))
        val series = normalized.series.singleOrNull()
        return AudioBookTags(
            title = audioClean(book.opt("title")).ifBlank { audioClean(book.opt("name")) }
                .ifBlank { audioClean(root.opt("title")) }.ifBlank { audioClean(root.opt("name")) }
                .ifBlank { audioClean(fallbackTitle) },
            authors = people(root,book,"authors"),
            narrator = people(root,book,"narrators"),
            series = series?.title.orEmpty(),
            seriesIndex = series?.position.orEmpty(),
            date = audioClean(book.opt("publication_date"),40),
            description = audioClean(book.opt("annotation"),2000),
            source = "https://books.yandex.ru/audiobooks/" + uid
        )
    }
}
