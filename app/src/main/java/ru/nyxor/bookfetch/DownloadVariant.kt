package ru.nyxor.bookfetch

import ru.nyxor.bookfetch.provider.*

/** Same edition and same requested export parameters are one queue identity.
 * Legacy defaults normalize to their original output, with no row migration. */
internal data class DownloadVariant(val providerId: String,val bookId: String,val kind: String,
    val format: String,val quality: String?=null,val audioOutput: AudioSelection?=null) {
    companion object {
        fun of(row: DownloadJobEntity): DownloadVariant {
            val kind=row.bookKind
            return when(kind) {
                BookKind.AUDIO -> {
                    // An unreadable saved variant must not hide a valid action or prevent enqueue.
                    val output = runCatching { row.audioOutput() }.getOrNull()
                    DownloadVariant(row.providerId,row.bookId,kind,if (output == null) row.id else BookKind.AUDIO,
                        if(row.providerId=="litres") row.audioQuality else AudioQuality.fromStored(row.audioQuality).stored,
                        output)
                }
                BookKind.COMIC -> DownloadVariant(row.providerId,row.bookId,kind,
                    row.comicFormat ?: if(row.ebookFormat=="pdf") "pdf" else "cbz")
                else -> DownloadVariant(row.providerId,row.bookId,kind,row.ebookFormat ?: "epub")
            }
        }
        fun canChooseAnother(provider: BookProvider,book: BookReference): Boolean =
            provider.offersDownload(book) && when(book.kind) {
                BookKind.TEXT -> provider.supportsEbookFormats
                BookKind.AUDIO -> true
                BookKind.COMIC -> !provider.supportsOriginalComicFormats
                else -> false
            }
    }
}

/** Reuse the exact stored edition, not a title search or an old entitlement.
 * The provider and the normal export/transfer path must still validate access. */
internal fun savedAlternateReference(row: DownloadJobEntity,providers: ProviderRegistry): BookReference? {
    if(row.state!=QueueStates.COMPLETED) return null
    val provider=providers.get(row.providerId) ?: return null
    val book=BookReference(row.providerId,row.bookId,row.title,coverUrl=row.coverUrl,kind=row.bookKind)
    return book.takeIf { DownloadVariant.canChooseAnother(provider,it) }
}
