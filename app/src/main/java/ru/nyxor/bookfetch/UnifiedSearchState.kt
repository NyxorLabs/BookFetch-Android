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
    var filters by mutableStateOf(emptySet<SearchFilter>())
    var snapshot by mutableStateOf<MultiSearchState?>(null)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
    var savingSources by mutableStateOf(false)
    var settingsError by mutableStateOf(false)
    private var job: Job?=null
    val busy: Boolean get()=snapshot?.isLoading==true

    fun request(query: String)=SearchRequest(query.trim(),category,filters.toSet())

    fun changed(query: String, ids: Set<String>): Boolean =
        snapshot?.let { it.request != request(query) || it.selectedIds != ids } ?: false

    fun cancel() {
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
