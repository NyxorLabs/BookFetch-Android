package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import ru.nyxor.bookfetch.provider.*

/** A page is bound to the current source and view; old responses cannot update
 * a newly selected view. The whole state is discarded when leaving the source. */
internal class AccountLibraryPageState {
    var books by mutableStateOf(emptyList<BookReference>())
        private set
    var nextCursor by mutableStateOf<String?>(null)
        private set
    var limited by mutableStateOf(false)
        private set
    var loaded by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private val consumed=mutableSetOf<String>()
    suspend fun load(source: BookProvider,view: AccountLibraryView?,reset: Boolean=false) {
        if(busy || (!reset && loaded && nextCursor==null)) return
        busy=true
        error=null
        if(reset) {
            books=emptyList();nextCursor=null;loaded=false;limited=false;consumed.clear()
        }
        val cursor=nextCursor
        try {
            val result=if(view==null) source.unifiedAccountLibrary() else source.accountLibraryPage(view,cursor)
            val checked=source.validateBooks(result.books)
            val ids=books.map { it.id }.toSet()
            if((view==null && result.nextCursor!=null) ||
                checked.map { it.id }.distinct().size!=checked.size ||
                checked.any { it.id in ids } ||
                result.nextCursor?.let { it==cursor || it in consumed || checked.isEmpty() }==true)
                throw CatalogFailure("invalid")
            books=books+checked
            cursor?.let { consumed.add(it) }
            nextCursor=result.nextCursor
            limited=limited || result.limited
            loaded=true
        } catch(e: CancellationException) { throw e }
        catch(e: CatalogFailure) {
            error=e.code
            if(e.code in setOf("auth","denied","library_http_401","library_http_403",
                    "library_graphql_auth","library_graphql_denied")) {
                books=emptyList();nextCursor=null;loaded=false;limited=false;consumed.clear()
            }
        } catch(_: Exception) { error="invalid" }
        finally { busy=false }
    }
}

private fun libraryViewLabel(view: AccountLibraryView)=when(view) {
    AccountLibraryView.OPENED -> R.string.account_library_opened
    AccountLibraryView.ADDED_TEXT -> R.string.account_library_added_text
    AccountLibraryView.FINISHED_TEXT -> R.string.account_library_finished_text
    AccountLibraryView.TEXT -> R.string.search_category_short_books
    AccountLibraryView.AUDIO -> R.string.search_category_audio
    AccountLibraryView.COMIC -> R.string.search_category_comic
    AccountLibraryView.SERIES -> R.string.account_library_series
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PagedAccountLibraryScreen(source: BookProvider,jobs: List<DownloadJobEntity>,
    imageLoader: ImageLoader,queue: DownloadQueue,settings: AppSettings,scope: CoroutineScope,
    modifier: Modifier,onAccounts:()->Unit,onDownloads:()->Unit) {
    val views=source.accountLibraryViews
    val unified=source.supportsUnifiedAccountLibrary
    var view by remember(source,unified) { mutableStateOf<AccountLibraryView?>(if(unified) null else views.first()) }
    var kind by remember(source) { mutableStateOf<String?>(null) }
    var alphabetical by remember(source) { mutableStateOf(false) }
    val state=remember(source,view) { AccountLibraryPageState() }
    val scroll=key(view) { rememberLazyListState() }
    var filter by remember(view) { mutableStateOf("") }
    val detailState=remember(source) { ProviderSearchState() }
    val language=LocalConfiguration.current.locales[0].language
    val localScope=rememberCoroutineScope()
    val queued=remember(jobs) { jobs.map { it.providerId to it.bookId }.toSet() }
    LaunchedEffect(source,view,state) { if(!state.loaded && state.error==null) state.load(source,view) }
    if(detailState.catalogRoutes.value.isNotEmpty()) {
        ProviderSearchScreen(source,imageLoader,queue,settings,detailState,scope,
            detailState.scroll,"",{},jobs,modifier,sources=listOf(source),onOpenDownloads=onDownloads)
        return
    }
    val shownUnsorted=state.books.filter {
        (view!=null || kind==null || it.kind==kind) && matchesCatalogFilter(it,filter)
    }
    val shown=if(view==null && alphabetical) {
        val collator=java.text.Collator.getInstance(java.util.Locale.forLanguageTag(language))
        shownUnsorted.sortedWith(Comparator { a,b -> collator.compare(a.title,b.title).let { if(it==0) a.id.compareTo(b.id) else it } })
    } else shownUnsorted
    LazyColumn(modifier=modifier,state=scroll,contentPadding=PaddingValues(12.dp),
        verticalArrangement=Arrangement.spacedBy(6.dp)) {
        item("paged-library-header") {
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                if(!unified) Text(stringResource(R.string.account_library_qa_notice),
                    style=MaterialTheme.typography.bodySmall)
                Row {
                    TextButton(enabled=!state.busy,onClick={localScope.launch { state.load(source,view,true) }},
                        modifier=Modifier.testTag("library-refresh")) {
                        Text(stringResource(R.string.account_library_refresh))
                    }
                    TextButton(enabled=!state.busy,onClick=onAccounts) { Text(stringResource(R.string.account_library_account)) }
                }
                FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    if(unified) {
                        FilterChip(selected=view==null,enabled=!state.busy,onClick={view=null},
                            label={Text(stringResource(R.string.account_library_all_books))},
                            modifier=Modifier.testTag("library-view-ALL"))
                    }
                    views.filter { !unified || it==AccountLibraryView.SERIES }.forEach { option ->
                        FilterChip(selected=view==option,enabled=!state.busy,onClick={view=option},
                            label={Text(stringResource(libraryViewLabel(option)))},
                            modifier=Modifier.testTag("library-view-"+option.name))
                    }
                }
                if(state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.error?.let { code ->
                    Text(stringResource(when(code) {
                        "auth","library_http_401","library_graphql_auth" -> R.string.account_library_signin
                        "network" -> R.string.search_network
                        "rate","library_http_429" -> R.string.search_rate
                        "unavailable","denied","library_http_403","library_graphql_denied" -> R.string.account_library_denied
                        "library_graphql_schema" -> R.string.account_library_schema_error
                        "library_invalid_response" -> R.string.account_library_invalid_response
                        else -> R.string.search_failed
                    }),color=MaterialTheme.colorScheme.error)
                    if(code.matches(Regex("library_http_[1-5][0-9]{2}")) ||
                        code in setOf("library_graphql_auth","library_graphql_denied","library_graphql_schema",
                            "library_graphql_error","library_invalid_response")) {
                        Text(stringResource(R.string.account_library_diagnostic,code),
                            style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("library-diagnostic"))
                    }
                    TextButton(enabled=!state.busy,onClick={localScope.launch { state.load(source,view,!state.loaded) }}) {
                        Text(stringResource(R.string.account_library_refresh))
                    }
                }
                if(state.loaded) {
                    if(view==null) {
                        val kinds=listOf(null to R.string.search_category_all,BookKind.TEXT to R.string.search_category_short_books,
                            BookKind.AUDIO to R.string.search_category_audio,BookKind.COMIC to R.string.search_category_comic)
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                            kinds.forEach { (value,label) ->
                                val count=state.books.count { value==null || it.kind==value }
                                FilterChip(selected=kind==value,enabled=!state.busy,onClick={kind=value},
                                    label={Text(stringResource(R.string.search_category_count,stringResource(label),count))},
                                    modifier=Modifier.testTag("library-kind-"+(value ?: "ALL")))
                            }
                        }
                        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                            Text(stringResource(R.string.account_library_shown,shown.size,state.books.size),
                                style=MaterialTheme.typography.bodySmall,modifier=Modifier.weight(1f))
                            TextButton(enabled=!state.busy,onClick={alphabetical=!alphabetical}) {
                                Text(stringResource(if(alphabetical) R.string.account_library_sort_alphabet
                                    else R.string.account_library_sort_source))
                            }
                        }
                        if(state.limited) Text(stringResource(R.string.account_library_unified_limited),
                            style=MaterialTheme.typography.bodySmall)
                        OutlinedTextField(value=filter,onValueChange={filter=it},singleLine=true,
                            enabled=!state.busy,label={Text(stringResource(R.string.account_library_search))},
                            modifier=Modifier.fillMaxWidth().testTag("library-search"))
                    } else {
                        Text(stringResource(R.string.search_multi_loaded,state.books.size),
                            style=MaterialTheme.typography.bodySmall)
                        if(state.limited) Text(stringResource(R.string.account_library_partial),
                            style=MaterialTheme.typography.bodySmall)
                        if(state.books.isNotEmpty()) CatalogFilterField(filter,!state.busy){filter=it}
                    }
                    if(state.books.isEmpty()) Text(stringResource(if(state.limited && view==null)
                        R.string.account_library_sync_empty else R.string.account_library_empty))
                    else if(shown.isEmpty()) Text(stringResource(R.string.catalog_filter_empty))
                }
            }
        }
        items(shown,key={unifiedBookKey(it)}) { book ->
            val exists=(book.providerId to book.id) in queued
            val open={ detailState.catalogRoutes.value=listOf(CatalogDetailRoute.Book(book)) }
            CompactSearchBookCard(source,book,imageLoader,language,false,exists,false,null,
                onQuickAction={if(exists) onDownloads() else open()},onOpen=open)
        }
        if(state.nextCursor!=null) item("paged-library-more") {
            OutlinedButton(enabled=!state.busy,onClick={localScope.launch { state.load(source,view) }},
                modifier=Modifier.fillMaxWidth().testTag("library-next")) {
                Text(stringResource(R.string.series_load_more))
            }
        }
    }
}
