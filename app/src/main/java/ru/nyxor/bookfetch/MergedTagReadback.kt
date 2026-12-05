package ru.nyxor.bookfetch

import android.media.MediaMetadataRetriever
import android.util.Log
import java.io.File
import kotlinx.coroutines.CancellationException

/** Independent platform-reader diagnostic, not a reason to discard valid audio. */
internal object MergedTagReadback {
    fun warning(file: File, fields: AudioTags.Fields, check: () -> Unit): String? {
        check()
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.absolutePath)
            val expected = listOf(
                Triple("title",MediaMetadataRetriever.METADATA_KEY_TITLE,fields.title),
                Triple("album",MediaMetadataRetriever.METADATA_KEY_ALBUM,fields.album),
                Triple("artist",MediaMetadataRetriever.METADATA_KEY_ARTIST,fields.artist))
            val mismatched = expected.filter { (_,key,value) ->
                check()
                value.isNotBlank() && reader.extractMetadata(key)?.trim() != value.trim()
            }.map { it.first }
            if (mismatched.isNotEmpty()) {
                Log.w("BookFetchAudio","Merged text metadata not confirmed: " + mismatched.joinToString(","))
                return "merged_text_unreadable"
            }
            return if (fields.artist.isBlank()) "merged_author_missing" else null
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            check()
            Log.w("BookFetchAudio","Platform metadata reader failed on merged audio")
            return "merged_text_unreadable"
        } finally { runCatching { reader.release() } }
    }
}
