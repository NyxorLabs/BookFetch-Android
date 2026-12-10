package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import ru.nyxor.bookfetch.provider.*

internal fun unifiedCategoryLabel(type: SearchType): Int = when(type) {
    SearchType.ALL -> R.string.search_category_all
    SearchType.TEXT_ALL -> R.string.search_category_text_serial
    SearchType.TEXT -> R.string.search_category_short_books
    SearchType.AUDIO -> R.string.search_category_audio
    SearchType.COMIC -> R.string.search_category_comic
    SearchType.SERIAL -> R.string.search_category_short_serial
    SearchType.SERIES -> R.string.search_category_series
    SearchType.AUTHOR -> R.string.search_category_author
    SearchType.NARRATOR -> R.string.search_category_narrator
    SearchType.TEXT_AND_COMICS -> R.string.search_category_text_comics
    SearchType.PERSON -> R.string.search_category_person
}

private fun filterLabel(filter: SearchFilter): Int = when(filter) {
    SearchFilter.FORMAT_TEXT -> R.string.search_filter_text
    SearchFilter.FORMAT_AUDIO -> R.string.search_filter_audio
    SearchFilter.LANGUAGE_RU -> R.string.russian
    SearchFilter.LANGUAGE_EN -> R.string.search_language_en
    SearchFilter.HIGH_RATED -> R.string.search_filter_rating
    SearchFilter.EXCLUSIVE -> R.string.search_filter_exclusive
    SearchFilter.FREE -> R.string.search_filter_free
    SearchFilter.SUBSCRIPTION -> R.string.search_filter_subscription
    SearchFilter.PURCHASED -> R.string.search_filter_purchased
    SearchFilter.ABONEMENT -> R.string.search_filter_abonement
}

/** Every category remains visible; long labels and large fonts wrap naturally. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchCategoryChips(categories: Set<SearchType>, selected: SearchType,
    counts: Map<SearchType,Int>, enabled: Boolean, onSelect: (SearchType)->Unit) {
    val order=listOf(SearchType.ALL,SearchType.TEXT,SearchType.AUDIO,SearchType.COMIC,
        SearchType.SERIAL,SearchType.SERIES,SearchType.AUTHOR,SearchType.NARRATOR,
        SearchType.PERSON,SearchType.TEXT_ALL)
    FlowRow(modifier=Modifier.fillMaxWidth().testTag("search-category"),
        horizontalArrangement=Arrangement.spacedBy(6.dp),
        verticalArrangement=Arrangement.spacedBy(0.dp)) {
        order.filter { it in categories }.forEach { type ->
            key(type) {
                val label=stringResource(unifiedCategoryLabel(type))
                FilterChip(selected=selected==type,enabled=enabled,onClick={onSelect(type)},
                    label={Text(counts[type]?.let { stringResource(R.string.search_category_count,label,it) } ?: label)},
                    modifier=Modifier.testTag("multi-category-"+type.name))
            }
        }
    }
}

@Composable
private fun SearchCheckRow(label: String, checked: Boolean, enabled: Boolean=true,
    modifier: Modifier=Modifier, details: String?=null,onToggle: ()->Unit) {
    Row(modifier.fillMaxWidth().heightIn(min=48.dp)
        .toggleable(value=checked,enabled=enabled,role=Role.Checkbox,onValueChange={onToggle()})
        .padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
        Checkbox(checked=checked,onCheckedChange=null,enabled=enabled)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(label)
            details?.let { Text(it,style=MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
internal fun UnifiedSearchHeader(session: UnifiedSearchSession, registry: ProviderRegistry,
    sources: List<BookProvider>, selectedIds: Set<String>, query: String,onQueryChange: (String)->Unit,
    scope: CoroutineScope, onSelectSources: suspend (Set<String>)->Unit, sourceOpenError: Boolean,
    onReset: ()->Unit,onPage: suspend (List<BookReference>)->Unit) {
    val language=LocalConfiguration.current.locales[0].language
    val selected=sources.filter { it.id in selectedIds }
    val caps=selected.map { it.searchCapabilities }
    val snapshot=session.snapshot
    val changed=session.changed(query,selectedIds)
    val request=session.request(query)
    val supported=selected.filter { it.searchCapabilities.supportsUnifiedSearch(request) }
    val localSources=supported.filter {
        it.searchCapabilities.requestForUnifiedSearch(request)?.category!=request.category
    }
    val disabled=session.busy || session.savingSources
    // TEXT_AND_COMICS is a transport category, not a user-facing choice.
    val categories=(caps.flatMap { it.serverCategories+it.localCategories } + session.category + SearchType.ALL)
        .toSet()-SearchType.TEXT_AND_COMICS
    val activeProviders=registry.all().filter { it.id in snapshot?.selectedIds.orEmpty() }
    val activeCaps=activeProviders.map { it.searchCapabilities }
    val activeRequest=snapshot?.request
    // Filter controls are scoped to the submitted search, not its editable draft.
    val filters=(activeCaps.flatMap { it.filters } + session.filters).toSet()
    val canOpenFilters=!disabled && snapshot?.sources?.values?.any { it.results.loadedPages>0 }==true
    var choosingSources by remember { mutableStateOf(false) }
    var draftSources by remember { mutableStateOf(emptySet<String>()) }
    var choosingFilters by remember { mutableStateOf(false) }
    var draftFilters by remember { mutableStateOf(emptySet<SearchFilter>()) }

    fun submit() {
        if (disabled || query.isBlank() || supported.isEmpty()) return
        onReset()
        session.start(registry,selectedIds,query,scope,onPage)
    }

    if (choosingSources) AlertDialog(
        onDismissRequest={choosingSources=false},
        title={Text(stringResource(R.string.search_sources_title))},
        text={Column(Modifier.verticalScroll(rememberScrollState())) {
            sources.forEach { source ->
                SearchCheckRow(source.displayName(language),source.id in draftSources,
                    modifier=Modifier.testTag("multi-source-"+source.id)) {
                    draftSources=if (source.id in draftSources) draftSources-source.id else draftSources+source.id
                }
            }
        }},
        confirmButton={TextButton(enabled=draftSources.isNotEmpty(),onClick={
            val value=draftSources.toSet()
            choosingSources=false
            if (value != selectedIds) {
                session.savingSources=true
                session.settingsError=false
                scope.launch {
                    try { onSelectSources(value) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { session.settingsError=true }
                    finally { session.savingSources=false }
                }
            }
        },modifier=Modifier.testTag("multi-sources-apply")) { Text(stringResource(R.string.search_apply)) }},
        dismissButton={TextButton(onClick={choosingSources=false}) { Text(stringResource(R.string.search_cancel_action)) }})

    if (choosingFilters && activeRequest!=null) AlertDialog(
        onDismissRequest={choosingFilters=false},
        title={Text(stringResource(R.string.search_result_filters))},
        text={Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.search_results_for,activeRequest.query),style=MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.search_refine_note),style=MaterialTheme.typography.bodySmall)
            SearchFilter.entries.filter { it in filters }.forEach { option ->
                val details=snapshot?.sources?.mapNotNull { (id,state) ->
                    val facet=state.results.filterFacets?.get(option) ?: return@mapNotNull null
                    val name=registry.get(id)?.displayName(language) ?: id
                    val selectedLabel=stringResource(if(facet.selected) R.string.search_server_selected else R.string.search_server_not_selected)
                    listOfNotNull(name,selectedLabel,facet.documentsCount?.toString()).joinToString(" · ")
                }?.joinToString("\n")?.takeIf { it.isNotBlank() }
                SearchCheckRow(stringResource(filterLabel(option)),option in draftFilters,
                    modifier=Modifier.testTag("multi-filter-"+option.name),details=details) {
                    draftFilters=toggleUnifiedFilter(draftFilters,option,activeCaps)
                }
            }
            TextButton(onClick={draftFilters=emptySet()}) { Text(stringResource(R.string.search_filters_reset)) }
            val unsupported=activeProviders.filterNot {
                it.searchCapabilities.supportsUnifiedSearch(activeRequest.copy(filters=draftFilters))
            }
            if(unsupported.isNotEmpty()) Text(stringResource(R.string.search_unsupported_sources,
                unsupported.joinToString(", ") { it.displayName(language) }),
                color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
        }},
        confirmButton={TextButton(enabled=session.canRefine(registry,draftFilters),
            onClick={
                choosingFilters=false
                if(session.refine(registry,draftFilters,scope,onPage)) onReset()
            },modifier=Modifier.testTag("multi-filters-apply")) { Text(stringResource(R.string.search_apply)) }},
        dismissButton={TextButton(onClick={choosingFilters=false}) { Text(stringResource(R.string.search_cancel_action)) }})

    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
        TextButton(onClick={draftSources=selectedIds.toSet();choosingSources=true},
            enabled=!disabled,modifier=Modifier.testTag("multi-sources"),
            contentPadding=PaddingValues(horizontal=4.dp,vertical=0.dp)) {
            Text(stringResource(R.string.search_sources_title)+": "+selected.joinToString(", ") { it.displayName(language) })
            Icon(Icons.Default.KeyboardArrowDown,contentDescription=null)
        }
        OutlinedTextField(value=query,onValueChange={onQueryChange(it.take(200))},
            label={Text(stringResource(R.string.search_hint))},modifier=Modifier.fillMaxWidth().testTag("search-query"),
            singleLine=true,enabled=!disabled,keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
            keyboardActions=KeyboardActions(onSearch={submit()}),trailingIcon={
                if(query.isNotEmpty() || snapshot!=null) IconButton(enabled=!disabled,onClick={
                    onQueryChange("");session.clear();onReset()
                }) { Icon(Icons.Default.Clear,contentDescription=stringResource(R.string.search_clear)) }
            })
        Text(stringResource(R.string.search_choose_category),style=MaterialTheme.typography.labelMedium)
        SearchCategoryChips(categories,session.category,
            unifiedCategoryCounts(snapshot,query,selectedIds),!disabled) { session.category=it }
        if(localSources.isNotEmpty()) Text(stringResource(R.string.search_local_sources,
            localSources.joinToString(", ") { it.displayName(language) }),style=MaterialTheme.typography.bodySmall)
        if (supported.size != selected.size) {
            val unsupported=selected.filterNot { it in supported }.joinToString(", ") { it.displayName(language) }
            Text(stringResource(R.string.search_unsupported_sources,unsupported),
                color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
            if (supported.isEmpty()) TextButton(enabled=!disabled,onClick={
                session.category=SearchType.ALL
            }) { Text(stringResource(R.string.search_options_reset)) }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(onClick={submit()},enabled=!disabled && query.isNotBlank() && supported.isNotEmpty(),
                modifier=Modifier.testTag("search-submit")) { Text(stringResource(R.string.search)) }
            if (session.busy) OutlinedButton(onClick={session.cancel()}) { Text(stringResource(R.string.search_cancel_action)) }
        }
        if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (session.settingsError) Text(stringResource(R.string.settings_error),color=MaterialTheme.colorScheme.error)
        if (sourceOpenError || session.failure!=null) Text(stringResource(R.string.search_failed),color=MaterialTheme.colorScheme.error)
        snapshot?.let { active ->
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(stringResource(R.string.search_results_for,active.request.query),
                    modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                if(filters.isNotEmpty()) TextButton(enabled=canOpenFilters,onClick={
                    draftFilters=active.request.filters.toSet()
                    choosingFilters=true
                },modifier=Modifier.testTag("multi-filters")) {
                    Text(stringResource(R.string.search_filters_title)+
                        if(active.request.filters.isEmpty()) "" else " ("+active.request.filters.size+")")
                }
            }
            val filterText=active.request.filters.sortedBy { it.ordinal }.map { stringResource(filterLabel(it)) }.joinToString(", ")
            Text(listOf(stringResource(unifiedCategoryLabel(active.request.category)),filterText)
                .filter { it.isNotBlank() }.joinToString(" · "),style=MaterialTheme.typography.bodySmall)
            if (changed) Text(stringResource(R.string.search_options_changed),style=MaterialTheme.typography.bodySmall)
            if (active.books.isEmpty() && active.sources.values.all {
                it.results.status==SearchStatus.SUCCESS && it.results.cursor==null
            }) Text(stringResource(if(active.selectedIds.any(active::isLocalProjection))
                R.string.search_category_no_matches else R.string.search_no_results))
            active.sources.forEach { (id,source) ->
                val sourceProvider=registry.get(id)
                val projected=active.isLocalProjection(id)
                SourceSearchStatusText(sourceProvider?.displayName(language) ?: id,source.results,
                    sourceProvider?.searchCapabilities?.supportsUnifiedSearch(active.request)==false,
                    if(projected) active.visible(id).size else null)
                if(projected && source.results.loadedPages>0 && active.visible(id).isEmpty()) {
                    if(source.results.cursor!=null) Text(stringResource(R.string.search_category_next_hint),
                        style=MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun SourceSearchStatusText(name: String, results: SearchResults, unsupported: Boolean, projectedCount: Int?) {
    val status=when (results.status) {
        SearchStatus.IDLE -> R.string.search_source_idle
        SearchStatus.LOADING -> R.string.search_source_loading
        SearchStatus.SUCCESS -> R.string.search_source_success
        SearchStatus.CANCELLED -> R.string.search_cancelled
        SearchStatus.ERROR -> if(unsupported) R.string.search_source_unsupported else when(results.error) {
            "network" -> R.string.search_network
            "rate" -> R.string.search_rate
            else -> R.string.search_failed
        }
    }
    val summary=if(results.loadedPages>0) {
        val total=results.totalItems
        if(projectedCount!=null) stringResource(R.string.search_category_loaded,projectedCount,results.books.size)
        else if(total!=null) stringResource(R.string.search_compact_count,results.books.size,total)
        else stringResource(R.string.search_multi_loaded,results.books.size)
    } else null
    val statusText=if(results.status==SearchStatus.SUCCESS && summary!=null) null else stringResource(status)
    Text(listOfNotNull(name,summary,statusText).joinToString(" · "),style=MaterialTheme.typography.bodySmall,
        color=if(results.status==SearchStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun UnifiedSearchFooter(session: UnifiedSearchSession,registry: ProviderRegistry,
    selectedIds: Set<String>,query: String,scope: CoroutineScope,
    onPage: suspend (List<BookReference>)->Unit) {
    val snapshot=session.snapshot ?: return
    val language=LocalConfiguration.current.locales[0].language
    val enabled=!session.busy && !session.savingSources && !session.changed(query,selectedIds)
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        val moreIds=snapshot.sources.filter { (_,source) ->
            source.results.status==SearchStatus.SUCCESS && source.results.cursor!=null
        }.keys
        if(moreIds.isNotEmpty()) OutlinedButton(enabled=enabled,modifier=Modifier.fillMaxWidth()
            .testTag("multi-next-all"),onClick={
                session.more(registry,selectedIds,query,moreIds,false,scope,onPage)
            }) { Text(stringResource(R.string.series_load_more)) }
        snapshot.sources.forEach { (id,source) ->
            val provider=registry.get(id) ?: return@forEach
            val retry=source.results.status in setOf(SearchStatus.ERROR,SearchStatus.CANCELLED) &&
                provider.searchCapabilities.supportsUnifiedSearch(snapshot.request)
            if(retry) OutlinedButton(enabled=enabled,modifier=Modifier.fillMaxWidth()
                .testTag("multi-next-"+id),onClick={
                    session.more(registry,selectedIds,query,setOf(id),true,scope,onPage)
                }) { Text(stringResource(R.string.search_retry_source,provider.displayName(language))) }
        }
    }
}
