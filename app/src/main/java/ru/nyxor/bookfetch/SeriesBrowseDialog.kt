package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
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
    data class Book(val book: BookReference): CatalogDetailRoute
    data class Series(val state: SeriesBrowseUiState): CatalogDetailRoute
    data class Person(val state: PersonWorksState): CatalogDetailRoute
}

/** State survives opening a member card, and belongs only to this navigation entry. */
internal class SeriesBrowseUiState(val target: SeriesBrowseTarget,candidates: List<BookReference>) {
    var contents by mutableStateOf(SeriesBrowse.project(target,candidates))
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var loaded by mutableStateOf(false)
        private set
    var selection by mutableStateOf(emptySet<String>())
    var selectedGroup by mutableIntStateOf(-1)
    var batchOpen by mutableStateOf(false)
    var batchBusy by mutableStateOf(false)
    var batchResult by mutableStateOf<SeriesBatchResult?>(null)
    val scroll=androidx.compose.foundation.ScrollState(0)
    val seed get()=SeriesBrowse.seed(target,contents.books)

    suspend fun refresh(provider: BookProvider) {
        val member=seed
        if(busy || (!provider.supportsSeriesById && member==null)) return
        busy=true
        error=null
        try {
            val result=if(provider.supportsSeriesById) SeriesBrowse.loadDirect(provider,target)
                else SeriesBrowse.load(provider,target,requireNotNull(member))
            // Preserve explicit known members even when a server returns a partial page.
            val previous=contents.books
            val merged=(result.books+previous).distinctBy { it.id }
            contents=if(provider.supportsSeriesById) result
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

@Composable
internal fun SeriesBrowseDialog(provider: BookProvider,state: SeriesBrowseUiState,
    imageLoader: ImageLoader,queued: Set<Pair<String,String>>,settings: AppSettings,
    onOpenMember: (BookReference)->Unit,onClose: ()->Unit,
    onBatch: suspend (List<BookReference>,EbookFormat,String,AudioSelection)->SeriesBatchResult) {
    val scope=rememberCoroutineScope()
    val language=LocalConfiguration.current.locales[0].language
    LaunchedEffect(provider.id,state) {
        if(provider.supportsSeriesById && !state.loaded && state.error==null) state.refresh(provider)
    }
    val selectedGroup=state.selectedGroup
    val groups=listOf(
        R.string.search_kind_text to setOf(BookKind.TEXT,BookKind.SERIAL),
        R.string.search_category_audio to setOf(BookKind.AUDIO),
        R.string.search_category_comic to setOf(BookKind.COMIC))
    val eligible=state.contents.books.filter { SeriesBatchExport.supported(provider,it) &&
        (it.providerId to it.id) !in queued }
    val visible=eligible.filter { selectedGroup==-1 || it.kind in groups[selectedGroup].second }
    val selected=eligible.filter { it.id in state.selection }
    if(state.batchOpen) {
        SeriesBatchOptionsDialog(state,provider,selected,settings,onBatch)
        return
    }
    AlertDialog(onDismissRequest=onClose,
        title={Text(state.target.membership.title)},
        text={
            Column(Modifier.fillMaxWidth().verticalScroll(state.scroll).testTag("series-browse-content"),
                verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    val cover=state.contents.books.firstNotNullOfOrNull { it.coverUrl?.let(provider::publicCoverUrl) }
                    if(cover!=null) AsyncImage(model=cover,imageLoader=imageLoader,contentDescription=null,
                        modifier=Modifier.width(44.dp).height(64.dp))
                    Column {
                        Text(stringResource(R.string.search_source,provider.displayName(language)))
                        val authors=state.contents.books.flatMap { it.authors }.distinct()
                        if(authors.isNotEmpty()) Text(authors.joinToString(", "),
                            style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                }
                val total=state.contents.totalItems
                Text(if(total!=null) stringResource(R.string.series_loaded_total,state.contents.books.size,total)
                    else stringResource(R.string.search_multi_loaded,state.contents.books.size),
                    style=MaterialTheme.typography.bodySmall)
                if(state.contents.limited) Text(stringResource(R.string.series_browse_partial),
                    style=MaterialTheme.typography.bodySmall)
                if(state.contents.books.isEmpty() && !state.busy) Text(stringResource(R.string.series_browse_empty))
                if(provider.supportsSeriesById || (provider.supportsSeriesFromBook && state.seed!=null)) {
                    OutlinedButton(enabled=!state.busy,onClick={scope.launch { state.refresh(provider) }},
                        modifier=Modifier.fillMaxWidth().testTag("series-browse-load")) {
                        Text(stringResource(if(state.loaded) R.string.series_browse_refresh else R.string.series_browse_load))
                    }
                } else if(state.contents.limited) {
                    Text(stringResource(R.string.series_browse_no_seed),style=MaterialTheme.typography.bodySmall)
                }
                if(state.contents.nextCursor!=null) {
                    OutlinedButton(enabled=!state.busy,onClick={scope.launch { state.loadMore(provider,true) }},
                        modifier=Modifier.fillMaxWidth().testTag("series-load-all")) {
                        Text(stringResource(R.string.series_load_all))
                    }
                }
                if(state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.error?.let { code ->
                    Text(stringResource(when(code) {
                        "auth" -> R.string.series_auth
                        "network" -> R.string.search_network
                        "rate" -> R.string.search_rate
                        else -> R.string.search_failed
                    }),color=MaterialTheme.colorScheme.error)
                }
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected=selectedGroup==-1,onClick={state.selectedGroup=-1; state.selection=emptySet()},
                        label={Text(stringResource(R.string.search_category_all))})
                    groups.forEachIndexed { index,(_,kinds) ->
                        if(state.contents.books.any { it.kind in kinds })
                            FilterChip(selected=selectedGroup==index,onClick={state.selectedGroup=index; state.selection=emptySet()},
                                label={Text(stringResource(when(index) { 0 -> R.string.search_category_short_books; 1 -> R.string.search_category_audio; else -> R.string.search_category_comic }))})
                    }
                }
                if(eligible.isNotEmpty()) Row {
                    TextButton(enabled=!state.busy && visible.isNotEmpty(),
                        onClick={state.selection=visible.map { it.id }.toSet()}) {
                        Text(stringResource(R.string.series_select_visible))
                    }
                    TextButton(enabled=!state.busy,onClick={state.selection=emptySet()}) {
                        Text(stringResource(R.string.series_clear))
                    }
                }
                groups.forEachIndexed { index,(label,kinds) ->
                    if(selectedGroup!=-1 && selectedGroup!=index) return@forEachIndexed
                    val members=state.contents.books.filter { it.kind in kinds }
                    if(members.isNotEmpty()) {
                        HorizontalDivider()
                        Text(stringResource(label),style=MaterialTheme.typography.titleSmall)
                        members.forEach { book ->
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                                horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                if(SeriesBatchExport.supported(provider,book)) {
                                    Checkbox(checked=book.id in state.selection && book in eligible,
                                        enabled=!state.busy && book in eligible,
                                        onCheckedChange={ checked -> state.selection=if(checked)
                                            state.selection+book.id else state.selection-book.id },
                                        modifier=Modifier.testTag("series-select-"+unifiedBookKey(book)))
                                }
                                Card(onClick={onOpenMember(book)},enabled=!state.busy,
                                    modifier=Modifier.weight(1f).testTag("series-member-"+unifiedBookKey(book))) {
                                    Row(Modifier.fillMaxWidth().padding(6.dp),
                                        verticalAlignment=Alignment.CenterVertically,
                                        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                        val cover=book.coverUrl?.let(provider::publicCoverUrl)
                                        if(cover!=null) AsyncImage(model=cover,imageLoader=imageLoader,
                                            contentDescription=null,modifier=Modifier.width(42.dp).height(60.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(listOfNotNull(book.position,book.title).joinToString(". "),
                                                style=MaterialTheme.typography.titleSmall)
                                            if(book.authors.isNotEmpty()) Text(book.authors.joinToString(", "),
                                                style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                                            if(book.narrators.isNotEmpty()) Text(stringResource(R.string.edition_narrator,book.narrators.joinToString(", ")),
                                                style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                                            if((book.providerId to book.id) in queued)
                                                Text(stringResource(R.string.queue_duplicate),style=MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if(state.contents.nextCursor!=null) {
                    OutlinedButton(enabled=!state.busy,onClick={scope.launch { state.loadMore(provider,false) }},
                        modifier=Modifier.fillMaxWidth().testTag("series-load-more")) {
                        Text(stringResource(R.string.series_load_more))
                    }
                }
            }
        },
        confirmButton={TextButton(enabled=selected.isNotEmpty() && !state.busy,
            onClick={state.batchResult=null;state.batchOpen=true},modifier=Modifier.testTag("series-batch-open")) {
            Text(stringResource(R.string.series_download_selected,selected.size))
        }},
        dismissButton={TextButton(onClick=onClose,modifier=Modifier.testTag("series-browse-back")) {
            Text(stringResource(R.string.series_browse_back))
        }})
}

/** One explicit choice for each format, no substitutions on unavailable editions. */
@Composable
private fun SeriesBatchOptionsDialog(state: SeriesBrowseUiState,provider: BookProvider,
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
    AlertDialog(onDismissRequest=close,title={Text(state.target.membership.title)},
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
                    Text(stringResource(R.string.series_consent))
                    if(state.contents.limited) Text(stringResource(R.string.series_browse_partial))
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
