package ru.nyxor.bookfetch

/** Immutable transfer input, independent of Room entities and the queue state machine. */
data class ProviderDownloadRequest(
    val id: String,
    val providerId: String,
    val bookId: String,
    val title: String,
    val bookKind: String,
    val exportAuthorized: Boolean,
    val coverUrl: String?,
    val bytesDownloaded: Long,
    val chaptersDone: Int?,
    val chaptersTotal: Int?,
    val audioQuality: String?,
    val mergeAudio: Boolean,
    val audioContainer: String?,
    val audioEncoding: String?,
    val comicFormat: String?,
    val ebookFormat: String? = null,
    val audioOutput: AudioSelection? = null
)
