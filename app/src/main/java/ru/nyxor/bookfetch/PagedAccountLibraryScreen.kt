package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
    var retryReset by mutableStateOf(false)
        private set
    private val consumed=mutableSetOf<String>()
    private fun clearList() {
        books=emptyList();nextCursor=null;loaded=false;limited=false;consumed.clear()
    }
    suspend fun load(source: BookProvider,view: AccountLibraryView?,reset: Boolean=false) {
        if(busy || (!reset && loaded && nextCursor==null)) return
        busy=true
        error=null
        retryReset=false
        // Replace the previous list only after validating the refreshed response.
        val cursor=if(reset) null else nextCursor
        try {
            val result=if(view==null) source.unifiedAccountLibrary() else source.accountLibraryPage(view,cursor)
            val checked=source.validateBooks(result.books)
            val ids=if(reset) emptySet() else books.map { it.id }.toSet()
            if((view==null && result.nextCursor!=null) ||
                checked.map { it.id }.distinct().size!=checked.size ||
                checked.any { it.id in ids } ||
                result.nextCursor?.let { it==cursor || (!reset && it in consumed) || checked.isEmpty() }==true)
                throw CatalogFailure("invalid")
            if(reset) clearList()
            books=books+checked
            cursor?.let { consumed.add(it) }
            nextCursor=result.nextCursor
            limited=limited || result.limited
            loaded=true
        } catch(e: CancellationException) { throw e }
        catch(e: CatalogFailure) {
            error=e.code
            if((reset && !keepLibraryAfterRefreshFailure(e.code)) ||
                e.code in setOf("auth","denied","library_http_401","library_http_403",
                    "library_graphql_auth","library_graphql_denied")) clearList()
            retryReset=reset || !loaded
        } catch(_: Exception) {
            error="invalid"
            if(reset) clearList()
            retryReset=reset || !loaded
        }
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
    var selectedView by rememberSaveable(source.id,unified) {
        mutableStateOf<String?>(if(unified) null else views.first().name)
    }
    val view=views.firstOrNull { it.name==selectedView } ?: if(unified) null else views.first()
    val viewStates=rememberSaveableStateHolder()
    viewStates.SaveableStateProvider(view?.name ?: "ALL") {
        PagedAccountLibraryView(source,view,{selectedView=it?.name},jobs,imageLoader,queue,settings,
            scope,modifier,onAccounts,onDownloads)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PagedAccountLibraryView(source: BookProvider,view: AccountLibraryView?,
    onSelectView:(AccountLibraryView?)->Unit,jobs: List<DownloadJobEntity>,
    imageLoader: ImageLoader,queue: DownloadQueue,settings: AppSettings,scope: CoroutineScope,
    modifier: Modifier,onAccounts:()->Unit,onDownloads:()->Unit) {
    val views=source.accountLibraryViews
    val unified=source.supportsUnifiedAccountLibrary
    var kind by rememberSaveable { mutableStateOf<String?>(null) }
    var sortName by key("library-sort-v2") { rememberSaveable { mutableStateOf(AccountLibrarySort.SOURCE.name) } }
    val sort=AccountLibrarySort.fromStored(sortName)
    val state=remember(source,view) { AccountLibraryPageState() }
    val scroll=rememberLazyListState()
    val loadingScroll=remember { LazyListState() }
    var filter by rememberSaveable { mutableStateOf("") }
    val detailState=remember(source) { ProviderSearchState() }
    val language=LocalConfiguration.current.locales[0].language
    val localScope=rememberCoroutineScope()
    val queued=remember(jobs) { jobs.map { it.providerId to it.bookId }.toSet() }
    LaunchedEffect(source,view,state) { if(!state.loaded && state.error==null) state.load(source,view) }
    val shown=filterAccountLibraryBooks(state.books,if(view==null) kind else null,filter,
        if(view==null) sort else AccountLibrarySort.SOURCE,language)
    ProviderSearchScreen(source,imageLoader,queue,settings,detailState,scope,
        detailState.scroll,"",{},jobs,modifier,sources=listOf(source),
        libraryContent={ actions ->
            LazyColumn(modifier=modifier,state=if(state.loaded) scroll else loadingScroll,contentPadding=PaddingValues(horizontal=12.dp,vertical=8.dp),
                verticalArrangement=Arrangement.spacedBy(4.dp)) {
                item("paged-library-header") {
                    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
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
                                FilterChip(selected=view==null,enabled=!state.busy,onClick={onSelectView(null)},
                                    label={Text(stringResource(R.string.account_library_all_books))},
                                    modifier=Modifier.testTag("library-view-ALL"))
                            }
                            views.filter { !unified || it==AccountLibraryView.SERIES }.forEach { option ->
                                FilterChip(selected=view==option,enabled=!state.busy,onClick={onSelectView(option)},
                                    label={Text(stringResource(libraryViewLabel(option)))},
                                    modifier=Modifier.testTag("library-view-"+option.name))
                            }
                        }
                        if(state.busy) AccountLibraryLoading(state.loaded)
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
                            if(state.loaded && state.retryReset) Text(stringResource(R.string.account_library_previous),
                                style=MaterialTheme.typography.bodySmall)
                            TextButton(enabled=!state.busy,onClick={localScope.launch { state.load(source,view,state.retryReset || !state.loaded) }}) {
                                Text(stringResource(R.string.account_library_refresh))
                            }
                        }
                        if(state.loaded) {
                            if(view==null) {
                                AccountLibraryFilterControls(state.books,kind,sort,filter,shown.size,!state.busy,
                                    onKind={kind=it},onSort={sortName=it.name},onFilter={filter=it})
                                if(state.limited) AccountLibraryLimitedNotice(R.string.account_library_unified_limited)
                            } else {
                                Text(stringResource(R.string.search_multi_loaded,state.books.size),
                                    style=MaterialTheme.typography.bodySmall)
                                if(state.limited) AccountLibraryLimitedNotice(R.string.account_library_partial)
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
                    CompactSearchBookCard(source,book,imageLoader,language,false,exists,actions.addingKey==book.id,
                        actions.messages[book.id],quickEnabled=actions.enabled,
                        onQuickAction={actions.onQuick(book)},onOpen=open)
                }
                if(state.nextCursor!=null) item("paged-library-more") {
                    OutlinedButton(enabled=!state.busy,onClick={localScope.launch { state.load(source,view) }},
                        modifier=Modifier.fillMaxWidth().testTag("library-next")) {
                        Text(stringResource(R.string.series_load_more))
                    }
                }
            }
        },onOpenDownloads=onDownloads)
}
