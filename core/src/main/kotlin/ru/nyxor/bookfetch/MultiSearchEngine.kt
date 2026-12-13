package ru.nyxor.bookfetch

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import ru.nyxor.bookfetch.provider.*

/** An identity token, unique for each source/page attempt. Never sent to a provider. */
class SearchTicket internal constructor()

data class SourceSearchState(
    val results: SearchResults,
    val pending: SearchTicket? = null
)

sealed interface SourceSearchOutcome {
    data class Page(val response: SearchResponse): SourceSearchOutcome
    data class Failed(val code: String): SourceSearchOutcome
    data object Cancelled: SourceSearchOutcome
}

data class SourceSearchUpdate internal constructor(
    val providerId: String,
    val ticket: SearchTicket,
    val outcome: SourceSearchOutcome
)

/** Immutable snapshot, one result/cursor per selected provider. The caller collects
 * updates sequentially in its own scope; late responses cannot modify a newer attempt. */
data class MultiSearchState internal constructor(
    val request: SearchRequest,
    val sources: Map<String,SourceSearchState>
) {
    val selectedIds: Set<String> get() = sources.keys.toSet()
    val isLoading: Boolean get() = sources.values.any { it.pending != null }
    val books: List<BookReference> get() = visible()

    /** Local projection is determined by the frozen provider request, not the
     * current capabilities or mutable UI selection. */
    fun isLocalProjection(providerId: String): Boolean =
        sources[providerId]?.results?.activeRequest?.let {
            it.category!=request.category
        } == true

    /** Rank loaded results across sources against the frozen submitted query.
     * Keep each source's original order within equal relevance tiers and retain
     * distinct editions, raw pages, and independent cursors. */
    fun visible(providerId: String? = null): List<BookReference> =
        if (providerId == null) UnifiedResultRanking.merge(request.query, sources.keys.map { visible(it) })
        else sources[providerId]?.results?.books.orEmpty().let { books ->
            if (isLocalProjection(providerId)) books.filter(request.category::matches) else books
        }

    /** Unknown if any selected provider is locally projected or lacks a server total. */
    val totalCount: Long? get() {
        if (sources.isEmpty() || sources.any { (id,source) ->
            isLocalProjection(id) || source.results.loadedPages == 0 || source.results.totalItems == null
        }) return null
        return sources.values.sumOf { requireNotNull(it.results.totalItems).toLong() }
    }

    fun apply(update: SourceSearchUpdate): MultiSearchState {
        val current=sources[update.providerId] ?: return this
        if (current.pending !== update.ticket) return this
        val next=when(val outcome=update.outcome) {
            is SourceSearchOutcome.Page -> current.results.complete(outcome.response)
            is SourceSearchOutcome.Failed -> current.results.fail(outcome.code)
            SourceSearchOutcome.Cancelled -> current.results.cancel()
        }
        return copy(sources=sources + (update.providerId to SourceSearchState(next)))
    }

    /** Pair this with cancelling the relevant collecting coroutine(s).
     * Invalidates tickets immediately, including any already-buffered events. */
    fun cancel(providerIds: Set<String> = selectedIds): MultiSearchState =
        copy(sources=sources.mapValues { (id,source) ->
            if (id in providerIds && source.pending != null)
                SourceSearchState(source.results.cancel())
            else source
        })
}

internal data class SearchTask(
    val provider: BookProvider,
    val request: SearchRequest,
    val ticket: SearchTicket
)

/** Cold flow: collect once per batch in the owner's scope. Each source emits
 * independently; cancellation propagates through structured concurrency. */
class MultiSearchBatch internal constructor(
    val state: MultiSearchState,
    private val tasks: List<SearchTask>
) {
    val providerIds: Set<String> get() = tasks.mapTo(linkedSetOf()) { it.provider.id }

    fun updates(): Flow<SourceSearchUpdate> = channelFlow {
        for (task in tasks) launch(Dispatchers.IO) {
            val outcome=try {
                SourceSearchOutcome.Page(SearchEngine.execute(task.provider,task.request))
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                SourceSearchOutcome.Cancelled
            } catch (e: CatalogFailure) {
                SourceSearchOutcome.Failed(e.code)
            } catch (_: Exception) {
                SourceSearchOutcome.Failed("invalid")
            }
            send(SourceSearchUpdate(task.provider.id,task.ticket,outcome))
        }
    }
}

/** No source-specific wire parameters or silent fallback after rejection.
 * A declared local projection has its own frozen broader provider request.
 * Cursors never cross sources or requests. */
object MultiSearchEngine {
    fun start(registry: ProviderRegistry, selectedIds: Set<String>, request: SearchRequest): MultiSearchBatch {
        val query=request.query.trim()
        if (selectedIds.isEmpty() || query.isBlank() || query.length>200 ||
            request.cursor!=null || request.pageSize?.let { it<=0 }==true)
            throw CatalogFailure("invalid")
        val normalized=request.copy(query=query,filters=request.filters.toSet())
        val sources=linkedMapOf<String,SourceSearchState>()
        val tasks=mutableListOf<SearchTask>()
        for (provider in registry.searchable().filter { it.id in selectedIds }) {
            val providerRequest=provider.searchCapabilities.requestForUnifiedSearch(normalized) ?: normalized
            val pending=SearchResults().begin(providerRequest,false,provider.maxLoadedSearchResults)
                ?: throw CatalogFailure("invalid")
            val ticket=SearchTicket()
            sources[provider.id]=SourceSearchState(pending,ticket)
            tasks.add(SearchTask(provider,pending.pendingRequest(),ticket))
        }
        if (sources.keys!=selectedIds) throw CatalogFailure("unavailable")
        return MultiSearchBatch(MultiSearchState(normalized,sources.toMap()),tasks.toList())
    }

    /** Page one or more successful sources. Failed sources require explicit retry. */
    fun more(registry: ProviderRegistry, state: MultiSearchState,
        providerIds: Set<String> = state.selectedIds): MultiSearchBatch =
        prepare(registry,state,providerIds,retry=false)

    /** Retry only failed/cancelled attempts; preserve earlier successful pages. */
    fun retry(registry: ProviderRegistry, state: MultiSearchState,
        providerIds: Set<String> = state.selectedIds): MultiSearchBatch =
        prepare(registry,state,providerIds,retry=true)

    private fun prepare(registry: ProviderRegistry,state: MultiSearchState,
        providerIds: Set<String>,retry: Boolean): MultiSearchBatch {
        if (!state.selectedIds.containsAll(providerIds)) throw CatalogFailure("invalid")
        val updated=state.sources.toMutableMap()
        val tasks=mutableListOf<SearchTask>()
        for ((id,source) in state.sources) {
            if (id !in providerIds || source.pending!=null) continue
            val old=source.results
            if (retry && old.status !in setOf(SearchStatus.ERROR,SearchStatus.CANCELLED)) continue
            if (!retry && (old.status!=SearchStatus.SUCCESS || old.cursor==null)) continue
            val provider=registry.get(id)
            if (provider==null || !provider.supportsSearch) {
                updated[id]=SourceSearchState(old.fail("unavailable"))
                continue
            }
            val providerRequest=old.activeRequest ?: state.request
            // The mapping is fixed for this search. A changed capability cannot
            // silently reinterpret a cursor from a different provider request.
            if (provider.searchCapabilities.requestForUnifiedSearch(state.request)!=providerRequest) {
                updated[id]=SourceSearchState(old.fail("unavailable"))
                continue
            }
            val append=old.loadedPages>0
            val pending=old.begin(providerRequest,append,provider.maxLoadedSearchResults) ?: continue
            val ticket=SearchTicket()
            updated[id]=SourceSearchState(pending,ticket)
            tasks.add(SearchTask(provider,pending.pendingRequest(),ticket))
        }
        return MultiSearchBatch(state.copy(sources=updated.toMap()),tasks.toList())
    }
}
