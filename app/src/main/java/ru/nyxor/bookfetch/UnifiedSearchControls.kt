package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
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

/** Every category remains visible; long labels and large fonts wrap naturally. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchCategoryChips(categories: Set<SearchType>, selected: SearchType,
    counts: Map<SearchType,Int>, enabled: Boolean,
    extra: (@Composable () -> Unit)? = null, onSelect: (SearchType)->Unit) {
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
        extra?.invoke()
    }
}

/** Keep frequent types and the current selection visible; never drop a supported type. */
@Composable
internal fun CompactSearchCategoryChips(categories: Set<SearchType>, selected: SearchType,
    counts: Map<SearchType,Int>, enabled: Boolean, onSelect: (SearchType)->Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val quick = setOf(SearchType.ALL, SearchType.TEXT, SearchType.AUDIO, SearchType.COMIC, selected)
    val hasAdditional = categories.any { it !in quick }
    val visible = if (expanded) categories else categories.intersect(quick)
    SearchCategoryChips(visible, selected, counts, enabled,
        extra = if (hasAdditional) {
            {
                AssistChip(onClick = { expanded = !expanded }, enabled = enabled,
                    label = { Text(stringResource(if (expanded) R.string.search_types_less else R.string.search_types_all)) },
                    trailingIcon = { Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null) },
                    modifier = Modifier.testTag("search-types-toggle"))
            }
        } else null, onSelect = onSelect)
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
    var choosingSources by remember { mutableStateOf(false) }
    var draftSources by remember { mutableStateOf(emptySet<String>()) }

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

    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
        TextButton(onClick={draftSources=selectedIds.toSet();choosingSources=true},
            enabled=!disabled,modifier=Modifier.testTag("multi-sources"),
            contentPadding=PaddingValues(horizontal=4.dp,vertical=0.dp)) {
            Text(stringResource(R.string.search_sources_title)+": "+selected.joinToString(", ") { it.displayName(language) })
            Icon(Icons.Default.KeyboardArrowDown,contentDescription=null)
        }
        val canSubmit = !disabled && query.isNotBlank() && supported.isNotEmpty()
        val field: @Composable (Modifier) -> Unit = { fieldModifier ->
            OutlinedTextField(value=query,onValueChange={onQueryChange(it.take(200))},
                label={Text(stringResource(R.string.search_hint))},modifier=fieldModifier.testTag("search-query"),
                singleLine=true,enabled=!disabled,keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                keyboardActions=KeyboardActions(onSearch={submit()}),trailingIcon={
                    if(query.isNotEmpty() || snapshot!=null) IconButton(enabled=!disabled,onClick={
                        onQueryChange("");session.clear();onReset()
                    }) { Icon(Icons.Default.Clear,contentDescription=stringResource(R.string.search_clear)) }
                })
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 340.dp && LocalDensity.current.fontScale < 1.3f) {
                Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    field(Modifier.weight(1f))
                    FilledIconButton(onClick={submit()},enabled=canSubmit,
                        modifier=Modifier.size(48.dp).testTag("search-submit")) {
                        Icon(Icons.Default.Search,contentDescription=stringResource(R.string.search))
                    }
                }
            } else Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                field(Modifier.fillMaxWidth())
                Button(onClick={submit()},enabled=canSubmit,
                    modifier=Modifier.testTag("search-submit")) { Text(stringResource(R.string.search)) }
            }
        }
        CompactSearchCategoryChips(categories,session.category,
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
        if (session.busy && session.pendingFooter == null) {
            OutlinedButton(onClick={session.cancel()}) { Text(stringResource(R.string.search_cancel_action)) }
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (session.settingsError) Text(stringResource(R.string.settings_error),color=MaterialTheme.colorScheme.error)
        if (sourceOpenError || session.failure!=null) Text(stringResource(R.string.search_failed),color=MaterialTheme.colorScheme.error)
        snapshot?.let { active ->
            HorizontalDivider()
            Text(stringResource(R.string.search_results_for,active.request.query),
                style=MaterialTheme.typography.titleSmall)
            Text(stringResource(unifiedCategoryLabel(active.request.category)),
                style=MaterialTheme.typography.bodySmall)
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
                    if(projected) active.visible(id).size else null,
                    modifier=Modifier.testTag("multi-header-status-"+id))
                if(projected && source.results.loadedPages>0 && active.visible(id).isEmpty()) {
                    if(source.results.cursor!=null) Text(stringResource(R.string.search_category_next_hint),
                        style=MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun SourceSearchStatusText(name: String, results: SearchResults, unsupported: Boolean, projectedCount: Int?,
    modifier: Modifier=Modifier) {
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
    Text(listOfNotNull(name,summary,statusText).joinToString(" · "),modifier=modifier,
        style=MaterialTheme.typography.bodySmall,
        color=if(results.status==SearchStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Keep page progress in the viewport when any source inserts results above the footer. */
@Composable
internal fun UnifiedSearchPendingPage(session: UnifiedSearchSession, registry: ProviderRegistry) {
    val pending = session.pendingFooter ?: return
    val language = LocalConfiguration.current.locales[0].language
    val retrySource = pending.sources.singleOrNull()?.let(registry::get)?.takeIf { pending.retry }
    val label = if (retrySource == null) stringResource(R.string.search_loading_more)
        else stringResource(R.string.search_retrying_source, retrySource.displayName(language))
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier.weight(1f).testTag("multi-page-progress")
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                    progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(Modifier.size(18.dp).clearAndSetSemantics {}, strokeWidth = 2.dp)
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
        TextButton(
            onClick = session::cancel,
            modifier = Modifier.widthIn(max = 144.dp).heightIn(min = 48.dp).testTag("multi-next-cancel")
        ) {
            Text(stringResource(R.string.search_cancel_request))
        }
    }
}

@Composable
internal fun UnifiedSearchFooter(session: UnifiedSearchSession,registry: ProviderRegistry,
    selectedIds: Set<String>,query: String,scope: CoroutineScope,
    onPage: suspend (List<BookReference>)->Unit, onPageClick: ()->Unit = {}) {
    val snapshot=session.snapshot ?: return
    val language=LocalConfiguration.current.locales[0].language
    val enabled=!session.busy && !session.savingSources && !session.changed(query,selectedIds)
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        val pending=session.pendingFooter
        val paging=pending?.retry==false
        val moreIds=snapshot.sources.filter { (_,source) ->
            source.results.status==SearchStatus.SUCCESS && source.results.cursor!=null
        }.keys
        // Keep the initiating control composed while the source changes to LOADING.
        // Header progress may be far above the current viewport.
        if(moreIds.isNotEmpty() || paging) OutlinedButton(enabled=enabled,modifier=Modifier.fillMaxWidth()
            .heightIn(min=48.dp).testTag("multi-next-all"),onClick={
                onPageClick()
                session.more(registry,selectedIds,query,moreIds,false,scope,onPage)
            }) {
                Text(stringResource(R.string.series_load_more))
            }
        snapshot.sources.forEach { (id,source) ->
            val provider=registry.get(id) ?: return@forEach
            val retrying=pending?.retry==true && id in pending.sources
            val retry=source.results.status in setOf(SearchStatus.ERROR,SearchStatus.CANCELLED) &&
                provider.searchCapabilities.supportsUnifiedSearch(snapshot.request)
            if(retry && !retrying) Text(listOf(provider.displayName(language),stringResource(
                if(source.results.status==SearchStatus.CANCELLED) R.string.search_cancelled
                else when(source.results.error) {
                    "network" -> R.string.search_network
                    "rate" -> R.string.search_rate
                    else -> R.string.search_failed
                })).joinToString(" · "),modifier=Modifier.testTag("multi-footer-status-"+id),
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(retry || retrying) OutlinedButton(enabled=enabled,modifier=Modifier.fillMaxWidth()
                .heightIn(min=48.dp).testTag("multi-next-"+id),onClick={
                    onPageClick()
                    session.more(registry,selectedIds,query,setOf(id),true,scope,onPage)
                }) {
                    Text(stringResource(R.string.search_retry_source,provider.displayName(language)))
                }
        }
    }
}
