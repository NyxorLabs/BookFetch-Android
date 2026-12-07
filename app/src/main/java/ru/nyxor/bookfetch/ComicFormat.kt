package ru.nyxor.bookfetch

/** null in older rows means the original CBZ default. */
internal enum class ComicFormat(val stored: String) {
    CBZ("cbz"), PDF("pdf");
    val label: String get() = name
    companion object {
        fun fromStored(value: String?): ComicFormat = when(value) {
            null, "cbz" -> CBZ
            "pdf" -> PDF
            else -> throw EpubFailure("pdf_invalid")
        }
    }
}
