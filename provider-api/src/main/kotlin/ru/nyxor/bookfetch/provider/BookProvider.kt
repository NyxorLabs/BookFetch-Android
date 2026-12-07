package ru.nyxor.bookfetch.provider

/** Stable book categories, independent of remote identifier syntax. */
object BookKind {
    const val TEXT = "TextBook"
    const val AUDIO = "AudioBook"
    const val SERIAL = "TextSerial"
    const val COMIC = "ComicBook"
    const val SERIES = "Series"
    const val UNKNOWN = "unknown"
    fun downloadable(kind: String): Boolean = kind in setOf(TEXT, AUDIO, SERIAL, COMIC)
}

data class BookReference(
    val providerId: String,
    val id: String,
    val title: String,
    val authors: List<String> = emptyList(),
    val coverUrl: String? = null,
    val kind: String = "unknown",
    val sourceUrl: String? = null,
    val position: String? = null,
    val itemCount: Int? = null,
    val publisher: String? = null,
    val translators: List<String> = emptyList(),
    val narrators: List<String> = emptyList()
)

data class SeriesContents(val books: List<BookReference>, val limited: Boolean = false)

data class SerialEpisode(val id: String, val position: Int, val title: String, val readable: Boolean?, val exportBlocked: Boolean = false)
data class SerialContents(val total: Int?, val readable: Boolean?, val episodes: List<SerialEpisode>)

data class SearchPage(val books: List<BookReference>, val nextCursor: String? = null)
data class Acquisition(val url: String, val mediaType: String, val fileName: String? = null)

interface BookProvider {
    val id: String
    /** Validate a public cover URL originating from this source. Unknown URLs are denied. */
    fun publicCoverUrl(raw: String): String? = null
    /** Source-specific identifier validation; not an entitlement or export permission check. */
    fun acceptsDownloadReference(book: BookReference): Boolean =
        book.providerId == id && book.id.isNotBlank() && BookKind.downloadable(book.kind)
    suspend fun search(query: String, cursor: String? = null): SearchPage
    suspend fun acquisitions(bookId: String): List<Acquisition>
    suspend fun series(bookId: String): SeriesContents = throw CatalogFailure("unavailable")
    suspend fun serial(bookId: String): SerialContents = throw CatalogFailure("unavailable")
}

class ProviderRegistry(providers: List<BookProvider> = emptyList()) {
    private val entries = providers.associateBy { it.id }
    init { require(entries.size == providers.size) { "Duplicate provider ID" } }
    fun get(id: String): BookProvider? = entries[id]
    fun all(): List<BookProvider> = entries.values.toList()
    fun coverUrl(providerId: String, raw: String?): String? = raw?.let { entries[providerId]?.publicCoverUrl(it) }
}
