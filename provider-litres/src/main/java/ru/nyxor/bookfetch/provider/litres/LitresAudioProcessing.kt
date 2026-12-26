package ru.nyxor.bookfetch.provider.litres

import java.io.File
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
                return processor.process(job.id, staged.owner, staged.files, staged.keys,
                    output, dir, progress, validator::verifyMp3)
            } catch (e: EpubFailure) {
                if (output.isSingleMp3ToM4a && e.code == "audio_transcode")
                    throw EpubFailure("audio_aac_conversion").also { it.initCause(e) }
                throw e
            }
        }
        return processor.process(job.id, staged.owner, staged.files, staged.keys,
            AudioSaveMode.fromStored(job.mergeAudio, job.audioContainer),
            Mp3Encoding.fromStored(job.audioEncoding), dir, progress, validator::verifyMp3)
    }
}
