package ru.nyxor.bookfetch.provider.litres

import android.media.MediaMetadataRetriever
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ru.nyxor.bookfetch.AudioChapterCache
import ru.nyxor.bookfetch.AudioProfileProcessor
import ru.nyxor.bookfetch.AudioSaveMode
import ru.nyxor.bookfetch.EpubProgress
import ru.nyxor.bookfetch.EpubFailure
import ru.nyxor.bookfetch.Mp3Encoding
import ru.nyxor.bookfetch.ProcessedAudio
import ru.nyxor.bookfetch.ProviderDownloadRequest
import ru.nyxor.bookfetch.provider.BookKind

/** No provider-specific profiles: consume the common job selection unchanged. */
internal class LitresAudioProcessing(private val cache: AudioChapterCache, private val mp3Native: Boolean) {
    private val processor = AudioProfileProcessor(cache, mp3Native)
    private val validator = LitresAudioFileTransfer(cache)

    suspend fun process(job: ProviderDownloadRequest, staged: LitresStagedAudio,
        progress: suspend (EpubProgress) -> Unit): ProcessedAudio {
        val dir = File(cache.partialFile(job.id).parentFile, "merged")
        val output = job.audioOutput
        if (output != null) {
            try {
                if (output.splitId3) {
                    // stage() checks the current grant and validates the transfer, including cache identity.
                    val source = staged.files.singleOrNull()?.takeIf { it.name == "01.mp3" }
                        ?: throw EpubFailure("audio_invalid")
                    return processor.splitId3Chapters(source, output, dir, progress, validator::verifyMp3)
                }
                val titles = if (output.mp3ToAacBookMode == AudioSaveMode.M4B) staged.files.map { file ->
                    currentCoroutineContext().ensureActive()
                    chapterTitle(file) ?: throw EpubFailure("audio_chapter_title")
                } else emptyList()
                return processor.process(job.id, staged.owner, staged.files, staged.keys,
                    titles, output, dir, progress, validator::verifyMp3)
            } catch (e: EpubFailure) {
                if (output.splitId3 && e.code == "audio_chapters_missing_or_invalid")
                    throw EpubFailure("audio_id3_chapters_invalid").also { it.initCause(e) }
                if (output.target.aacBitrateBps != null && e.code == "audio_transcode")
                    throw EpubFailure("audio_aac_conversion").also { it.initCause(e) }
                throw e
            }
        }
        return processor.process(job.id, staged.owner, staged.files, staged.keys,
            AudioSaveMode.fromStored(job.mergeAudio, job.audioContainer),
            Mp3Encoding.fromStored(job.audioEncoding), dir, progress, validator::verifyMp3)
    }

    /** Bridge for a verified ZIP from the authorized staging route. No publication here.
     * Both extracted inputs and processor outputs are valid only inside consume. */
    suspend fun <T> withProcessedZip(job: ProviderDownloadRequest, staged: LitresStagedAudio,
        progress: suspend (EpubProgress) -> Unit, consume: suspend (ProcessedAudio, List<String?>) -> T): T =
        withContext(Dispatchers.IO) {
            if (!job.exportAuthorized) throw EpubFailure("consent")
            if (job.providerId != "litres" || job.bookKind != BookKind.AUDIO ||
                job.audioQuality != FoundationAudioExport.ZIP_VARIANT) throw EpubFailure("unavailable")
            val archive = staged.files.singleOrNull()?.takeIf { it.name == "01.zip" }
                ?: throw EpubFailure("audio_invalid")
            val selection = job.audioOutput ?: throw EpubFailure("audio_transcode_unsupported")
            val ctx = currentCoroutineContext()
            val jobDirectory = requireNotNull(cache.partialFile(job.id).parentFile)
            LitresAudioZip.withExtractedMp3(archive, jobDirectory, { ctx.ensureActive() }) { work, files ->
                val titles = files.map {
                    validator.verifyMp3(it) { ctx.ensureActive() }
                    chapterTitle(it)
                }
                val embeddedTitles = if (selection.mp3ToAacBookMode == AudioSaveMode.M4B)
                    titles.map { it ?: throw EpubFailure("audio_chapter_title") }
                else emptyList()
                val processingCache = AudioChapterCache(File(work, "cache"))
                processingCache.prepare(job.id, staged.owner, files.size)
                val result = try {
                    AudioProfileProcessor(processingCache, mp3Native).process(job.id, staged.owner, files,
                        files.map { it.name }, embeddedTitles, selection, File(work, "merged"), progress, validator::verifyMp3)
                } catch (e: EpubFailure) {
                    if (selection.mp3ToAacBookMode != null && e.code == "audio_transcode")
                        throw EpubFailure("audio_aac_conversion").also { it.initCause(e) }
                    throw e
                }
                ctx.ensureActive()
                consume(result, titles)
            }
        }

    /** Read actual track titles only from fully verified source MP3s. */
    private fun chapterTitle(file: File): String? {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.absolutePath)
            return reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()?.takeIf {
                it.isNotEmpty() && it.none(Char::isISOControl) && it.toByteArray(Charsets.UTF_8).size <= 255
            }
        } catch (_: RuntimeException) {
            return null
        } finally {
            reader.release()
        }
    }
}
