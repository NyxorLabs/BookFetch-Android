package ru.nyxor.bookfetch

import ru.nyxor.bookfetch.provider.*

data class SeriesExportChoice(val ebookFormat: EbookFormat?,val audioVariant: String?)
data class SeriesBatchResult(val added: Int,val skipped: Int,val failures: List<Pair<String,String>>)

object SeriesBatchExport {
    /** Use exact source-format discovery whenever the provider exposes it. */
    fun usesExactFormats(provider: BookProvider): Boolean =
        provider.supportsEbookFormats || provider.supportsOriginalComicFormats || provider.supportsAudioSourceVariants

    fun eligiblePersonWorks(provider: BookProvider,visible: List<BookReference>,
        queued: Set<Pair<String,String>>): List<BookReference> =
        visible.filter { book ->
            eligible(provider,book,queued,usesExactFormats(provider))
        }.distinctBy { it.id }

    /** Existing edition is selectable only when this batch workflow can
     * request an alternative variant. Exact duplicate insertion is still
     * decided atomically by the queue, not by the visible list. */
    fun eligible(provider: BookProvider,book: BookReference,
        queued: Set<Pair<String,String>>,exact: Boolean): Boolean {
        if(book.providerId!=provider.id || !BookKind.downloadable(book.kind)) return false
        if(exact) {
            if(!supported(provider,book)) return false
        } else {
            if(!provider.offersDownload(book)) return false
            // The native dialog cannot supply an exact source format/variant.
            if(when(book.kind) {
                BookKind.TEXT -> provider.supportsEbookFormats
                BookKind.AUDIO -> provider.supportsAudioSourceVariants
                BookKind.COMIC -> provider.supportsOriginalComicFormats
                else -> false
            }) return false
        }
        if((book.providerId to book.id) !in queued) return true
        return when(book.kind) {
            BookKind.TEXT -> exact && provider.supportsEbookFormats
            BookKind.AUDIO -> true
            BookKind.COMIC -> !exact && !provider.supportsOriginalComicFormats
            else -> false
        }
    }

    fun supported(provider: BookProvider,book: BookReference): Boolean =
        book.providerId==provider.id && provider.offersDownload(book) && when(book.kind) {
            BookKind.TEXT -> provider.supportsEbookFormats
            BookKind.COMIC -> provider.supportsOriginalComicFormats
            BookKind.AUDIO -> provider.supportsAudioSourceVariants
            else -> false
        }

    /** Exact choice only. Discovery is per edition; transfer still obtains a fresh grant. */
    suspend fun resolve(provider: BookProvider,book: BookReference,
        text: EbookFormat, audio: String): SeriesExportChoice {
        if(!supported(provider,book)) throw CatalogFailure("unavailable")
        return when(book.kind) {
            BookKind.TEXT,BookKind.COMIC -> {
                val format=if(book.kind==BookKind.COMIC) EbookFormat.PDF else text
                if(book.kind==BookKind.TEXT && format==EbookFormat.PDF ||
                    format !in provider.ebookFormats(book.id)) throw CatalogFailure("unavailable")
                SeriesExportChoice(format,null)
            }
            BookKind.AUDIO -> {
                if(!provider.acceptsAudioSourceVariant(audio) ||
                    provider.audioSourceVariants(book.id).none {
                        it.id==audio && it.bytes>0 && it.chapters>0
                    }) throw CatalogFailure("unavailable")
                SeriesExportChoice(null,audio)
            }
            else -> throw CatalogFailure("unavailable")
        }
    }
}
