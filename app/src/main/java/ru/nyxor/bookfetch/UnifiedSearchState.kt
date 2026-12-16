package ru.nyxor.bookfetch

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import ru.nyxor.bookfetch.provider.*

/** A missing preference or a build with no matching saved sources uses all installed sources.
 * Removed providers never participate in a request. No implicit write to settings. */
internal fun effectiveSearchSources(saved: Set<String>?, sources: List<BookProvider>): Set<String> {
    val installed=sources.mapTo(linkedSetOf()) { it.id }
    return installed.filterTo(linkedSetOf()) { it in saved.orEmpty() }.ifEmpty { installed }
}

/** Only unfiltered, server-reported counts for the same query and one source.
 * Never sum incompatible or unknown counts from multiple providers. */
internal fun unifiedCategoryCounts(snapshot: MultiSearchState?,query: String,ids: Set<String>): Map<SearchType,Int> {
    val active=snapshot ?: return emptyMap()
    if(ids.size!=1 || active.selectedIds!=ids || active.request.query!=query.trim() ||
        active.request.filters.isNotEmpty()) return emptyMap()
    val id=ids.single()
    val results=active.sources[id]?.results ?: return emptyMap()
    if(active.isLocalProjection(id) || results.status!=SearchStatus.SUCCESS || results.loadedPages==0)
        return emptyMap()
    return results.categoryCounts.orEmpty().filterKeys {
        it!=SearchType.ALL || active.request.category==SearchType.ALL
    }
}

internal fun unifiedBookKey(book: BookReference): String =
    "${book.providerId.length}:${book.providerId}${book.id}"

internal fun toggleUnifiedFilter(current: Set<SearchFilter>, option: SearchFilter,
    capabilities: List<SearchCapabilities>): Set<SearchFilter> {
    if (option in current) return current-option
    val conflicts=capabilities.flatMap { it.mutuallyExclusiveFilters }
        .filter { option in it }.flatten().toSet()
    return (current-conflicts)+option
}

/** One UI owner, frozen request and independent provider tickets. Retained
 * outside disposable tab content; only source preferences are persisted. */
internal class UnifiedSearchSession {
    val actions=ProviderSearchState()
    var category by mutableStateOf(SearchType.ALL)
    val filters: Set<SearchFilter> get() = snapshot?.request?.filters.orEmpty()
    var snapshot by mutableStateOf<MultiSearchState?>(null)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
    var savingSources by mutableStateOf(false)
    var settingsError by mutableStateOf(false)
    private var job: Job?=null
    internal data class FooterRequest(val sources: Set<String>,val retry: Boolean)
    private var footerRequest by mutableStateOf<FooterRequest?>(null)
    val busy: Boolean get()=snapshot?.isLoading==true
    val pendingFooter: FooterRequest? get()=footerRequest?.takeIf { busy }

    /** A new search starts unfiltered; refinements belong to the submitted request. */
    fun request(query: String)=SearchRequest(query.trim(),category)

    fun changed(query: String, ids: Set<String>): Boolean =
        snapshot?.let { it.request.copy(filters=emptySet()) != request(query) || it.selectedIds != ids } ?: false

    fun canRefine(registry: ProviderRegistry, options: Set<SearchFilter>): Boolean {
        val active=snapshot ?: return false
        if(busy || savingSources || active.sources.values.none { it.results.loadedPages>0 }) return false
        val request=active.request.copy(filters=options.toSet())
        return active.selectedIds.any { registry.get(it)?.searchCapabilities?.supportsUnifiedSearch(request)==true }
    }

    /** Refine the exact submitted query/category/selection; never a draft input.
     * New tickets and first pages are issued for the new filter combination. */
    fun refine(registry: ProviderRegistry, options: Set<SearchFilter>, scope: CoroutineScope,
        onPage: suspend (List<BookReference>)->Unit = {}): Boolean {
        val active=snapshot ?: return false
        if (!canRefine(registry,options) || active.request.filters==options) return false
        val batch=try { MultiSearchEngine.start(registry,active.selectedIds,active.request.copy(filters=options.toSet())) }
        catch(e: CatalogFailure) { failure=e.code;return false }
        cancel()
        collect(batch,scope,onPage)
        return true
    }

    fun cancel() {
        footerRequest=null
        snapshot=snapshot?.cancel()
        job?.cancel()
        job=null
    }

    fun clear() {
        cancel()
        snapshot=null
        failure=null
    }

    fun start(registry: ProviderRegistry, ids: Set<String>, query: String,
        scope: CoroutineScope, onPage: suspend (List<BookReference>)->Unit = {}) {
        val batch=try { MultiSearchEngine.start(registry,ids,request(query)) }
        catch (e: CatalogFailure) { failure=e.code;return }
        cancel()
        collect(batch,scope,onPage)
    }

    fun more(registry: ProviderRegistry, ids: Set<String>, query: String, sourceIds: Set<String>,
        retry: Boolean, scope: CoroutineScope, onPage: suspend (List<BookReference>)->Unit = {}) {
        val current=snapshot ?: return
        if (busy || changed(query,ids)) return
        val batch=try {
            if (retry) MultiSearchEngine.retry(registry,current,sourceIds)
            else MultiSearchEngine.more(registry,current,sourceIds)
        } catch (e: CatalogFailure) { failure=e.code;return }
        footerRequest=FooterRequest(sourceIds.toSet(),retry)
        collect(batch,scope,onPage)
    }

    private fun collect(batch: MultiSearchBatch, scope: CoroutineScope,
        onPage: suspend (List<BookReference>)->Unit) {
        snapshot=batch.state
        failure=null
        job=scope.launch(start=CoroutineStart.UNDISPATCHED) {
            batch.updates().collect { update ->
                val before=snapshot ?: return@collect
                val after=before.apply(update)
                if (before === after) return@collect
                snapshot=after
                if(!after.isLoading) footerRequest=null
                val page=update.outcome as? SourceSearchOutcome.Page
                if (page!=null) {
                    try { onPage(page.response.items) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* optional cover backfill */ }
                }
            }
        }
    }
}
