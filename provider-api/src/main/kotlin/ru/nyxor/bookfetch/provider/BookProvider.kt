package ru.nyxor.bookfetch.provider

/** Stable book categories, independent of remote identifier syntax. */
object BookKind {
    const val TEXT = "TextBook"
    const val AUDIO = "AudioBook"
    const val SERIAL = "TextSerial"
    const val COMIC = "ComicBook"
    const val SERIES = "Series"
    const val AUTHOR = "Author"
    const val PERSON = "Person"
    const val UNKNOWN = "unknown"
    fun downloadable(kind: String): Boolean = kind in setOf(TEXT, AUDIO, SERIAL, COMIC)
}

enum class PersonRole { AUTHOR, NARRATOR }
data class PersonCredit(val id: String,val role: PersonRole,val name: String?=null)
enum class PersonWorksMode { AUTHOR_TEXT, AUTHOR_SEARCH, NARRATOR_SEARCH }

data class SeriesReference(val id: String, val title: String, val position: Int? = null)

/** Optional catalog display metadata; not an account or access state. */
data class BookMetadata(
    val subtitle: String? = null,
    val languageCode: String? = null,
    val publicationDate: String? = null,
    val minimumAge: Int? = null,
    val annotation: String? = null,
    val topics: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val ratingAverage: Double? = null,
    val ratingCount: Int? = null,
    val writtenYear: Int? = null,
    val paperPages: Int? = null,
    val readersCount: Int? = null,
    val listenersCount: Int? = null
)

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
    val narrators: List<String> = emptyList(),
    val relatedSeries: List<SeriesReference> = emptyList(),
    val metadata: BookMetadata = BookMetadata(),
    /** Native series identity for collection search results, not an edition ID. */
    val seriesIdentity: SeriesReference? = null,
    /** Explicit catalog roles. A person ID is never a downloadable edition. */
    val personRoles: Set<PersonRole> = emptySet(),
    val personCredits: Set<PersonCredit> = emptySet()
)

/** Only source-reported identities can become navigation targets. */
fun BookReference.linkedPeople(): List<BookReference> =
    personCredits.filter { it.id.isNotBlank() && !it.name.isNullOrBlank() }
        .groupBy { it.id }.map { (id,credits) ->
            BookReference(providerId,id,requireNotNull(credits.first().name),
                kind=BookKind.PERSON,personRoles=credits.map { it.role }.toSet())
        }

data class PersonWorksPage(val books: List<BookReference>,val nextCursor: String?=null,
    val limited: Boolean=false)

data class SeriesContents(val books: List<BookReference>, val limited: Boolean = false,
    val nextCursor: String? = null, val totalItems: Int? = null)

data class SerialEpisode(val id: String, val position: Int, val title: String, val readable: Boolean?, val exportBlocked: Boolean = false)
data class SerialContents(val total: Int?, val readable: Boolean?, val episodes: List<SerialEpisode>)

/** Optional provider-reported total and observed page size; other providers may omit them. */
data class SearchPage(
    val books: List<BookReference>,
    val nextCursor: String? = null,
    val totalItems: Int? = null,
    val pageSize: Int? = null
)
data class Acquisition(val url: String, val mediaType: String, val fileName: String? = null)

/** Public source variant metadata, never a download grant or signed URL. */
data class AudioSourceVariant(val id: String, val chapters: Int, val bytes: Long,
    val durationSeconds: Long? = null) {
    /** Average container/file bitrate, including metadata overhead, not encoder settings. */
    val estimatedKbps: Long? get() {
        val duration = durationSeconds?.takeIf { it > 0 } ?: return null
        if (bytes <= 0) return null
        return kotlin.math.round(bytes.toDouble() / 125.0 / duration).toLong().takeIf { it > 0 }
    }
}

/** Read-only catalog metadata; membership is not an export grant. */
data class AccountLibrarySnapshot(
    val inProgress: List<BookReference>,
    val collection: List<BookReference>,
    val complete: Boolean
) {
    val books: List<BookReference> get()=(inProgress+collection).distinctBy { it.providerId to it.id }
}

/** Explicit source-supported library views, not synthetic completeness claims. */
enum class AccountLibraryView {
    OPENED, ADDED_TEXT, FINISHED_TEXT, TEXT, AUDIO, COMIC, SERIES
}
data class AccountLibraryPage(val books: List<BookReference>,
    val nextCursor: String?=null,val limited: Boolean=false)

interface BookProvider {
    val id: String
    fun displayName(language: String): String = id
    val supportsSearch: Boolean get() = true
    val publicSearch: Boolean get() = false
    val supportsAccountLibrary: Boolean get() = false
    suspend fun accountLibrary(): AccountLibrarySnapshot = throw CatalogFailure("unavailable")
    /** Optional traversal of available work types; series remain separate. */
    val supportsUnifiedAccountLibrary: Boolean get() = false
    suspend fun unifiedAccountLibrary(): AccountLibraryPage = throw CatalogFailure("unavailable")
    val accountLibraryViews: Set<AccountLibraryView> get() = emptySet()
    suspend fun accountLibraryPage(view: AccountLibraryView,cursor: String?=null): AccountLibraryPage =
        throw CatalogFailure("unavailable")
    /** Optional host accumulation limit; null retains explicit server-driven pagination. */
    val maxLoadedSearchResults: Int? get() = 500
    val supportsSeries: Boolean get() = false
    val supportsSeriesFromBook: Boolean get() = false
    val supportsSeriesById: Boolean get() = false
    val supportsSerial: Boolean get() = false
    /** Optional public works catalog, only for supported person roles. */
    fun supportsPersonWorks(person: BookReference): Boolean = false
    suspend fun personWorks(person: BookReference,cursor: String?=null): PersonWorksPage =
        throw CatalogFailure("unavailable")
    /** Explicit search-derived works views, never represented as a complete bibliography. */
    fun personWorksModes(person: BookReference): Set<PersonWorksMode> =
        if(supportsPersonWorks(person)) setOf(PersonWorksMode.AUTHOR_TEXT) else emptySet()
    suspend fun personWorks(person: BookReference,mode: PersonWorksMode,cursor: String?): PersonWorksPage {
        if(person.providerId!=id || mode !in personWorksModes(person)) throw CatalogFailure("unavailable")
        if(mode==PersonWorksMode.AUTHOR_TEXT) return personWorks(person,cursor)
        val role=if(mode==PersonWorksMode.AUTHOR_SEARCH) PersonRole.AUTHOR else PersonRole.NARRATOR
        val request=SearchRequest(person.title,if(role==PersonRole.NARRATOR) SearchType.AUDIO else SearchType.ALL,
            cursor=cursor)
        val result=search(request)
        val checked=validateBooks(result.items)
        val books=checked.filter { BookKind.downloadable(it.kind) &&
            (role!=PersonRole.NARRATOR || it.kind==BookKind.AUDIO) &&
            it.personCredits.any { credit -> credit.id==person.id && credit.role==role } }
        return PersonWorksPage(books,result.nextCursor,limited=true)
    }
    /** Categories returned by search, including non-downloadable collections. */
    val searchKinds: Set<String> get() = emptySet()
    val downloadKinds: Set<String> get() = emptySet()
    /** Whether the source offers more than one original audio quality. */
    val supportsAudioQualitySelection: Boolean get() = true
    val supportsNeroChapterExport: Boolean get() = false
    val supportsAudioSourceVariants: Boolean get() = false
    fun acceptsAudioSourceVariant(id: String): Boolean = false
    suspend fun audioSourceVariants(bookId: String): List<AudioSourceVariant> = throw CatalogFailure("unavailable")
    fun displayBookId(book: BookReference): String = book.id
    /** Validate a public catalog link before handing it to an external browser. */
    fun publicSourceUrl(book: BookReference): String? = null
    fun offersDownload(book: BookReference): Boolean =
        book.kind in downloadKinds && acceptsDownloadReference(book)
    /** Validate a public cover URL originating from this source. Unknown URLs are denied. */
    fun publicCoverUrl(raw: String): String? = null
    /** Source-specific identifier validation; not an entitlement or export permission check. */
    fun acceptsDownloadReference(book: BookReference): Boolean =
        book.providerId == id && book.id.isNotBlank() && BookKind.downloadable(book.kind)
    /** Server-side search options. Legacy providers advertise only unfiltered search. */
    val searchCapabilities: SearchCapabilities get() = SearchCapabilities()

    /** Temporary compatibility entry point, retained until providers are migrated. */
    suspend fun search(query: String, cursor: String? = null): SearchPage

    /** All new callers use the normalized request; providers translate it into their own API. */
    suspend fun search(request: SearchRequest): SearchResponse {
        if (!request.isLegacyCompatible()) throw CatalogFailure("unavailable")
        return SearchResponse.fromLegacy(search(request.query, request.cursor))
    }
    /** Opt-in to original ebook format discovery; URLs and session state stay in the provider. */
    val supportsEbookFormats: Boolean get() = false
    val supportsOriginalComicFormats: Boolean get() = false
    suspend fun ebookFormats(bookId: String): List<EbookFormat> = throw CatalogFailure("unavailable")
    suspend fun acquisitions(bookId: String): List<Acquisition>
    suspend fun series(bookId: String): SeriesContents = throw CatalogFailure("unavailable")
    suspend fun seriesMemberships(bookId: String): List<SeriesReference> = throw CatalogFailure("unavailable")
    suspend fun seriesForBook(bookId: String, seriesId: String): SeriesContents = throw CatalogFailure("unavailable")
    suspend fun seriesById(seriesId: String): SeriesContents = throw CatalogFailure("unavailable")
    /** Optional pagination for direct series discovery. Cursor is owned by the provider. */
    suspend fun seriesPage(seriesId: String,cursor: String?): SeriesContents =
        if(cursor==null) seriesById(seriesId) else throw CatalogFailure("unavailable")
    suspend fun serial(bookId: String): SerialContents = throw CatalogFailure("unavailable")
}

/** A provider may only return books from its own instance. */
fun BookProvider.validateBooks(books: List<BookReference>): List<BookReference> {
    if (books.any { it.providerId != id || it.id.isBlank() }) throw CatalogFailure("invalid")
    return books
}

class ProviderRegistry(providers: List<BookProvider> = emptyList()) {
    private val entries = providers.associateBy { it.id }
    init { require(entries.size == providers.size) { "Duplicate provider ID" } }
    fun get(id: String): BookProvider? = entries[id]
    fun all(): List<BookProvider> = entries.values.toList()
    fun searchable(): List<BookProvider> = all().filter { it.supportsSearch }
    fun coverUrl(providerId: String, raw: String?): String? = raw?.let { entries[providerId]?.publicCoverUrl(it) }
}
