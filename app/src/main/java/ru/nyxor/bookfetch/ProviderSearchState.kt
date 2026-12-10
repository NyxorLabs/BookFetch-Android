package ru.nyxor.bookfetch

import androidx.compose.runtime.*
import kotlinx.coroutines.Job
import androidx.compose.foundation.lazy.LazyListState

/** Retained by BookFetchApp while tabs enter and leave composition. Search and
 * batch enqueue work use the parent composition's scope, not the tab's scope.
 * Dialogs remain local to the visible screen. No result or token is persisted. */
internal class ProviderSearchState {
    val scroll = LazyListState()
    val catalogRoutes=mutableStateOf(emptyList<CatalogDetailRoute>())
    var results by mutableStateOf(SearchResults())
    var category by mutableStateOf(SearchCategory.ALL)
    fun effectiveCategory(searchKinds: Set<String>): SearchCategory =
        category.takeIf { it.supportedBy(searchKinds) } ?: SearchCategory.ALL
    var job: Job?=null
    val enqueueBusy=mutableStateOf<String?>(null)
    val batchBusy=mutableStateOf(false)
    val enqueueMessages=mutableStateMapOf<String,Int>()
    val seriesResults=mutableStateMapOf<String,Triple<Int,Int,Int>>()
}

/** Each provider owns its own result, cursor, category, scroll, and running request. */
internal class ProviderSearchSessions {
    private val sessions = mutableMapOf<String, ProviderSearchState>()
    fun forProvider(id: String): ProviderSearchState = sessions.getOrPut(id) { ProviderSearchState() }
}
