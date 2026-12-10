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
import ru.nyxor.bookfetch.provider.SeriesContents
import ru.nyxor.bookfetch.provider.EbookFormat
import ru.nyxor.bookfetch.provider.SearchType
import ru.nyxor.bookfetch.provider.SearchFilter
import ru.nyxor.bookfetch.provider.SearchFacet
import ru.nyxor.bookfetch.provider.SearchCapabilities
import ru.nyxor.bookfetch.provider.SearchRequest
import ru.nyxor.bookfetch.provider.SearchResponse
import ru.nyxor.bookfetch.provider.SeriesReference
import ru.nyxor.bookfetch.provider.PersonRole
import ru.nyxor.bookfetch.provider.PersonWorksMode
import ru.nyxor.bookfetch.provider.AccountLibrarySnapshot
import ru.nyxor.bookfetch.provider.validateBooks

internal object FoundationSearchProtocol {
    private val wireTypes = linkedMapOf(
        SearchType.TEXT_AND_COMICS to "text_book",
        SearchType.AUDIO to "audiobook",
        SearchType.PERSON to "person",
        SearchType.SERIES to "series"
    )
    private val wireFilters = linkedMapOf(
        SearchFilter.FORMAT_TEXT to ("art_types" to "text_book"),
        SearchFilter.FORMAT_AUDIO to ("art_types" to "audiobook"),
        SearchFilter.LANGUAGE_RU to ("languages" to "ru"),
        SearchFilter.LANGUAGE_EN to ("languages" to "en"),
        SearchFilter.HIGH_RATED to ("only_high_rated" to "true"),
        SearchFilter.EXCLUSIVE to ("only_litres_exclusives" to "true")
    )
    val capabilities = SearchCapabilities(
        serverCategories = setOf(SearchType.ALL) + wireTypes.keys,
        localCategories = setOf(SearchType.TEXT,SearchType.COMIC,SearchType.AUTHOR,SearchType.NARRATOR),
        localCategoryBases = mapOf(SearchType.TEXT to SearchType.TEXT_AND_COMICS,
            SearchType.COMIC to SearchType.TEXT_AND_COMICS,
            SearchType.AUTHOR to SearchType.PERSON,SearchType.NARRATOR to SearchType.PERSON),
        filters = wireFilters.keys.toSet(),
        mutuallyExclusiveFilters = listOf(
            setOf(SearchFilter.FORMAT_TEXT, SearchFilter.FORMAT_AUDIO),
            setOf(SearchFilter.LANGUAGE_RU, SearchFilter.LANGUAGE_EN)
        )
    )

    fun parameters(request: SearchRequest): List<Pair<String,String>> {
        if (!capabilities.supports(request)) throw CatalogFailure("unavailable")
        val types = if (request.category == SearchType.ALL) wireTypes.values.toList()
            else listOf(wireTypes.getValue(request.category))
        return types.map { "types" to it } +
            wireFilters.filterKeys { it in request.filters }.values.toList()
    }

    private fun clean(raw: Any?): String? = (raw as? String)
        ?.filterNot { it.isISOControl() }?.trim()?.takeIf { it.isNotBlank() }

    private fun count(raw: Any?): Int? = (raw as? Int)?.takeIf { it >= 0 }

    private fun entity(type: String, row: JSONObject): BookReference {
        val rawId = row.get("id")
        require(rawId is Int || rawId is Long)
        val nativeId = rawId.toString()
        require(nativeId.matches(Regex("[1-9][0-9]{0,17}")))
        val person = type == "person"
        val title = clean(row.get(if (person) "full_name" else "name"))
            ?: throw IllegalArgumentException("Invalid entity title")
        // The native art, person and series ID spaces may overlap. Non-art
        // IDs are namespaced; they cannot enter the numeric export path.
        val top=row.optJSONArray("top_arts")
        val cover=if(person) null else (0 until (top?.length() ?: 0)).firstNotNullOfOrNull { i ->
            clean(top?.optJSONObject(i)?.opt("cover_url"))?.let(FoundationLibraryProtocol::cover)
        }
        val people=row.optJSONArray("authors")
        val authors=if(person) emptyList() else (0 until (people?.length() ?: 0)).mapNotNull { i ->
            clean(people?.optJSONObject(i)?.opt("full_name"))
        }.distinct()
        return BookReference("litres", "$type:$nativeId", title,authors=authors,coverUrl=cover,
            kind = if (person) BookKind.PERSON else BookKind.SERIES,
            itemCount = count(row.opt("arts_count")),
            seriesIdentity = if (person) null else SeriesReference(nativeId,title),
            personRoles = if(!person) emptySet() else when(row.opt("role")) {
                "author" -> setOf(PersonRole.AUTHOR)
                "reader" -> setOf(PersonRole.NARRATOR)
                else -> emptySet()
            })
    }

    private fun facets(extra: JSONObject): Map<SearchFilter,SearchFacet>? {
        val rows = extra.optJSONArray("facets") ?: return null
        val found = linkedMapOf<SearchFilter,SearchFacet>()
        for (i in 0 until rows.length()) {
            val facet = rows.getJSONObject(i)
            val name = facet.opt("name") as? String ?: continue
            if (wireFilters.values.none { it.first == name }) continue
            val data = facet.getJSONArray("data")
            for (j in 0 until data.length()) {
                val option = data.getJSONObject(j)
                val value = option.opt("value") as? String ?: continue
                val filter = wireFilters.entries.firstOrNull { it.value == (name to value) }?.key
                    ?: continue
                val selected = option.get("is_selected")
                require(selected is Boolean)
                val normalized = SearchFacet(selected, count(option.opt("documents_count")))
                require(found.put(filter, normalized) == null)
            }
        }
        return found
    }

    fun normalizeUnified(payload: JSONObject, offset: Int, request: SearchRequest): SearchResponse {
        val types = parameters(request).filter { it.first == "types" }.map { it.second }.toSet()
        val rows = payload.getJSONArray("data")
        val items = linkedMapOf<String,BookReference>()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val type = row.getString("type")
            require(type in types)
            val instance = row.getJSONObject("instance")
            val item = when (type) {
                "text_book", "audiobook" -> {
                    val art = FoundationLibraryProtocol.normalize(
                        JSONObject().put("data", JSONArray().put(instance))).books.single()
                    require(wireTypes.entries.first { it.value == type }.key.matches(art))
                    art
                }
                "person", "series" -> entity(type, instance)
                else -> throw IllegalArgumentException("Invalid search type")
            }
            items.putIfAbsent(item.id, item)
        }
        val extra = payload.getJSONObject("extra")
        val pagination = extra.getJSONObject("pagination")
        require(pagination.has("next_offset"))
        val next = if (pagination.isNull("next_offset")) null else {
            val value = pagination.get("next_offset")
            require(value is Int && value > offset)
            value.toString()
        }
        val counters = extra.optJSONObject("counters")
        val total = count(counters?.opt("all"))?.takeIf { it >= items.size }
        val counts = counters?.let { source ->
            buildMap {
                wireTypes.forEach { (category, wire) ->
                    count(source.opt(wire))?.let { put(category,it) }
                }
                // all is scoped to the requested types, not always all four.
                if (request.category == SearchType.ALL && total != null) put(SearchType.ALL,total)
            }
        }
        val reportedFacets = facets(extra)
        // Do not silently report an unconfirmed filter as active. A filtered
        // request with absent or mismatched selection metadata fails closed.
        val selected = reportedFacets?.filterValues { it.selected }?.keys.orEmpty()
        require(selected == request.filters)
        val size = next?.toIntOrNull()?.minus(offset)
            ?.takeIf { it > 0 && it == rows.length() }
        return SearchResponse(items.values.toList(), next, total, counts,
            reportedFacets?.keys?.toSet(), size, reportedFacets)
    }

    // Legacy text/audio UI remains on its original request until SEARCH-UI-001.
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
internal class FoundationSearchCatalog private constructor(
    private val request: (String, Int) -> SearchPage,
    private val unifiedRequest: (SearchRequest, Int) -> SearchResponse,
    private val directSeriesRequest: ((String,Int)->SeriesContents)? = null
) : BookProvider {
    private var exportAccount: FoundationAccount? = null

    constructor(client: LitresFoundationAuth) : this(client::search, client::search,client::seriesById)
    constructor() : this(LitresFoundationAuth(LITRES_FOUNDATION_APP_ID))
    constructor(request: (String, Int) -> SearchPage) : this(request, { _, _ ->
        throw CatalogFailure("unavailable")
    })

    constructor(account: FoundationAccount) : this() {
        exportAccount = account
    }

    override val id = "litres"
    override fun displayName(language: String) = if (language == "ru") "Литрес" else "LitRes"
    override val publicSearch = true
    override val supportsAccountLibrary get()=exportAccount!=null
    override suspend fun accountLibrary(): AccountLibrarySnapshot = withContext(Dispatchers.IO) {
        val account=exportAccount ?: throw CatalogFailure("unavailable")
        when(val result=account.library(FoundationLibraryQuery.FIRST_PAGE)) {
            is FoundationLibraryResult.Loaded -> AccountLibrarySnapshot(
                validateBooks(result.library.inProgress.books).distinctBy { it.id },
                validateBooks(result.library.library.books).distinctBy { it.id },
                result.library.complete)
            FoundationLibraryResult.NoSession -> throw CatalogFailure("auth")
            FoundationLibraryResult.StorageFailure -> throw CatalogFailure("storage")
            is FoundationLibraryResult.Refused -> throw CatalogFailure(when(val reason=result.reason) {
                FoundationAuthResult.TransportFailure -> "network"
                FoundationAuthResult.ChallengeRequired -> "challenge"
                FoundationAuthResult.ConfigurationRequired -> "unavailable"
                is FoundationAuthResult.Rejected -> when(reason.status) {
                    401 -> "auth"
                    403 -> "denied"
                    429 -> "rate"
                    else -> "invalid"
                }
                else -> "invalid"
            })
        }
    }
    override val maxLoadedSearchResults: Int? = null
    override fun personWorksModes(person: BookReference): Set<PersonWorksMode> {
        if(person.providerId!=id || person.kind!=BookKind.PERSON ||
            !person.id.matches(Regex("person:[1-9][0-9]{0,17}"))) return emptySet()
        return buildSet {
            if(PersonRole.AUTHOR in person.personRoles) add(PersonWorksMode.AUTHOR_SEARCH)
            if(PersonRole.NARRATOR in person.personRoles) add(PersonWorksMode.NARRATOR_SEARCH)
        }
    }
    override val supportsSeriesById get() = directSeriesRequest!=null
    override suspend fun seriesById(seriesId: String): SeriesContents = seriesPage(seriesId,null)
    override suspend fun seriesPage(seriesId: String,cursor: String?): SeriesContents = withContext(Dispatchers.IO) {
        val load=directSeriesRequest ?: throw CatalogFailure("unavailable")
        val offset=if(cursor==null) 0 else cursor.toIntOrNull()?.takeIf {
            it>0 && it.toString()==cursor && it%FoundationSeriesProtocol.PAGE_SIZE==0
        } ?: throw CatalogFailure("invalid")
        load(seriesId,offset)
    }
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

    override val searchCapabilities = FoundationSearchProtocol.capabilities

    private fun offset(cursor: String?): Int = if (cursor == null) 0 else
        cursor.takeIf { it.matches(Regex("[1-9][0-9]{0,9}")) }?.toIntOrNull()
            ?: throw CatalogFailure("invalid")

    override suspend fun search(query: String, cursor: String?): SearchPage {
        val text = query.trim()
        if (text.length !in 3..200) throw CatalogFailure("invalid")
        val start = offset(cursor)
        return withContext(Dispatchers.IO) { request(text, start) }
    }

    override suspend fun search(request: SearchRequest): SearchResponse {
        val text = request.query.trim()
        if (text.length !in 3..200) throw CatalogFailure("invalid")
        if (!searchCapabilities.supports(request)) throw CatalogFailure("unavailable")
        val start = offset(request.cursor)
        return withContext(Dispatchers.IO) { unifiedRequest(request.copy(query = text), start) }
    }

    override suspend fun acquisitions(bookId: String): List<Acquisition> =
        throw CatalogFailure("unavailable")
}
