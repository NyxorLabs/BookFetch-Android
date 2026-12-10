package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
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
import ru.nyxor.bookfetch.provider.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MyBooksScreen(jobs: List<DownloadJobEntity>,imageLoader: ImageLoader,
    localScroll: LazyListState,modifier: Modifier,providers: ProviderRegistry,
    accountSources: List<BookProvider>,queue: DownloadQueue,settings: AppSettings,scope: CoroutineScope,
    onAccounts:(String)->Unit,onDownloads:()->Unit) {
    var selected by remember { mutableStateOf<String?>(null) }
    val source=accountSources.firstOrNull { it.id==selected }
    val language=LocalConfiguration.current.locales[0].language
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
        if(source==null) SavedBooksScreen(jobs,imageLoader,localScroll,content,providers,onDownloads)
        else key(source.id) {
            if(source.accountLibraryViews.isNotEmpty())
                PagedAccountLibraryScreen(source,jobs,imageLoader,queue,settings,scope,content,
                    onAccounts={onAccounts(source.id)},onDownloads=onDownloads)
            else SourceLibraryScreen(source,jobs,imageLoader,queue,settings,scope,content,
                onAccounts={onAccounts(source.id)},onDownloads=onDownloads)
        }
    }
}

private enum class AccountLibrarySection { ALL, COLLECTION, IN_PROGRESS }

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
    var section by remember { mutableStateOf(AccountLibrarySection.ALL) }
    var filter by remember { mutableStateOf("") }
    val scroll=rememberLazyListState()
    val detailState=remember { ProviderSearchState() }
    val language=LocalConfiguration.current.locales[0].language
    val queued=remember(jobs) { jobs.map { it.providerId to it.bookId }.toSet() }
    LaunchedEffect(source,refresh) {
        data=null
        error=null
        if(!source.supportsAccountLibrary) return@LaunchedEffect
        busy=true
        try {
            val snapshot=source.accountLibrary()
            source.validateBooks(snapshot.inProgress)
            source.validateBooks(snapshot.collection)
            data=snapshot
        } catch(e: CancellationException) { throw e }
        catch(e: CatalogFailure) { error=e.code }
        catch(_: Exception) { error="invalid" }
        finally { busy=false }
    }
    if(detailState.catalogRoutes.value.isNotEmpty()) {
        ProviderSearchScreen(source,imageLoader,queue,settings,detailState,scope,
            detailState.scroll,"",{},jobs,modifier,sources=listOf(source),onOpenDownloads=onDownloads)
        return
    }
    val snapshot=data
    val books=when(section) {
        AccountLibrarySection.ALL -> snapshot?.books.orEmpty()
        AccountLibrarySection.COLLECTION -> snapshot?.collection.orEmpty()
        AccountLibrarySection.IN_PROGRESS -> snapshot?.inProgress.orEmpty()
    }.distinctBy { it.id }
    val shown=books.filter { matchesCatalogFilter(it,filter) }
    LazyColumn(modifier=modifier,state=scroll,contentPadding=PaddingValues(12.dp),
        verticalArrangement=Arrangement.spacedBy(6.dp)) {
        item("library-source-header") {
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.library),style=MaterialTheme.typography.headlineSmall)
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
                    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { code ->
                        Text(stringResource(when(code) {
                            "auth" -> R.string.account_library_signin
                            "storage" -> R.string.account_library_storage
                            "challenge","denied" -> R.string.account_library_denied
                            "network" -> R.string.search_network
                            "rate" -> R.string.search_rate
                            else -> R.string.search_failed
                        }),color=MaterialTheme.colorScheme.error)
                    }
                    if(snapshot!=null) {
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                            listOf(AccountLibrarySection.ALL to R.string.search_category_all,
                                AccountLibrarySection.COLLECTION to R.string.account_library_collection,
                                AccountLibrarySection.IN_PROGRESS to R.string.account_library_progress).forEach { (value,label) ->
                                FilterChip(selected=section==value,onClick={section=value},
                                    label={Text(stringResource(label))})
                            }
                        }
                        Text(stringResource(R.string.search_multi_loaded,books.size),style=MaterialTheme.typography.bodySmall)
                        if(!snapshot.complete) Text(stringResource(R.string.account_library_partial),
                            style=MaterialTheme.typography.bodySmall)
                        if(books.isNotEmpty()) CatalogFilterField(filter,true){filter=it}
                        if(books.isEmpty()) Text(stringResource(R.string.account_library_empty))
                        else if(shown.isEmpty()) Text(stringResource(R.string.catalog_filter_empty))
                    }
                }
            }
        }
        items(shown,key={unifiedBookKey(it)}) { book ->
            val exists=(book.providerId to book.id) in queued
            val open={detailState.catalogRoutes.value=listOf(CatalogDetailRoute.Book(book))}
            CompactSearchBookCard(source,book,imageLoader,language,false,exists,false,null,
                onQuickAction={if(exists) onDownloads() else open()},onOpen=open)
        }
    }
}
