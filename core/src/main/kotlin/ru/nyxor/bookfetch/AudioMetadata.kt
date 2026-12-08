package ru.nyxor.bookfetch

import java.io.File
import org.json.JSONObject

/** Stable eight-field sidecar. Accepts normalized metadata, never provider JSON. */
object AudioMetadata {
    const val MAX_BYTES = AudioLimits.MAX_METADATA_BYTES

    fun tags(details: AudioBookTags): JSONObject = JSONObject()
        .put("book_title",details.title)
        .put("authors",details.authors)
        .put("narrator",details.narrator)
        .put("series",details.series)
        .put("series_index",details.seriesIndex)
        .put("date",details.date)
        .put("description",details.description)
        .put("source",details.source)

    fun write(details: AudioBookTags, target: File): File {
        require(target.name == "metadata.json")
        val data = tags(details).toString(2).toByteArray(Charsets.UTF_8)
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
