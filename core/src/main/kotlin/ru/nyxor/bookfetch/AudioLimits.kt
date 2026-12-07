package ru.nyxor.bookfetch

/** Common local processing and storage bounds, not source access policy. */
object AudioLimits {
    const val MAX_CHAPTERS = 500
    const val MAX_CHAPTER_BYTES = 512L * 1024 * 1024
    const val MAX_SOURCE_BYTES = 4L * 1024 * 1024 * 1024
    const val MAX_COVER_BYTES = 8L * 1024 * 1024
    const val MAX_METADATA_BYTES = 65536L
}
