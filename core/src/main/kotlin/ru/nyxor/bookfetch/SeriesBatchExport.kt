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
            book.providerId==provider.id && BookKind.downloadable(book.kind) &&
                (book.providerId to book.id) !in queued &&
                (if(usesExactFormats(provider)) supported(provider,book) else provider.offersDownload(book))
        }.distinctBy { it.id }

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
