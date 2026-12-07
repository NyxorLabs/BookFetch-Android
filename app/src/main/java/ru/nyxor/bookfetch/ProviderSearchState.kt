package ru.nyxor.bookfetch

import androidx.compose.runtime.*
import kotlinx.coroutines.Job
import androidx.compose.foundation.lazy.LazyListState
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.SearchPage

internal enum class SearchStatus { IDLE, LOADING, SUCCESS, CANCELLED, ERROR }

/** One immutable search context; editing the input never re-labels its results. */
internal data class SearchResults(
    val activeQuery: String="",
    val books: List<BookReference> = emptyList(),
    val cursor: String?=null,
    val status: SearchStatus=SearchStatus.IDLE,
    val error: String?=null,
    val append: Boolean=false
) {
    val isEmptySuccess: Boolean get()=status==SearchStatus.SUCCESS && books.isEmpty()
    fun begin(input: String,more: Boolean): SearchResults? {
        val term=input.trim()
        if(status==SearchStatus.LOADING || term.isBlank() || term.length>200) return null
        if(more) {
            if(term!=activeQuery || cursor==null || books.size>=500) return null
            return copy(status=SearchStatus.LOADING,error=null,append=true)
        }
        return SearchResults(activeQuery=term,status=SearchStatus.LOADING)
    }
    fun complete(page: SearchPage): SearchResults {
        check(status==SearchStatus.LOADING)
        val combined=(if(append) books+page.books else page.books).distinctBy { it.providerId to it.id }.take(500)
        val next=page.nextCursor?.takeIf { it.isNotBlank() && it!=cursor && combined.size<500 }
        return copy(books=combined,cursor=next,status=SearchStatus.SUCCESS,error=null,append=false)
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
    var job: Job?=null
    val enqueueBusy=mutableStateOf<String?>(null)
    val batchBusy=mutableStateOf(false)
    val enqueueMessages=mutableStateMapOf<String,Int>()
    val seriesResults=mutableStateMapOf<String,Pair<Int,Int>>()
}

/** Each provider owns its own result, cursor, scroll, and running request. */
internal class ProviderSearchSessions {
    private val sessions = mutableMapOf<String, ProviderSearchState>()
    fun forProvider(id: String): ProviderSearchState = sessions.getOrPut(id) { ProviderSearchState() }
}
