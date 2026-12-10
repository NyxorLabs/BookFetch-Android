package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ru.nyxor.bookfetch.provider.*

internal class PersonWorksState(val person: BookReference,val mode: PersonWorksMode): CatalogBatchState {
    override val batchTitle get()=person.title
    override val batchLimited get()=limited || !loaded || nextCursor!=null
    override var selection by mutableStateOf(emptySet<String>())
    override var batchOpen by mutableStateOf(false)
    override var batchBusy by mutableStateOf(false)
    override var batchResult by mutableStateOf<SeriesBatchResult?>(null)
    var selectionMode by mutableStateOf(false)
    private val seenCursors=mutableSetOf<String>()
    var books by mutableStateOf(emptyList<BookReference>())
        private set
    var nextCursor by mutableStateOf<String?>(null)
        private set
    var loaded by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var limited by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val scroll=androidx.compose.foundation.lazy.LazyListState()
    var filterQuery by mutableStateOf("")
    var filterCategory by mutableStateOf(SearchType.ALL)

    suspend fun load(provider: BookProvider) {
        if(busy || batchOpen || batchBusy || (loaded && nextCursor==null)) return
        val cursor=nextCursor
        busy=true
        error=null
        try {
            if(mode !in provider.personWorksModes(person)) throw CatalogFailure("unavailable")
            val page=provider.personWorks(person,mode,cursor)
            val validated=provider.validateBooks(page.books)
            val oldIds=books.map { it.id }.toSet()
            val wrongKind=validated.any { when(mode) {
                PersonWorksMode.AUTHOR_TEXT -> it.kind!=BookKind.TEXT
                PersonWorksMode.AUTHOR_SEARCH -> !BookKind.downloadable(it.kind)
                PersonWorksMode.NARRATOR_SEARCH -> it.kind!=BookKind.AUDIO
            } }
            val repeated=page.nextCursor?.let { it==cursor || it in seenCursors }==true
            val directInvalid=mode==PersonWorksMode.AUTHOR_TEXT &&
                (validated.any { it.id in oldIds } || validated.distinctBy { it.id }.size!=validated.size ||
                    (page.nextCursor!=null && validated.isEmpty()))
            if(wrongKind || repeated || directInvalid) {
                nextCursor=null
                limited=true
                loaded=true
                error="invalid"
            } else {
                books=(books+validated).distinctBy { it.id }
                cursor?.let { seenCursors.add(it) }
                nextCursor=page.nextCursor
                limited=limited || page.limited
                loaded=true
            }
        } catch(e: CancellationException) { throw e }
        catch(e: CatalogFailure) { error=e.code }
        catch(_: Exception) { error="invalid" }
        finally { busy=false }
    }
}

internal class PersonCatalogState(val person: BookReference,val modes: Set<PersonWorksMode>,initial: PersonWorksMode) {
    init { require(initial in modes) }
    private val states=modes.associateWith { PersonWorksState(person,it) }
    var mode by mutableStateOf(initial)
        private set
    val current get()=states.getValue(mode)
    fun select(value: PersonWorksMode) { if(value in modes) mode=value }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PersonWorksPage(provider: BookProvider,catalog: PersonCatalogState,imageLoader: ImageLoader,
    queued: Set<Pair<String,String>>,settings: AppSettings,modifier: Modifier,onOpen:(BookReference)->Unit,onClose:()->Unit,
    onQuick:(BookReference)->Unit,actionsEnabled: Boolean,
    onBatch: suspend (List<BookReference>,EbookFormat,String,AudioSelection)->SeriesBatchResult,
    onNativeBatch: suspend (List<BookReference>,AudioSelection,AudioQuality,ComicFormat)->SeriesBatchResult) {
    val state=catalog.current
    val scope=rememberCoroutineScope()
    val language=androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language
    LaunchedEffect(provider.id,state) {
        if(!state.loaded && state.error==null) state.load(provider)
    }
    val categories=listOf(SearchType.ALL,SearchType.TEXT,SearchType.AUDIO,SearchType.COMIC,SearchType.SERIAL)
    val shown=state.books.filter { state.filterCategory.matches(it) && matchesCatalogFilter(it,state.filterQuery) }
    val exact=SeriesBatchExport.usesExactFormats(provider)
    val eligible=SeriesBatchExport.eligiblePersonWorks(provider,shown,queued)
    val selected=eligible.filter { it.id in state.selection }
    val enabled=actionsEnabled && !state.busy && !state.batchOpen && !state.batchBusy
    if(state.batchOpen) {
        if(exact) SeriesBatchOptionsDialog(state,provider,selected,settings,onBatch)
        else NativeSeriesBatchDialog(state,provider,selected,settings,onNativeBatch)
    }
    Column(modifier.padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        CatalogPageHeader(catalog.person.title,provider.displayName(language)+" · "+
            stringResource(searchBookKindLabel(catalog.person)),onClose,enabled=!state.batchOpen && !state.batchBusy,
            cover=catalog.person.coverUrl?.let(provider::publicCoverUrl),imageLoader=imageLoader)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("person-works-list"),
            state=state.scroll,verticalArrangement=Arrangement.spacedBy(6.dp)) {
            item("person-header") {
                Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    if(catalog.modes.size>1) FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        catalog.modes.forEach { mode ->
                            FilterChip(selected=catalog.mode==mode,enabled=enabled,
                                onClick={catalog.select(mode)},label={Text(stringResource(when(mode) {
                                    PersonWorksMode.AUTHOR_TEXT -> R.string.person_mode_books
                                    PersonWorksMode.AUTHOR_SEARCH -> R.string.person_mode_works
                                    PersonWorksMode.NARRATOR_SEARCH -> R.string.person_mode_narrated
                                }))})
                        }
                    }
                    Text(stringResource(if(state.mode==PersonWorksMode.AUTHOR_TEXT) R.string.person_text_works_note
                        else R.string.person_search_works_note),style=MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.search_multi_loaded,state.books.size))
                    if(state.limited && state.mode==PersonWorksMode.AUTHOR_TEXT)
                        Text(stringResource(R.string.person_works_partial))
                    state.error?.let { CatalogPageError(it) }
                    if(state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    val types=categories.filter { type -> type!=SearchType.ALL && state.books.any(type::matches) }
                    if(types.size>1) FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        (listOf(SearchType.ALL)+types).forEach { type ->
                            FilterChip(selected=state.filterCategory==type,enabled=enabled,
                                onClick={state.filterCategory=type;state.selection=emptySet()},
                                label={Text(stringResource(unifiedCategoryLabel(type)))})
                        }
                    }
                    CatalogFilterField(state.filterQuery,enabled) { state.filterQuery=it;state.selection=emptySet() }
                    if(eligible.isNotEmpty() || state.selectionMode) FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled=enabled,onClick={
                            state.selectionMode=!state.selectionMode;state.selection=emptySet()
                        },modifier=Modifier.testTag("person-select-mode")) {
                            Text(stringResource(if(state.selectionMode) R.string.catalog_finish_selection else R.string.catalog_select))
                        }
                        if(state.selectionMode) {
                            TextButton(enabled=enabled && eligible.isNotEmpty(),
                                onClick={state.selection=eligible.map { it.id }.toSet()},
                                modifier=Modifier.testTag("person-select-all")) { Text(stringResource(R.string.series_select_visible)) }
                            TextButton(enabled=enabled,onClick={state.selection=emptySet()}) { Text(stringResource(R.string.series_clear)) }
                        }
                    }
                    if(state.loaded && state.books.isEmpty()) Text(stringResource(
                        if(state.nextCursor!=null) R.string.person_search_empty_page else R.string.search_no_results))
                }
            }
            items(shown,key={unifiedBookKey(it)}) { book ->
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    if(state.selectionMode) Checkbox(
                        checked=book in selected,enabled=enabled && book in eligible,
                        onCheckedChange={ checked -> state.selection=if(checked) state.selection+book.id else state.selection-book.id },
                        modifier=Modifier.testTag("person-select-"+unifiedBookKey(book)))
                    CompactSearchBookCard(provider,book,imageLoader,language,false,
                        (book.providerId to book.id) in queued,false,null,
                        modifier=Modifier.weight(1f),quickEnabled=enabled && !state.selectionMode,
                        showQuickAction=!state.selectionMode,onQuickAction={if(enabled) onQuick(book)},
                        onOpen={if(enabled && !state.selectionMode) onOpen(book)
                            else if(enabled && book in eligible) state.selection=if(book.id in state.selection)
                                state.selection-book.id else state.selection+book.id})
                }
            }
            if(shown.isEmpty() && state.books.isNotEmpty()) item("person-filter-empty") {
                Text(stringResource(R.string.catalog_filter_empty))
            }
            if(!state.loaded || state.nextCursor!=null) item("person-more") {
                OutlinedButton(enabled=enabled,onClick={scope.launch { state.load(provider) }},
                    modifier=Modifier.fillMaxWidth().testTag("person-load-more")) {
                    Text(stringResource(R.string.series_load_more))
                }
            }
        }
        if(state.selectionMode) Button(enabled=enabled && selected.isNotEmpty(),
            onClick={state.batchResult=null;state.batchOpen=true},
            modifier=Modifier.fillMaxWidth().testTag("person-batch-open")) {
            Text(stringResource(R.string.series_download_selected,selected.size))
        }
    }
}
