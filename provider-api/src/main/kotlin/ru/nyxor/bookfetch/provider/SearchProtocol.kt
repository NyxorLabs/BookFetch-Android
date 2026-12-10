package ru.nyxor.bookfetch.provider

/** Source-neutral search categories. Capabilities distinguish server filtering
 * of the complete query from a host projection of loaded pages. */
enum class SearchType(private val kinds: Set<String>) {
    ALL(emptySet()),
    TEXT_ALL(setOf(BookKind.TEXT, BookKind.SERIAL)),
    TEXT(setOf(BookKind.TEXT)),
    AUDIO(setOf(BookKind.AUDIO)),
    COMIC(setOf(BookKind.COMIC)),
    SERIAL(setOf(BookKind.SERIAL)),
    SERIES(setOf(BookKind.SERIES)),
    AUTHOR(setOf(BookKind.AUTHOR)),
    NARRATOR(emptySet()),
    /** Text editions, including page-based comics; not a precise text-only count. */
    TEXT_AND_COMICS(setOf(BookKind.TEXT, BookKind.SERIAL, BookKind.COMIC)),
    /** A person result need not have an author role. */
    PERSON(setOf(BookKind.PERSON));

    fun matches(item: BookReference): Boolean = when(this) {
        AUTHOR -> item.kind==BookKind.AUTHOR ||
            (item.kind==BookKind.PERSON && PersonRole.AUTHOR in item.personRoles)
        NARRATOR -> item.kind==BookKind.PERSON && PersonRole.NARRATOR in item.personRoles
        PERSON -> item.kind in setOf(BookKind.PERSON,BookKind.AUTHOR)
        else -> this==ALL || item.kind in kinds
    }
}

/** Independent source capabilities; no remote parameter names or access grants. */
enum class SearchFilter {
    SUBSCRIPTION, PURCHASED, FREE, ABONEMENT,
    FORMAT_TEXT, FORMAT_AUDIO, LANGUAGE_RU, LANGUAGE_EN, HIGH_RATED, EXCLUSIVE
}

/** Source-reported facet state, not inferred from loaded results. */
data class SearchFacet(val selected: Boolean, val documentsCount: Int? = null)
enum class SearchSort { RELEVANCE, NEWEST, OLDEST, TITLE, AUTHOR, POPULARITY }

data class SearchCapabilities(
    val serverCategories: Set<SearchType> = setOf(SearchType.ALL),
    val filters: Set<SearchFilter> = emptySet(),
    val sorts: Set<SearchSort> = setOf(SearchSort.RELEVANCE),
    val pageSizeRange: IntRange? = null,
    val mutuallyExclusiveFilters: List<Set<SearchFilter>> = emptyList(),
    /** Explicitly supported projections of unfiltered pages; never server counts. */
    val localCategories: Set<SearchType> = emptySet(),
    /** Narrowest verified server category containing each local category.
     * Unspecified projections retain the existing ALL behavior. */
    val localCategoryBases: Map<SearchType,SearchType> = emptyMap()
) {
    fun supports(request: SearchRequest): Boolean =
        request.category in serverCategories &&
        filters.containsAll(request.filters) &&
        mutuallyExclusiveFilters.none { group -> request.filters.count { it in group } > 1 } &&
        request.sort in sorts &&
        (request.pageSize == null || pageSizeRange?.contains(request.pageSize) == true)

    /** Plan an explicitly declared local projection only when no server category
     * is available. All other options must still be supported, unchanged.
     * This is not a fallback after a rejected remote request. */
    fun requestForUnifiedSearch(request: SearchRequest): SearchRequest? {
        if (supports(request)) return request
        if (request.category in serverCategories || request.category !in localCategories) return null
        val base = localCategoryBases[request.category] ?: SearchType.ALL
        return request.copy(category=base).takeIf(::supports)
    }

    fun supportsUnifiedSearch(request: SearchRequest): Boolean =
        requestForUnifiedSearch(request)!=null
}

/** A cursor is opaque to the host and valid only for the same query/options. */
data class SearchRequest(
    val query: String,
    val category: SearchType = SearchType.ALL,
    val filters: Set<SearchFilter> = emptySet(),
    val sort: SearchSort = SearchSort.RELEVANCE,
    val cursor: String? = null,
    val pageSize: Int? = null
) {
    fun isLegacyCompatible(): Boolean =
        category == SearchType.ALL && filters.isEmpty() &&
        sort == SearchSort.RELEVANCE && pageSize == null
}

/** Counts refer to the current query, never to the locally loaded pages.
 * Null metadata means the source did not supply it; zero is a known value.
 * pageSize is the observed effective page size, not the requested preference. */
data class SearchResponse(
    val items: List<BookReference>,
    val nextCursor: String? = null,
    val totalCount: Int? = null,
    val categoryCounts: Map<SearchType, Int>? = null,
    val availableFilters: Set<SearchFilter>? = null,
    val pageSize: Int? = null,
    val filterFacets: Map<SearchFilter, SearchFacet>? = null
) {
    companion object {
        fun fromLegacy(page: SearchPage) = SearchResponse(
            items=page.books, nextCursor=page.nextCursor,
            totalCount=page.totalItems, pageSize=page.pageSize)
    }
}
