package ru.nyxor.bookfetch

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

data class AudioOutputFile(val reference: String, val bytes: Long)
object AudioOutput {
    private const val PREFIX = "audio-files:v1:"
    private const val PREFIX_V2 = "audio-files:v2:"
    fun isGroup(reference: String) = reference.startsWith(PREFIX) || reference.startsWith(PREFIX_V2)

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
        require(index in 1..count && count in 1..AudioLimits.MAX_CHAPTERS)
        require(extension in setOf("mp3", "m4a"))
        return index.toString().padStart(maxOf(2, count.toString().length), '0') + "." + extension
    }

    private val chapterFile = Regex("[0-9]{2,3}\\.(mp3|m4a)")
    fun isAudioName(name: String): Boolean = name == "01.m4b" || chapterFile.matches(name)

    /** Only for a successfully merged, validated private staging file. */
    fun asM4b(source: File): File {
        require(source.isFile && source.name == "01.m4a")
        val target = File(source.parentFile,"01.m4b")
        if (target.exists() || !source.renameTo(target)) throw EpubFailure("audio_metadata")
        return target
    }

    private fun validSizes(files: List<AudioOutputFile>): Boolean {
        if (files.any { it.bytes !in 1..AudioLimits.MAX_SOURCE_BYTES }) return false
        val large = files.filter { it.bytes > AudioLimits.MAX_CHAPTER_BYTES }
        return large.isEmpty() || (large.size == 1 && files.size <= 3 &&
            files.filter { it != large.single() }.sumOf { it.bytes } <= AudioLimits.MAX_COVER_BYTES + AudioLimits.MAX_METADATA_BYTES)
    }

    fun encode(files: List<AudioOutputFile>, directories: List<String> = emptyList()): String {
        require(files.size in 1..(AudioLimits.MAX_CHAPTERS + 2))
        require(files.all { it.reference.isNotBlank() && it.reference.length <= 8192 })
        require(validSizes(files))
        require(files.map { it.reference }.distinct().size == files.size)
        val entries = JSONArray().apply {
            files.forEach { put(JSONObject().put("uri", it.reference).put("bytes", it.bytes)) }
        }
        validateDirectories(directories)
        return if (directories.isEmpty()) PREFIX + entries.toString()
            else PREFIX_V2 + JSONObject().put("files", entries).put("directories", JSONArray(directories)).toString()
    }

    private fun validateDirectories(directories: List<String>) {
        require(directories.size <= 3 && directories.distinct().size == directories.size)
        require(directories.all { it.length in 1..8192 && (it.startsWith("file:///") || it.startsWith("content://")) })
    }

    fun directories(reference: String): List<String> {
        require(isGroup(reference) && reference.length <= 5 * 1024 * 1024)
        if (!reference.startsWith(PREFIX_V2)) return emptyList()
        val arr = JSONObject(reference.removePrefix(PREFIX_V2)).getJSONArray("directories")
        require(arr.length() <= 3)
        return (0 until arr.length()).map { arr.getString(it) }.also(::validateDirectories)
    }

    fun decode(reference: String, expectedBytes: Long): List<AudioOutputFile> {
        require(isGroup(reference) && reference.length <= 5 * 1024 * 1024)
        val arr = if (reference.startsWith(PREFIX_V2)) JSONObject(reference.removePrefix(PREFIX_V2)).getJSONArray("files")
            else JSONArray(reference.removePrefix(PREFIX))
        require(arr.length() in 1..(AudioLimits.MAX_CHAPTERS + 2))
        val files = (0 until arr.length()).map {
            val entry = arr.getJSONObject(it)
            AudioOutputFile(entry.getString("uri"), entry.getLong("bytes"))
        }
        require(files.all { it.reference.isNotBlank() && it.reference.length <= 8192 })
        require(validSizes(files))
        require(files.map { it.reference }.distinct().size == files.size)
        require(files.sumOf { it.bytes } == expectedBytes && expectedBytes in 1..(AudioLimits.MAX_SOURCE_BYTES + AudioLimits.MAX_COVER_BYTES + AudioLimits.MAX_METADATA_BYTES))
        return files
    }
}
