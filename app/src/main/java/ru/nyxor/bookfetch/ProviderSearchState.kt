package ru.nyxor.bookfetch

import androidx.compose.runtime.*
import kotlinx.coroutines.Job
import androidx.compose.foundation.lazy.LazyListState
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.SearchPage

internal enum class SearchStatus { IDLE, LOADING, SUCCESS, CANCELLED, ERROR }

/** Local projection of loaded pages, never a request parameter. */
internal enum class SearchCategory(private val kinds: Set<String>) {
    ALL(emptySet()),
    TEXT_ALL(setOf(BookKind.TEXT,BookKind.SERIAL)),
    TEXT(setOf(BookKind.TEXT)),
    SERIAL(setOf(BookKind.SERIAL)),
    AUDIO(setOf(BookKind.AUDIO)),
    COMIC(setOf(BookKind.COMIC)),
    SERIES(setOf(BookKind.SERIES));

    fun matches(book: BookReference): Boolean = this == ALL || book.kind in kinds
    fun supportedBy(searchKinds: Set<String>): Boolean = this == ALL || searchKinds.containsAll(kinds)

    companion object {
        fun options(searchKinds: Set<String>): List<SearchCategory> =
            entries.filter { it.supportedBy(searchKinds) }
    }
}

/** One immutable search context; editing the input never re-labels its results. */
internal data class SearchResults(
    val activeQuery: String="",
    val books: List<BookReference> = emptyList(),
    val cursor: String?=null,
    val status: SearchStatus=SearchStatus.IDLE,
    val error: String?=null,
    val append: Boolean=false,
    val loadedPages: Int=0,
    val totalItems: Int?=null,
    val pageSize: Int?=null,
    val pageSizeInconsistent: Boolean=false,
    val maxLoadedResults: Int?=500,
    val seenCursors: Set<String> = emptySet()
) {
    /** Estimate from the observed page size; never derive from deduplicated book count. */
    val totalPages: Int? get() {
        val total = totalItems ?: return null
        if (loadedPages == 0) return null
        if (cursor == null && books.size >= total) return loadedPages
        val size = pageSize?.takeIf { it > 0 && !pageSizeInconsistent } ?: return null
        val estimate = ((total.toLong() + size - 1) / size).coerceAtLeast(1L).toInt()
        return estimate.takeIf { it >= loadedPages }
    }
    val isEmptySuccess: Boolean get()=status==SearchStatus.SUCCESS && books.isEmpty()
    fun visible(category: SearchCategory): List<BookReference> =
        if(category==SearchCategory.ALL) books else books.filter(category::matches)
    fun count(category: SearchCategory): Int =
        if(category==SearchCategory.ALL) books.size else books.count(category::matches)
    fun noCategoryMatches(category: SearchCategory): Boolean =
        category!=SearchCategory.ALL && books.isNotEmpty() && count(category)==0
    fun begin(input: String,more: Boolean, limit: Int?=500): SearchResults? {
        require(limit==null || limit>0)
        val term=input.trim()
        if(status==SearchStatus.LOADING || term.isBlank() || term.length>200) return null
        if(more) {
            if(term!=activeQuery || cursor==null || maxLoadedResults?.let { books.size>=it }==true) return null
            return copy(status=SearchStatus.LOADING,error=null,append=true)
        }
        return SearchResults(activeQuery=term,status=SearchStatus.LOADING,maxLoadedResults=limit)
    }
    fun complete(page: SearchPage): SearchResults {
        check(status==SearchStatus.LOADING)
        val unique=(if(append) books+page.books else page.books).distinctBy { it.providerId to it.id }
        val combined=maxLoadedResults?.let { unique.take(it) } ?: unique
        val used=if (append) seenCursors + listOfNotNull(cursor) else emptySet()
        val next=page.nextCursor?.takeIf { it.isNotBlank() && it !in used &&
            maxLoadedResults?.let { limit -> combined.size<limit }!=false }
        val count = (page.totalItems ?: if (append) totalItems else null)
            ?.takeIf { it >= combined.size }
        val observedSize = page.pageSize?.takeIf { it > 0 }
        val inconsistent = append && (pageSizeInconsistent ||
            (pageSize != null && observedSize != null && pageSize != observedSize))
        return copy(books=combined,cursor=next,status=SearchStatus.SUCCESS,error=null,append=false,
            loadedPages=if(append) loadedPages+1 else 1,
            totalItems=count,
            pageSize=observedSize ?: if(append) pageSize else null,
            pageSizeInconsistent=inconsistent,seenCursors=used)
    }
    fun cancel()=copy(status=SearchStatus.CANCELLED,error=null,append=false)
    fun fail(code: String)=copy(status=SearchStatus.ERROR,error=code,append=false)
}

/** Retained by BookFetchApp while tabs enter and leave composition. Search and
 * batch enqueue work use the parent composition's scope, not the tab's scope.
 * Dialogs remain local to the visible screen. No result or token is persisted. */
internal class ProviderSearchState {
    val scroll = LazyListState()
    var results by mutableStateOf(SearchResults())
    var category by mutableStateOf(SearchCategory.ALL)
    fun effectiveCategory(searchKinds: Set<String>): SearchCategory =
        category.takeIf { it.supportedBy(searchKinds) } ?: SearchCategory.ALL
    var job: Job?=null
    val enqueueBusy=mutableStateOf<String?>(null)
    val batchBusy=mutableStateOf(false)
    val enqueueMessages=mutableStateMapOf<String,Int>()
    val seriesResults=mutableStateMapOf<String,Pair<Int,Int>>()
}

/** Each provider owns its own result, cursor, category, scroll, and running request. */
internal class ProviderSearchSessions {
    private val sessions = mutableMapOf<String, ProviderSearchState>()
    fun forProvider(id: String): ProviderSearchState = sessions.getOrPut(id) { ProviderSearchState() }
}
