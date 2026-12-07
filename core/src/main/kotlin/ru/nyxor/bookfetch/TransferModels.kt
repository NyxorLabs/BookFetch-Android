package ru.nyxor.bookfetch

/** Shared transfer progress and durable output reference. Legacy names kept for compatibility. */
data class EpubProgress(val stage: String, val bytes: Long = 0, val total: Long? = null,
    val chaptersDone: Int? = null, val chaptersTotal: Int? = null,
    val chapterBytes: Long? = null, val chapterTotalBytes: Long? = null, val coverUrl: String? = null, val currentChapter: Int? = null,
    val transcodeChapterPermille: Int? = null, val transcodeStartedAtMs: Long? = null, val transcodeAudioMs: Long? = null,
    val transcodeReusedChapters: Int? = null)
data class SavedEpub(val uri: String, val bytes: Long, val warning: String? = null)

data class AudioCacheProgress(val bytes: Long, val chaptersDone: Int, val chaptersTotal: Int)
