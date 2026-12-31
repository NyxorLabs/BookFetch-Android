package ru.nyxor.bookfetch

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

internal val DownloadJobEntity.transcodeStageLabel: Int get() =
    if (isM4aChapters) R.string.audio_aac_stage else R.string.audio_transcode_stage

internal val DownloadJobEntity.transcodeProgressLabel: Int get() =
    if (isM4aChapters) R.string.audio_aac_progress else R.string.audio_transcode_progress

@Composable
internal fun id3M4aLabel(output: AudioSelection) =
    stringResource(R.string.audio_id3_m4a_chapters, requireNotNull(output.m4aChapterBitrate) / 1000)

@Composable
internal fun audioJobOutputLabel(job: DownloadJobEntity): String {
    val output = runCatching { job.audioOutput() }.getOrNull()
    if (output?.splitNero == true) return output.m4aChapterBitrate?.let {
        stringResource(R.string.audio_nero_m4a, it / 1000)
    } ?: stringResource(R.string.audio_nero_mp3)
    if (output?.splitId3 == true) return if (output.m4aChapterBitrate != null) id3M4aLabel(output)
        else stringResource(R.string.audio_id3_chapters)
    val rate = output?.m4aChapterBitrate
    return if (rate != null) stringResource(R.string.audio_m4a_chapters_bitrate, rate / 1000)
    else stringResource(audioSaveModeLabel(AudioSaveMode.fromStored(job.mergeAudio, job.audioContainer)))
}

internal fun audioSaveModeLabel(mode: AudioSaveMode): Int = when(mode) {
    AudioSaveMode.CHAPTERS -> R.string.audio_separate
    AudioSaveMode.M4A -> R.string.audio_merge_option
    AudioSaveMode.M4B -> R.string.audio_merge_m4b
    AudioSaveMode.MP3_CHAPTERS -> R.string.audio_mp3_chapters
    AudioSaveMode.MP3_BOOK -> R.string.audio_mp3_book
}
