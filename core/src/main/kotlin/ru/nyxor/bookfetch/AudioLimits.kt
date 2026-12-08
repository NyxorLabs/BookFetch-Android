package ru.nyxor.bookfetch

/** Common local processing and storage bounds, not source access policy. */
object AudioLimits {
    const val MAX_CHAPTERS = 500
    // Compatibility bounds for callers that accept an explicit processing
    // budget; production has no fixed file or audiobook byte quota.
    const val MAX_CHAPTER_BYTES = Long.MAX_VALUE
    const val MAX_SOURCE_BYTES = Long.MAX_VALUE
    const val MAX_COVER_BYTES = 8L * 1024 * 1024
    const val MAX_METADATA_BYTES = 65536L
}
