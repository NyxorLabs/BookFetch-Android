package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import coil.ImageLoader
import coil.compose.AsyncImage
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import ru.nyxor.bookfetch.provider.*

internal sealed interface CatalogDetailRoute {
    data class Book(val book: BookReference): CatalogDetailRoute {
        val scroll=androidx.compose.foundation.ScrollState(0)
        var annotationExpanded by mutableStateOf(false)
    }
    data class Series(val state: SeriesBrowseUiState): CatalogDetailRoute
    data class Person(val catalog: PersonCatalogState): CatalogDetailRoute
}

/** Shared confirmation state for series and person catalogs. */
internal interface CatalogBatchState {
    val batchTitle: String
    val batchLimited: Boolean
    var selection: Set<String>
    var batchOpen: Boolean
    var batchBusy: Boolean
    var batchResult: SeriesBatchResult?
}

/** State survives opening a member card, and belongs only to this navigation entry. */
internal class SeriesBrowseUiState(val target: SeriesBrowseTarget,candidates: List<BookReference>,
    val nativeSeries: BookReference?=null): CatalogBatchState {
    override val batchTitle get()=target.membership.title
    override val batchLimited get()=contents.limited || contents.nextCursor!=null
    var contents by mutableStateOf(SeriesBrowse.project(target,candidates))
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var loaded by mutableStateOf(false)
        private set
    override var selection by mutableStateOf(emptySet<String>())
    var selectedGroup by mutableIntStateOf(-1)
    override var batchOpen by mutableStateOf(false)
    override var batchBusy by mutableStateOf(false)
    override var batchResult by mutableStateOf<SeriesBatchResult?>(null)
    val scroll=androidx.compose.foundation.lazy.LazyListState()
    var filterQuery by mutableStateOf("")
    var selectionMode by mutableStateOf(false)
    val seed get()=SeriesBrowse.seed(target,contents.books)

    suspend fun refresh(provider: BookProvider) {
        val member=seed
        if(busy || (nativeSeries==null && !provider.supportsSeriesById && member==null)) return
        busy=true
        error=null
        try {
            val result=if(nativeSeries!=null) {
                if(nativeSeries.providerId!=provider.id || nativeSeries.kind!=BookKind.SERIES ||
                    !provider.supportsSeries) throw CatalogFailure("unavailable")
                val raw=provider.series(nativeSeries.id)
                val checked=provider.validateBooks(raw.books).filter { BookKind.downloadable(it.kind) }.distinctBy { it.id }
                raw.copy(books=checked,limited=raw.limited || checked.size!=raw.books.size)
            } else if(provider.supportsSeriesById) SeriesBrowse.loadDirect(provider,target)
                else SeriesBrowse.load(provider,target,requireNotNull(member))
            // Preserve explicit known members even when a server returns a partial page.
            val previous=contents.books
            val merged=(result.books+previous).distinctBy { it.id }
            contents=if(nativeSeries!=null || provider.supportsSeriesById) result
                else SeriesBrowse.project(target,merged,result.limited || merged.size!=result.books.size)
            selection=selection.intersect(contents.books.map { it.id }.toSet())
            loaded=true
        } catch(e: CancellationException) { throw e }
        catch(e: CatalogFailure) { error=e.code }
        catch(_: Exception) { error="invalid" }
        finally { busy=false }
    }

    suspend fun loadMore(provider: BookProvider,all: Boolean) {
        if(busy || contents.nextCursor==null || !provider.supportsSeriesById) return
        busy=true
        error=null
        try {
            val visited=mutableSetOf<String>()
            do {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val cursor=contents.nextCursor ?: break
                if(!visited.add(cursor)) {
                    contents=contents.copy(limited=true,nextCursor=null)
                    error="invalid"
                    break
                }
                val before=contents
                val page=SeriesBrowse.loadDirect(provider,target,cursor)
                contents=SeriesBrowse.appendPage(target,before,page)
                if(contents.books.size==before.books.size) {
                    error="invalid"
                    break
                }
            } while(all && contents.nextCursor!=null)
        } catch(e: CancellationException) { throw e }
        catch(e: CatalogFailure) { error=e.code }
        catch(_: Exception) { error="invalid" }
        finally { busy=false }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SeriesBrowsePage(provider: BookProvider,state: SeriesBrowseUiState,
    imageLoader: ImageLoader,queued: Set<Pair<String,String>>,settings: AppSettings,
    modifier: Modifier,onOpenMember: (BookReference)->Unit,onClose: ()->Unit,
    onQuick: (BookReference)->Unit,actionsEnabled: Boolean,
    onBatch: suspend (List<BookReference>,EbookFormat,String,AudioSelection)->SeriesBatchResult,
    onNativeBatch: suspend (List<BookReference>,AudioSelection,AudioQuality,ComicFormat)->SeriesBatchResult) {
    val scope=rememberCoroutineScope()
    val language=LocalConfiguration.current.locales[0].language
    LaunchedEffect(provider.id,state) {
        if((state.nativeSeries!=null || provider.supportsSeriesById) && !state.loaded && state.error==null)
            state.refresh(provider)
    }
    val groups=listOf(
        R.string.search_category_short_books to setOf(BookKind.TEXT,BookKind.SERIAL),
        R.string.search_category_audio to setOf(BookKind.AUDIO),
        R.string.search_category_comic to setOf(BookKind.COMIC))
    fun supported(book: BookReference)=if(state.nativeSeries!=null) provider.offersDownload(book)
        else SeriesBatchExport.supported(provider,book)
    val eligible=state.contents.books.filter {
        SeriesBatchExport.eligible(provider,it,queued,exact=state.nativeSeries==null)
    }
    val shown=state.contents.books.filter { (state.selectedGroup==-1 ||
        it.kind in groups[state.selectedGroup].second) && matchesCatalogFilter(it,state.filterQuery) }
    val visible=eligible.filter { it in shown }
    val selected=eligible.filter { it.id in state.selection }
    val enabled=actionsEnabled && !state.busy && !state.batchBusy
    if(state.batchOpen) {
        if(state.nativeSeries!=null) NativeSeriesBatchDialog(state,provider,selected,settings,onNativeBatch)
        else SeriesBatchOptionsDialog(state,provider,selected,settings,onBatch)
    }
    Column(modifier.padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        CatalogPageHeader(state.target.membership.title,provider.displayName(language),onClose,
            enabled=!state.batchBusy)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("series-browse-content"),
            state=state.scroll,verticalArrangement=Arrangement.spacedBy(6.dp)) {
            item("series-header") {
                Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    val total=state.contents.totalItems
                    Text(if(total!=null) stringResource(R.string.series_loaded_total,state.contents.books.size,total)
                        else stringResource(R.string.search_multi_loaded,state.contents.books.size),
                        style=MaterialTheme.typography.bodySmall)
                    if(state.contents.limited) Text(stringResource(R.string.series_browse_partial),
                        style=MaterialTheme.typography.bodySmall)
                    if(state.contents.books.isEmpty() && !state.busy) Text(stringResource(R.string.series_browse_empty))
                    if(state.nativeSeries!=null || provider.supportsSeriesById || (provider.supportsSeriesFromBook && state.seed!=null)) {
                        TextButton(enabled=enabled,onClick={scope.launch { state.refresh(provider) }},
                            modifier=Modifier.testTag("series-browse-load")) {
                            Text(stringResource(if(state.loaded) R.string.series_browse_refresh else R.string.series_browse_load))
                        }
                    } else if(state.contents.limited) Text(stringResource(R.string.series_browse_no_seed),
                        style=MaterialTheme.typography.bodySmall)
                    if(state.contents.nextCursor!=null) OutlinedButton(enabled=enabled,
                        onClick={scope.launch { state.loadMore(provider,true) }},
                        modifier=Modifier.fillMaxWidth().testTag("series-load-all")) {
                        Text(stringResource(R.string.series_load_all))
                    }
                    if(state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.error?.let { code -> CatalogPageError(code) }
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        FilterChip(selected=state.selectedGroup==-1,enabled=enabled,
                            onClick={state.selectedGroup=-1; state.selection=emptySet()},
                            label={Text(stringResource(R.string.search_category_all))})
                        groups.forEachIndexed { index,(label,kinds) ->
                            if(state.contents.books.any { it.kind in kinds })
                                FilterChip(selected=state.selectedGroup==index,enabled=enabled,
                                    onClick={state.selectedGroup=index;state.selection=emptySet()},
                                    label={Text(stringResource(label))})
                        }
                    }
                    CatalogFilterField(state.filterQuery,enabled) { state.filterQuery=it;state.selection=emptySet() }
                    if(eligible.isNotEmpty()) FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled=enabled,onClick={
                            state.selectionMode=!state.selectionMode;state.selection=emptySet()
                        }) { Text(stringResource(if(state.selectionMode) R.string.catalog_finish_selection else R.string.catalog_select)) }
                        if(state.selectionMode) {
                            TextButton(enabled=enabled && visible.isNotEmpty(),
                                onClick={state.selection=visible.map { it.id }.toSet()}) { Text(stringResource(R.string.series_select_visible)) }
                            TextButton(enabled=enabled,onClick={state.selection=emptySet()}) { Text(stringResource(R.string.series_clear)) }
                        }
                    }
                }
            }
            groups.forEachIndexed { index,(label,kinds) ->
                val members=shown.filter { it.kind in kinds }
                if(members.isNotEmpty()) {
                    item("series-group-"+index) {
                        Text(stringResource(label),style=MaterialTheme.typography.titleSmall)
                    }
                    items(members,key={unifiedBookKey(it)}) { book ->
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            if(state.selectionMode && supported(book)) Checkbox(
                                checked=book.id in state.selection && book in eligible,
                                enabled=enabled && book in eligible,
                                onCheckedChange={ checked -> state.selection=if(checked) state.selection+book.id else state.selection-book.id },
                                modifier=Modifier.testTag("series-select-"+unifiedBookKey(book)))
                            CompactSearchBookCard(provider,book,imageLoader,language,
                                duplicateEdition=false,queued=(book.providerId to book.id) in queued,
                                adding=false,message=null,modifier=Modifier.weight(1f)
                                    .testTag("series-member-"+unifiedBookKey(book)),
                                quickEnabled=enabled && !state.selectionMode,
                                showQuickAction=!state.selectionMode,
                                displayTitle=listOfNotNull(book.position,book.title).joinToString(". "),
                                onQuickAction={if(enabled) onQuick(book)},
                                onOpen={if(enabled) onOpenMember(book)})
                        }
                    }
                }
            }
            if(shown.isEmpty() && state.contents.books.isNotEmpty()) item("series-filter-empty") {
                Text(stringResource(R.string.catalog_filter_empty))
            }
            if(state.contents.nextCursor!=null) item("series-more") {
                OutlinedButton(enabled=enabled,onClick={scope.launch { state.loadMore(provider,false) }},
                    modifier=Modifier.fillMaxWidth().testTag("series-load-more")) {
                    Text(stringResource(R.string.series_load_more))
                }
            }
        }
        if(state.selectionMode) Button(enabled=selected.isNotEmpty() && enabled,
            onClick={state.batchResult=null;state.batchOpen=true},
            modifier=Modifier.fillMaxWidth().testTag("series-batch-open")) {
            Text(stringResource(R.string.series_download_selected,selected.size))
        }
    }
}

@Composable
internal fun NativeSeriesBatchDialog(state: CatalogBatchState,provider: BookProvider,
    selected: List<BookReference>,settings: AppSettings,
    onBatch: suspend (List<BookReference>,AudioSelection,AudioQuality,ComicFormat)->SeriesBatchResult) {
    val scope=rememberCoroutineScope()
    var quality by remember { mutableStateOf(AudioQuality.MAX) }
    var comic by remember { mutableStateOf(ComicFormat.CBZ) }
    var profile by remember { mutableStateOf(AudioProfiles.resolveDefault(settings.defaultAudioProfile,
        settings.audioProfiles,BuildConfig.MP3_NATIVE)) }
    val close={if(!state.batchBusy) {state.batchOpen=false;state.batchResult=null}}
    val result=state.batchResult
    AlertDialog(onDismissRequest=close,title={Text(state.batchTitle)},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(result!=null) {
                Text(stringResource(R.string.series_batch_summary,result.added,result.skipped,result.failures.size))
                result.failures.forEach { (title,code) -> Text(title+" · "+code) }
            } else {
                Text(stringResource(R.string.series_download_selected,selected.size))
                if(selected.any { it.kind==BookKind.AUDIO }) {
                    if(provider.supportsAudioQualitySelection) AudioSourceQualityPicker(quality) { if(!state.batchBusy) quality=it }
                    Text(stringResource(R.string.audio_profile_title))
                    AudioProfilePicker(settings.audioProfiles,profileLabel(profile.id,settings.audioProfiles),
                        !state.batchBusy,selectedId=profile.id) { id,value -> profile=AudioProfileChoice(id,value) }
                    AudioProfileSummary(profile.selection)
                }
                if(selected.any { it.kind==BookKind.COMIC }) {
                    ComicFormatPicker(comic,!state.batchBusy) { comic=it }
                    Text(stringResource(R.string.search_comic_export_notice))
                }
                Text(stringResource(R.string.series_batch_variants),style=MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.series_consent))
                if(state.batchLimited) Text(stringResource(R.string.catalog_batch_partial))
                if(state.batchBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    },confirmButton={
        if(result!=null) TextButton(onClick=close) {Text(stringResource(R.string.series_browse_back))}
        else TextButton(enabled=selected.isNotEmpty() && !state.batchBusy,onClick={
            val snapshot=selected.toList()
            state.batchBusy=true
            scope.launch {
                try {state.batchResult=onBatch(snapshot,profile.selection,quality,comic);state.selection=emptySet()}
                finally {state.batchBusy=false}
            }
        }) {Text(stringResource(R.string.series_download_selected,selected.size))}
    },dismissButton={if(result==null) TextButton(enabled=!state.batchBusy,onClick=close) {
        Text(stringResource(R.string.search_cancel_action))
    }})
}

/** One explicit choice for each format, no substitutions on unavailable editions. */
@Composable
internal fun SeriesBatchOptionsDialog(state: CatalogBatchState,provider: BookProvider,
    selected: List<BookReference>,settings: AppSettings,
    onBatch: suspend (List<BookReference>,EbookFormat,String,AudioSelection)->SeriesBatchResult) {
    val scope=rememberCoroutineScope()
    var textFormat by remember { mutableStateOf(EbookFormat.EPUB) }
    val variants=listOf("standard_quality_mp3","standard_quality_mp3_64kbps","mobile_version_mp4","zip_with_mp3")
        .filter(provider::acceptsAudioSourceVariant)
    var audioVariant by remember { mutableStateOf(variants.firstOrNull().orEmpty()) }
    val mp3Ids=(AudioProfiles.builtIn.keys+settings.audioProfiles.map { it.id }).filter { id ->
        AudioProfiles.find(id,settings.audioProfiles)?.let { AudioProfiles.mp3SourceSelection(it,BuildConfig.MP3_NATIVE)!=null }==true
    }.toSet()
    var profile by remember { mutableStateOf(AudioProfiles.resolveDefault(settings.defaultAudioProfile,
        settings.audioProfiles,BuildConfig.MP3_NATIVE)) }
    val effective=profile.takeIf { it.id in mp3Ids } ?: AudioProfileChoice(AudioProfiles.DEFAULT,AudioSelection())
    val audioSelection=when(audioVariant) {
        "mobile_version_mp4" -> requireNotNull(AudioProfiles.singleM4bSelection(AudioSelection(),BuildConfig.MP3_NATIVE))
        "zip_with_mp3" -> AudioSelection()
        else -> effective.selection
    }
    val result=state.batchResult
    val hasAudio=selected.any { it.kind==BookKind.AUDIO }
    val close={ if(!state.batchBusy) { state.batchOpen=false; state.batchResult=null } }
    AlertDialog(onDismissRequest=close,title={Text(state.batchTitle)},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if(result!=null) {
                    Text(stringResource(R.string.series_batch_summary,result.added,result.skipped,result.failures.size))
                    result.failures.forEach { (title,code) ->
                        Text(title+" · "+code,style=MaterialTheme.typography.bodySmall)
                    }
                } else {
                    Text(stringResource(R.string.series_download_selected,selected.size))
                    if(selected.any { it.kind==BookKind.TEXT }) {
                        Text(stringResource(R.string.ebook_format))
                        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                            listOf(EbookFormat.EPUB,EbookFormat.FB2,EbookFormat.FB2_ZIP).forEach { format ->
                                FilterChip(selected=textFormat==format,enabled=!state.batchBusy,
                                    onClick={textFormat=format},label={Text(ebookFormatLabel(format))})
                            }
                        }
                    }
                    if(selected.any { it.kind==BookKind.COMIC }) Text("PDF")
                    if(hasAudio) {
                        Text(stringResource(R.string.audio_source_variant))
                        variants.forEach { id ->
                            Row(Modifier.fillMaxWidth().clickable(enabled=!state.batchBusy) { audioVariant=id },
                                verticalAlignment=Alignment.CenterVertically) {
                                RadioButton(selected=audioVariant==id,onClick=null,enabled=!state.batchBusy)
                                Text(audioSourceVariantLabel(id) ?: id)
                            }
                        }
                        if(audioVariant in setOf("standard_quality_mp3","standard_quality_mp3_64kbps")) {
                            AudioProfilePicker(settings.audioProfiles,profileLabel(effective.id,settings.audioProfiles),
                                !state.batchBusy,selectedId=effective.id,allowedIds=mp3Ids) { id,value ->
                                profile=AudioProfileChoice(id,value)
                            }
                            AudioProfileSummary(effective.selection)
                        } else if(audioVariant=="mobile_version_mp4") Text(stringResource(R.string.audio_source_m4b_original))
                        else if(audioVariant=="zip_with_mp3") Text(stringResource(R.string.audio_source_zip_original))
                    }
                    Text(stringResource(R.string.series_batch_exact),style=MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.series_batch_variants),style=MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.series_consent))
                    if(state.batchLimited) Text(stringResource(R.string.catalog_batch_partial))
                    if(state.batchBusy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.series_batch_checking))
                    }
                }
            }
        },
        confirmButton={
            if(result!=null) TextButton(onClick=close) { Text(stringResource(R.string.series_browse_back)) }
            else TextButton(enabled=!state.batchBusy && selected.isNotEmpty() && (!hasAudio || audioVariant.isNotEmpty()),
                onClick={
                    val snapshot=selected.toList()
                    state.batchBusy=true
                    scope.launch {
                        try {
                            state.batchResult=onBatch(snapshot,textFormat,audioVariant,audioSelection)
                            state.selection=emptySet()
                        } finally { state.batchBusy=false }
                    }
                },modifier=Modifier.testTag("series-batch-confirm")) {
                Text(stringResource(R.string.series_download_selected,selected.size))
            }
        },
        dismissButton={if(result==null) TextButton(enabled=!state.batchBusy,onClick=close) {
            Text(stringResource(R.string.search_cancel_action))
        }})
}
