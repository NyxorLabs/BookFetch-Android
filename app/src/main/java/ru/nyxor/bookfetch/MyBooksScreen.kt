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
import ru.nyxor.bookfetch.provider.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MyBooksScreen(jobs: List<DownloadJobEntity>,imageLoader: ImageLoader,
    localScroll: LazyListState,modifier: Modifier,providers: ProviderRegistry,
    accountSources: List<BookProvider>,queue: DownloadQueue,settings: AppSettings,scope: CoroutineScope,
    onAccounts:(String)->Unit,onDownloads:()->Unit,onOpenDownload: ((String)->Unit)?=null,
    requestedSourceId: String?=null,onRequestedSourceHandled: ()->Unit = {}) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(requestedSourceId,accountSources) {
        if(requestedSourceId!=null) {
            if(accountSources.any { it.id==requestedSourceId }) selected=requestedSourceId
            onRequestedSourceHandled()
        }
    }
    val sourceStates=rememberSaveableStateHolder()
    val source=accountSources.firstOrNull { it.id==selected }
    val language=LocalConfiguration.current.locales[0].language
    val localActions=remember { ProviderSearchState() }
    Column(Modifier.fillMaxSize()) {
        if(accountSources.isNotEmpty()) FlowRow(Modifier.fillMaxWidth().padding(horizontal=12.dp),
            horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            FilterChip(selected=source==null,onClick={selected=null},
                label={Text(stringResource(R.string.account_library_local))},modifier=Modifier.testTag("library-local"))
            accountSources.forEach { item ->
                FilterChip(selected=source?.id==item.id,onClick={selected=item.id},
                    label={Text(item.displayName(language))},modifier=Modifier.testTag("library-source-"+item.id))
            }
        }
        val content=modifier.weight(1f).fillMaxWidth()
        if(source==null) sourceStates.SaveableStateProvider("saved-local-library") {
            val sources=providers.all()
            val host=sources.firstOrNull()
            if(host==null) SavedBooksScreen(jobs,imageLoader,localScroll,content,providers,onDownloads,onOpenDownload)
            else ProviderSearchScreen(host,imageLoader,queue,settings,localActions,scope,
                localActions.scroll,"",{},jobs,content,sources=sources,libraryUsesUnifiedKeys=true,
                libraryContent={ actions ->
                    SavedBooksScreen(jobs,imageLoader,localScroll,content,providers,onDownloads,onOpenDownload,
                        onAlternate=actions.onAlternate,alternateEnabled=actions.enabled,
                        alternateMessages=actions.messages)
                },onOpenDownloads=onDownloads)
        }
        else sourceStates.SaveableStateProvider(source.id) {
            if(source.accountLibraryViews.isNotEmpty())
                PagedAccountLibraryScreen(source,jobs,imageLoader,queue,settings,scope,content,
                    onAccounts={onAccounts(source.id)},onDownloads=onDownloads)
            else SourceLibraryScreen(source,jobs,imageLoader,queue,settings,scope,content,
                onAccounts={onAccounts(source.id)},onDownloads=onDownloads)
        }
    }
}

/** No account catalog is persisted. Re-entering the source loads the current
 * session, not a previous user's cached personal collection. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceLibraryScreen(source: BookProvider,jobs: List<DownloadJobEntity>,
    imageLoader: ImageLoader,queue: DownloadQueue,settings: AppSettings,scope: CoroutineScope,
    modifier: Modifier,onAccounts:()->Unit,onDownloads:()->Unit) {
    var data by remember(source) { mutableStateOf<AccountLibrarySnapshot?>(null) }
    var error by remember(source) { mutableStateOf<String?>(null) }
    var busy by remember(source) { mutableStateOf(false) }
    var refresh by remember(source) { mutableIntStateOf(0) }
    var kind by rememberSaveable(source.id) { mutableStateOf<String?>(null) }
    var sortName by key("library-sort-v2") { rememberSaveable(source.id) { mutableStateOf(AccountLibrarySort.SOURCE.name) } }
    val sort=AccountLibrarySort.fromStored(sortName)
    var filter by rememberSaveable(source.id) { mutableStateOf("") }
    val scroll=rememberLazyListState()
    // Never measure a restored list position against the temporary header-only list.
    val loadingScroll=remember { LazyListState() }
    val detailState=remember { ProviderSearchState() }
    val language=LocalConfiguration.current.locales[0].language
    val queued=remember(jobs) { jobs.map { it.providerId to it.bookId }.toSet() }
    LaunchedEffect(source,refresh) {
        // The same source's last in-memory list stays visible while refreshing.
        // Re-entering another source creates fresh state; nothing is persisted.
        error=null
        if(!source.supportsAccountLibrary) return@LaunchedEffect
        busy=true
        try {
            val snapshot=source.accountLibrary()
            source.validateBooks(snapshot.inProgress)
            source.validateBooks(snapshot.collection)
            data=snapshot
        } catch(e: CancellationException) { throw e }
        catch(e: CatalogFailure) {
            error=e.code
            if(!keepLibraryAfterRefreshFailure(e.code)) data=null
        }
        catch(_: Exception) { data=null;error="invalid" }
        finally { busy=false }
    }
    val snapshot=data
    val books=snapshot?.books.orEmpty()
    val shown=filterAccountLibraryBooks(books,kind,filter,sort,language)
    ProviderSearchScreen(source,imageLoader,queue,settings,detailState,scope,
        detailState.scroll,"",{},jobs,modifier,sources=listOf(source),
        libraryContent={ actions ->
            LazyColumn(modifier=modifier,state=if(snapshot!=null) scroll else loadingScroll,contentPadding=PaddingValues(horizontal=12.dp,vertical=8.dp),
                verticalArrangement=Arrangement.spacedBy(4.dp)) {
                item("library-source-header") {
                    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        if(!source.supportsAccountLibrary) {
                            Text(stringResource(R.string.account_library_unsupported))
                            TextButton(onClick=onAccounts) { Text(stringResource(R.string.account_library_account)) }
                        } else {
                            Row {
                                TextButton(enabled=!busy,onClick={refresh++},modifier=Modifier.testTag("library-refresh")) {
                                    Text(stringResource(R.string.account_library_refresh))
                                }
                                TextButton(enabled=!busy,onClick=onAccounts) { Text(stringResource(R.string.account_library_account)) }
                            }
                            if(busy) AccountLibraryLoading(snapshot!=null)
                            error?.let { code ->
                                Text(stringResource(when(code) {
                                    "auth" -> R.string.account_library_signin
                                    "storage" -> R.string.account_library_storage
                                    "challenge","denied" -> R.string.account_library_denied
                                    "network" -> R.string.search_network
                                    "rate" -> R.string.search_rate
                                    else -> R.string.search_failed
                                }),color=MaterialTheme.colorScheme.error)
                                if(snapshot!=null) Text(stringResource(R.string.account_library_previous),
                                    style=MaterialTheme.typography.bodySmall)
                            }
                            if(snapshot!=null) {
                                AccountLibraryFilterControls(books,kind,sort,filter,shown.size,!busy,
                                    comicLabel=R.string.search_category_comic_pdf,
                                    onKind={kind=it},onSort={sortName=it.name},onFilter={filter=it})
                                if(!snapshot.complete) AccountLibraryLimitedNotice(R.string.account_library_partial)
                                if(books.isEmpty()) Text(stringResource(R.string.account_library_empty))
                                else if(shown.isEmpty()) Text(stringResource(R.string.catalog_filter_empty))
                            }
                        }
                    }
                }
                items(shown,key={unifiedBookKey(it)}) { book ->
                    val exists=(book.providerId to book.id) in queued
                    val open={detailState.catalogRoutes.value=listOf(CatalogDetailRoute.Book(book))}
                    CompactSearchBookCard(source,book,imageLoader,language,false,exists,actions.addingKey==book.id,
                        actions.messages[book.id],quickEnabled=actions.enabled,
                        onQuickAction={actions.onQuick(book)},onOpen=open)
                }
            }
        },onOpenDownloads=onDownloads)
}
