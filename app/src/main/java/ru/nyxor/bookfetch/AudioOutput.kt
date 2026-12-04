package ru.nyxor.bookfetch

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal data class AudioOutputFile(val reference: String, val bytes: Long)
internal object AudioOutput {
    private const val PREFIX = "audio-files:v1:"
    fun isGroup(reference: String) = reference.startsWith(PREFIX)

    fun path(details: EpubDetails, fallbackTitle: String, unknownAuthor: String, unknownTitle: String): List<String> {
        val author = EpubMetadata.fileStem(details.authors.joinToString(", ").ifBlank { unknownAuthor }, emptyList())
        val series = details.series.singleOrNull()
        val title = details.title.ifBlank { fallbackTitle }.ifBlank { unknownTitle }
        val index = series?.position.orEmpty().trim()
        val number = if (index.matches(Regex("[0-9]{1,6}(?:[.,][0-9]{1,4})?"))) {
            val parts = index.replace(',', '.').split('.')
            parts.first().padStart(2, '0') + if (parts.size == 2) "." + parts[1] else ""
        } else ""
        val book = EpubMetadata.fileStem((if (number.isNotBlank()) "$number. " else "") + title, emptyList())
        return if (series != null && series.title.isNotBlank())
            listOf(author, EpubMetadata.fileStem(series.title, emptyList()), book)
        else listOf(author, book)
    }

    fun chapterName(index: Int, count: Int, extension: String): String {
        require(index in 1..count && count in 1..AudioExport.MAX_CHAPTERS)
        require(extension in setOf("mp3", "m4a"))
        return index.toString().padStart(maxOf(2, count.toString().length), '0') + "." + extension
    }

    fun encode(files: List<AudioOutputFile>): String {
        require(files.size in 1..(AudioExport.MAX_CHAPTERS + 2))
        require(files.all { it.reference.isNotBlank() && it.reference.length <= 8192 && it.bytes in 1..AudioExport.MAX_CHAPTER_BYTES })
        require(files.map { it.reference }.distinct().size == files.size)
        return PREFIX + JSONArray().apply {
            files.forEach { put(JSONObject().put("uri", it.reference).put("bytes", it.bytes)) }
        }.toString()
    }

    fun decode(reference: String, expectedBytes: Long): List<AudioOutputFile> {
        require(isGroup(reference) && reference.length <= 5 * 1024 * 1024)
        val arr = JSONArray(reference.removePrefix(PREFIX))
        require(arr.length() in 1..(AudioExport.MAX_CHAPTERS + 2))
        val files = (0 until arr.length()).map {
            val entry = arr.getJSONObject(it)
            AudioOutputFile(entry.getString("uri"), entry.getLong("bytes"))
        }
        require(files.all { it.reference.isNotBlank() && it.reference.length <= 8192 && it.bytes in 1..AudioExport.MAX_CHAPTER_BYTES })
        require(files.map { it.reference }.distinct().size == files.size)
        require(files.sumOf { it.bytes } == expectedBytes && expectedBytes in 1..(AudioExport.MAX_SOURCE_BYTES + AudioCover.MAX_BYTES + AudioMetadata.MAX_BYTES))
        return files
    }
}
