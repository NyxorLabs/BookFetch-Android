package ru.nyxor.bookfetch.provider.litres

import android.media.MediaMetadataRetriever
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import ru.nyxor.bookfetch.AudioChapterCache
import ru.nyxor.bookfetch.AudioProfileProcessor
import ru.nyxor.bookfetch.AudioSaveMode
import ru.nyxor.bookfetch.EpubProgress
import ru.nyxor.bookfetch.EpubFailure
import ru.nyxor.bookfetch.Mp3Encoding
import ru.nyxor.bookfetch.ProcessedAudio
import ru.nyxor.bookfetch.ProviderDownloadRequest

/** No provider-specific profiles: consume the common job selection unchanged. */
internal class LitresAudioProcessing(private val cache: AudioChapterCache, mp3Native: Boolean) {
    private val processor = AudioProfileProcessor(cache, mp3Native)
    private val validator = LitresAudioFileTransfer(cache)

    suspend fun process(job: ProviderDownloadRequest, staged: LitresStagedAudio,
        progress: suspend (EpubProgress) -> Unit): ProcessedAudio {
        val dir = File(cache.partialFile(job.id).parentFile, "merged")
        val output = job.audioOutput
        if (output != null) {
            try {
                val titles = if (output.mp3ToAacBookMode == AudioSaveMode.M4B) staged.files.map { file ->
                    currentCoroutineContext().ensureActive()
                    chapterTitle(file)
                } else emptyList()
                return processor.process(job.id, staged.owner, staged.files, staged.keys,
                    titles, output, dir, progress, validator::verifyMp3)
            } catch (e: EpubFailure) {
                if (output.mp3ToAacBookMode != null && e.code == "audio_transcode")
                    throw EpubFailure("audio_aac_conversion").also { it.initCause(e) }
                throw e
            }
        }
        return processor.process(job.id, staged.owner, staged.files, staged.keys,
            AudioSaveMode.fromStored(job.mergeAudio, job.audioContainer),
            Mp3Encoding.fromStored(job.audioEncoding), dir, progress, validator::verifyMp3)
    }

    /** Read actual track titles only from fully verified source MP3s. */
    private fun chapterTitle(file: File): String {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.absolutePath)
            return reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()?.takeIf {
                it.isNotEmpty() && it.none(Char::isISOControl) && it.toByteArray(Charsets.UTF_8).size <= 255
            } ?: throw EpubFailure("audio_chapter_title")
        } catch (_: RuntimeException) {
            throw EpubFailure("audio_chapter_title")
        } finally {
            reader.release()
        }
    }
}
