package ru.nyxor.bookfetch

import ru.nyxor.bookfetch.provider.BookKind

/** The action describes the work, not the source or a negotiated file format. */
internal fun bookDownloadActionLabel(kind: String): Int = when(kind) {
    BookKind.AUDIO -> R.string.audio_download
    BookKind.COMIC -> R.string.comic_download
    else -> R.string.ebook_download_book
}
