package ru.nyxor.bookfetch.provider.litres

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ru.nyxor.bookfetch.provider.Acquisition
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookProvider
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.SearchPage
import ru.nyxor.bookfetch.provider.EbookFormat

internal object FoundationSearchProtocol {
    fun normalize(payload: JSONObject, offset: Int): SearchPage {
        val rows = payload.getJSONArray("data")
        val instances = JSONArray()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val type = row.getString("type")
            if (type !in setOf("text_book", "audiobook")) continue
            val art = row.getJSONObject("instance")
            instances.put(art)
        }
        // Same format classification and metadata contract as the personal library.
        val books = FoundationLibraryProtocol.normalize(JSONObject().put("data", instances)).books
        val pagination = payload.getJSONObject("extra").getJSONObject("pagination")
        require(pagination.has("next_offset"))
        val next = if (pagination.isNull("next_offset")) null else {
            val value = pagination.get("next_offset")
            require(value is Int && value > offset)
            value.toString()
        }
        // counters.all is the complete text_book + audiobook result count for
        // the observed request. Infer page size only from a consistent nonterminal offset.
        val total = (payload.optJSONObject("extra")?.optJSONObject("counters")
            ?.opt("all") as? Int)?.takeIf { it >= books.size }
        val step = next?.toIntOrNull()?.minus(offset)
            ?.takeIf { it > 0 && it == rows.length() }
        return SearchPage(books, next, totalItems = total, pageSize = step)
    }
}

/** Public search over Foundation API. No per-book HTML requests. */
internal class FoundationSearchCatalog(
    private val request: (String, Int) -> SearchPage =
        LitresFoundationAuth(LITRES_FOUNDATION_APP_ID)::search
) : BookProvider {
    private var exportAccount: FoundationAccount? = null

    constructor(account: FoundationAccount) : this() {
        exportAccount = account
    }

    override val id = "litres"
    override fun displayName(language: String) = if (language == "ru") "Литрес" else "LitRes"
    override val publicSearch = true
    override val maxLoadedSearchResults: Int? = null
    override val supportsSeriesFromBook get() = exportAccount != null
    override suspend fun seriesMemberships(bookId: String) = withContext(Dispatchers.IO) {
        val account = exportAccount ?: throw CatalogFailure("unavailable")
        account.seriesMemberships(bookId).memberships
    }
    override suspend fun seriesForBook(bookId: String, seriesId: String) = withContext(Dispatchers.IO) {
        val account = exportAccount ?: throw CatalogFailure("unavailable")
        account.seriesForBook(bookId,seriesId).contents
    }
    override val searchKinds = setOf(BookKind.TEXT, BookKind.AUDIO, BookKind.COMIC)
    override val supportsEbookFormats get() = exportAccount != null
    override val supportsOriginalComicFormats get() = exportAccount != null
    override val supportsAudioQualitySelection = false
    override val supportsAudioSourceVariants get() = exportAccount != null
    override fun acceptsAudioSourceVariant(id: String) = supportsAudioSourceVariants && id in FoundationAudioExport.variantIds
    override suspend fun audioSourceVariants(bookId: String) =
        withContext(Dispatchers.IO) {
            val account = exportAccount ?: throw CatalogFailure("unavailable")
            account.audioExport(bookId, discover = true).variants
        }
    override val downloadKinds get() = if (supportsEbookFormats) setOf(BookKind.TEXT, BookKind.AUDIO, BookKind.COMIC) else emptySet()
    override fun acceptsDownloadReference(book: BookReference) =
        book.providerId == id && book.kind in downloadKinds && book.id.matches(Regex("[1-9][0-9]{0,17}"))

    override suspend fun ebookFormats(bookId: String): List<EbookFormat> =
        withContext(Dispatchers.IO) {
            val account = exportAccount ?: throw CatalogFailure("unavailable")
            account.ebookExport(bookId).formats
        }
    override fun publicSourceUrl(book: BookReference) = FoundationLibraryProtocol.source(book)
    override fun publicCoverUrl(raw: String) = FoundationLibraryProtocol.cover(raw)

    override suspend fun search(query: String, cursor: String?): SearchPage {
        val text = query.trim()
        if (text.length !in 3..200) throw CatalogFailure("invalid")
        val offset = if (cursor == null) 0 else
            cursor.takeIf { it.matches(Regex("[1-9][0-9]{0,9}")) }?.toIntOrNull()
                ?: throw CatalogFailure("invalid")
        return withContext(Dispatchers.IO) { request(text, offset) }
    }

    override suspend fun acquisitions(bookId: String): List<Acquisition> =
        throw CatalogFailure("unavailable")
}
