package ru.nyxor.bookfetch

import ru.nyxor.bookfetch.provider.*

/** Source-neutral orchestration. Providers alone own HTTP, session state, and
 * the conversion of native responses into SearchResponse. No fallback requests. */
object SearchEngine {
    suspend fun execute(provider: BookProvider, request: SearchRequest): SearchResponse =
        execute(provider, request, legacy = false)

    /** Temporary bridge for the existing single-source screen. The new
     * multi-source UI must use execute(), never this compatibility path. */
    suspend fun executeLegacy(provider: BookProvider, request: SearchRequest): SearchResponse =
        execute(provider, request, legacy = true)

    private suspend fun execute(provider: BookProvider, request: SearchRequest,
        legacy: Boolean): SearchResponse {
        val query=request.query.trim()
        if (query.isBlank() || query.length>200 ||
            request.cursor?.isBlank()==true || request.pageSize?.let { it<=0 }==true)
            throw CatalogFailure("invalid")
        val normalized=request.copy(query=query,filters=request.filters.toSet())
        if (!provider.supportsSearch || !provider.searchCapabilities.supports(normalized) ||
            (legacy && !normalized.isLegacyCompatible()))
            throw CatalogFailure("unavailable")
        val response=if (legacy)
            SearchResponse.fromLegacy(provider.search(normalized.query, normalized.cursor))
        else provider.search(normalized)
        val items=provider.validateBooks(response.items)
        if (items.any { !normalized.category.matches(it) })
            throw CatalogFailure("invalid")
        if (response.totalCount?.let { it<0 }==true ||
            response.categoryCounts?.values?.any { it<0 }==true ||
            response.pageSize?.let { it<=0 }==true ||
            response.availableFilters?.let { !provider.searchCapabilities.filters.containsAll(it) }==true ||
            response.filterFacets?.let { facets ->
                !provider.searchCapabilities.filters.containsAll(facets.keys) ||
                    facets.values.any { it.documentsCount?.let { count -> count < 0 } == true }
            }==true)
            throw CatalogFailure("invalid")
        return response.copy(
            items=items.toList(),
            nextCursor=response.nextCursor?.takeIf { it.isNotBlank() },
            categoryCounts=response.categoryCounts?.toMap(),
            availableFilters=response.availableFilters?.toSet(),
            filterFacets=response.filterFacets?.toMap())
    }
}
