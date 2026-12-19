package ru.nyxor.bookfetch

import android.os.Bundle
import android.content.Intent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.core.view.WindowCompat
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private var openDownloads by mutableStateOf(false)
    private var targetDownloadId by mutableStateOf<String?>(null)

    private fun handleDownloadIntent(intent: Intent) {
        if (intent.getBooleanExtra(DownloadForegroundService.EXTRA_OPEN_DOWNLOADS, false)) {
            targetDownloadId=intent.getStringExtra(DownloadForegroundService.EXTRA_DOWNLOAD_JOB_ID)
            openDownloads = true
            intent.removeExtra(DownloadForegroundService.EXTRA_OPEN_DOWNLOADS)
            intent.removeExtra(DownloadForegroundService.EXTRA_DOWNLOAD_JOB_ID)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDownloadIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleDownloadIntent(intent)
        val app = application as BookFetchApplication
        val accountLogins = app.accountUis.registerLogins(this)
        setContent {
            val settings by app.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
            val dark = when(settings.theme) {
                AppTheme.SYSTEM -> isSystemInDarkTheme()
                AppTheme.LIGHT -> false
                AppTheme.DARK -> true
            }
            // App theme can override the OS theme; edge-to-edge icons must follow it.
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Color(0xFFC9B5FF))
                else lightColorScheme(primary = Color(0xFF5635B5))) {
                BookFetchApp(app,settings,openDownloads,{openDownloads=false},app.downloadQueue,
                    onSourceLogin={providerId -> accountLogins[providerId]?.invoke()},
                    targetDownloadId=targetDownloadId,onTargetOpened={targetDownloadId=null})
            }
        }
    }
}

private enum class Page(val title: Int, val icon: ImageVector, val message: Int) {
    SEARCH(R.string.search, Icons.Default.Search, R.string.search_empty),
    CATALOGS(R.string.catalogs, Icons.Default.List, R.string.catalogs_empty),
    DOWNLOADS(R.string.downloads, Icons.Default.KeyboardArrowDown, R.string.downloads_empty),
    LIBRARY(R.string.library, Icons.Default.Favorite, R.string.library_empty),
    SETTINGS(R.string.settings, Icons.Default.Settings, R.string.settings_empty)
}

/** Fit labels to the actual font metrics instead of assuming that five
 * fixed slots are wide enough. Ordinary phones keep the usual five tabs. */
@Composable
internal fun CompactBottomNavigation(selectedName: String, onSelect: (String) -> Unit) {
    val labels = Page.entries.map { stringResource(it.title) }
    val style = MaterialTheme.typography.labelMedium
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val longest = labels.maxOf { measurer.measure(it, style = style).size.width }
    val labelWidth = with(density) { longest.toDp() }
    Surface(color = NavigationBarDefaults.containerColor) {
        BoxWithConstraints(Modifier.fillMaxWidth().windowInsetsPadding(
            WindowInsets.systemBars.union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
            val fiveFit = maxWidth >= (labelWidth + 8.dp) * 5
            if (fiveFit && density.fontScale < 1.8f) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(),
                    verticalAlignment = Alignment.Top) {
                    Page.entries.forEach { item ->
                        val active = item.name == selectedName
                        Column(
                            Modifier.weight(1f).fillMaxHeight().heightIn(min = 80.dp)
                                .testTag("nav-" + item.name)
                                .selectable(selected = active, onClick = { onSelect(item.name) }, role = Role.Tab)
                                .padding(horizontal = 2.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Surface(
                                shape = RoundedCornerShape(percent = 50),
                                color = if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
                            ) {
                                Box(Modifier.widthIn(max = 56.dp).fillMaxWidth().height(32.dp), contentAlignment = Alignment.Center) {
                                    Icon(item.icon, contentDescription = null,
                                        tint = if (active) MaterialTheme.colorScheme.onSecondaryContainer
                                            else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(labels[item.ordinal], style = style, textAlign = TextAlign.Center,
                                color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                val requiredWidth = labelWidth + 56.dp
                val columns = ((maxWidth - 4.dp) / (requiredWidth + 4.dp)).toInt().coerceIn(1, 3)
                // Measure the full content height. Do not truncate a five-row
                // panel at an arbitrary 240 dp (five 48 dp targets need gaps too).
                // If the actual parent is shorter, scrolling keeps it reachable.
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(4.dp).selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Page.entries.chunked(columns).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            row.forEach { item ->
                                val active = item.name == selectedName
                                Surface(
                                    color = if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                    shape = MaterialTheme.shapes.medium,
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                        .testTag("nav-" + item.name)
                                        .selectable(selected = active, onClick = { onSelect(item.name) }, role = Role.Tab)
                                ) {
                                    val foreground = if (active) MaterialTheme.colorScheme.onSecondaryContainer
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                    Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(item.icon, contentDescription = null, tint = foreground)
                                        Text(labels[item.ordinal], Modifier.weight(1f), style = style, color = foreground)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookFetchApp(app: BookFetchApplication, settings: AppSettings, openDownloads: Boolean,
    onDownloadsOpened: () -> Unit, queue: DownloadQueue, onSourceLogin: (String) -> Unit,
    targetDownloadId: String?=null,onTargetOpened:()->Unit={}) {
    var selected by rememberSaveable { mutableStateOf(Page.SEARCH.name) }
    var localDownloadTarget by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(openDownloads,targetDownloadId) {
        if (openDownloads || targetDownloadId!=null) {
            selected = Page.DOWNLOADS.name
            onDownloadsOpened()
        }
    }
    val page = Page.valueOf(selected)
    // Keep search results and operations outside the disposable tab content.
    val searchSessions=remember { ProviderSearchSessions() }
    val searchScope=rememberCoroutineScope()
    val searchSources=remember(app) { app.providers.searchable() }
    var selectedSourceId by rememberSaveable { mutableStateOf("") }
    val searchProvider=searchSources.firstOrNull { it.id==selectedSourceId } ?: searchSources.firstOrNull()
    val searchQueryState=rememberSaveableStateHolder()
    // Until Yandex migration, keep its existing local-category screen in legacy-only builds.
    val useUnifiedSearch=searchSources.any { it.searchCapabilities.serverCategories.any { type -> type != ru.nyxor.bookfetch.provider.SearchType.ALL } }
    val unifiedSearch=remember { UnifiedSearchSession() }
    var unifiedQuery by rememberSaveable { mutableStateOf("") }
    val unifiedSourceIds=effectiveSearchSources(settings.searchSourceIds,searchSources)
    var catalogOpened by rememberSaveable { mutableStateOf<String?>(null) }
    var requestedLibrarySource by rememberSaveable { mutableStateOf<String?>(null) }
    val openedProvider = catalogOpened?.let(app.providers::get)
    val catalogsScroll=rememberScrollState()
    val accountScroll=rememberScrollState()
    val downloadsScroll=rememberLazyListState()
    val libraryScroll=rememberLazyListState()
    val settingsScroll=rememberScrollState()
    val routeState=rememberSaveableStateHolder()
    val catalogCount by remember(app) { app.database.catalogs().observeCount() }.collectAsStateWithLifecycle(0)
    // Collect once above the route content. A cold Room flow initially emits
    // no history until its query completes. Recollecting inside DownloadsScreen
    // would temporarily shorten the Column and clamp its saved scroll to zero.
    // Do not attach a restored history/list position to an initial empty snapshot.
    val jobs=queue.jobs.collectAsStateWithLifecycle(initialValue=null as List<DownloadJobEntity>?)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val shortWindow=maxHeight<480.dp
        val wide=maxWidth>=600.dp || (shortWindow && maxWidth>=400.dp && maxWidth>maxHeight)
        val labeledRail=wide && (maxHeight<600.dp || LocalDensity.current.fontScale>=1.3f)
        val railLimit=maxWidth * 0.38f
        val bottomLimit=if(shortWindow) maxHeight * 0.45f else maxHeight
        val safeBars=WindowInsets.systemBars.union(WindowInsets.displayCutout)
        val navLabels = Page.entries.map { stringResource(it.title) }
        val navStyle = MaterialTheme.typography.labelMedium
        val navMeasurer = rememberTextMeasurer()
        val navDensity = LocalDensity.current
        val navLabelWidth = with(navDensity) { navLabels.maxOf { navMeasurer.measure(it, style = navStyle).size.width }.toDp() }
        val compactLabels=maxWidth<360.dp || navDensity.fontScale>=1.3f ||
            maxWidth < (navLabelWidth + 12.dp) * 5
        Scaffold(
            // The route already has a heading. On short landscape windows,
            // reclaim the redundant app bar and let Scaffold apply safe insets.
            contentWindowInsets=safeBars,
            topBar={if(!shortWindow) TopAppBar(title={Text(stringResource(R.string.app_name))},
                expandedHeight=if(page==Page.SEARCH && useUnifiedSearch) 48.dp else 64.dp)},
            bottomBar={
                if (!wide) {
                    if (compactLabels) Box(Modifier.heightIn(max=bottomLimit)) {
                        CompactBottomNavigation(page.name) { selected=it }
                    }
                    else NavigationBar {
                        Page.entries.forEach { item ->
                            val label=stringResource(item.title)
                            NavigationBarItem(selected=page==item,onClick={selected=item.name},
                                modifier=Modifier.testTag("nav-"+item.name),
                                icon={Icon(item.icon,contentDescription=null)},
                                label={Text(label,maxLines=2,textAlign=TextAlign.Center)},alwaysShowLabel=true)
                        }
                    }
                }
            }
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                if(labeledRail) CompactLandscapeNavigation(page.name, widthLimit=railLimit) { selected=it }
                else if(wide) NavigationRail {
                    Page.entries.forEach { item ->
                        NavigationRailItem(selected=page==item,onClick={selected=item.name},
                            modifier=Modifier.testTag("nav-"+item.name),
                            icon={Icon(item.icon,contentDescription=if(page==item) null else stringResource(item.title))},
                            label={Text(stringResource(item.title),maxLines=2)},alwaysShowLabel=false)
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight(),contentAlignment=Alignment.TopCenter) {
                    Box(Modifier.widthIn(max=840.dp).fillMaxWidth().fillMaxHeight()) {
                        routeState.SaveableStateProvider(page.name) {
                            val modifier=Modifier.fillMaxSize().testTag("route-"+page.name)
                            when(page) {
                                Page.SEARCH -> {
                                    val provider=searchProvider
                                    if(provider==null) Column(modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                                        Text(stringResource(R.string.search),style=MaterialTheme.typography.headlineSmall)
                                        Text(stringResource(R.string.search_empty))
                                    } else if (useUnifiedSearch) {
                                        ProviderSearchScreen(provider,app.coverLoader,queue,settings,
                                            unifiedSearch.actions,searchScope,unifiedSearch.actions.scroll,
                                            unifiedQuery,{unifiedQuery=it},jobs.value.orEmpty(),modifier,
                                            sources=searchSources,unified=unifiedSearch,selectedIds=unifiedSourceIds,
                                            onSelectSources={ app.settings.setSearchSources(it) }) { selected=Page.DOWNLOADS.name }
                                    } else key(provider.id) {
                                        searchQueryState.SaveableStateProvider(provider.id) {
                                            var searchQuery by rememberSaveable { mutableStateOf("") }
                                            val searchState=searchSessions.forProvider(provider.id)
                                            ProviderSearchScreen(provider,app.coverLoader,queue,settings,
                                                searchState,searchScope,searchState.scroll,searchQuery,{searchQuery=it},jobs.value.orEmpty(),modifier,
                                                sources=searchSources,onSelectSource={selectedSourceId=it}) { selected=Page.DOWNLOADS.name }
                                        }
                                    }
                                }
                                Page.DOWNLOADS,Page.LIBRARY -> {
                                    val snapshot=jobs.value
                                    if(snapshot==null) Column(modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                                        Text(stringResource(page.title),Modifier.semantics { heading() },style=MaterialTheme.typography.headlineSmall)
                                        LinearProgressIndicator(Modifier.fillMaxWidth())
                                    } else if(page==Page.DOWNLOADS) DownloadsScreen(queue,app.coverLoader,snapshot,downloadsScroll,modifier,app.providers,
                                        targetJobId=targetDownloadId ?: localDownloadTarget,
                                        onTargetOpened={localDownloadTarget=null;onTargetOpened()})
                                    else MyBooksScreen(snapshot,app.coverLoader,libraryScroll,modifier,app.providers,
                                        accountSources=app.providers.all().filter { app.accountUis.get(it.id)!=null },
                                        queue=queue,settings=settings,scope=searchScope,
                                        onAccounts={ catalogOpened=it;selected=Page.CATALOGS.name },
                                        onDownloads={ selected=Page.DOWNLOADS.name },
                                        onOpenDownload={id -> localDownloadTarget=id;selected=Page.DOWNLOADS.name},
                                        requestedSourceId=requestedLibrarySource,onRequestedSourceHandled={requestedLibrarySource=null})
                                }
                                Page.CATALOGS,Page.SETTINGS -> {
                                    val scroll=if(page==Page.SETTINGS) settingsScroll else if(openedProvider!=null) accountScroll else catalogsScroll
                                    Column(modifier.verticalScroll(scroll).padding(horizontal=if(page==Page.SETTINGS) 12.dp else 20.dp,vertical=if(page==Page.SETTINGS) 8.dp else 20.dp),
                                        verticalArrangement=Arrangement.spacedBy(if(page==Page.SETTINGS) 8.dp else 16.dp)) {
                                        Text(stringResource(page.title),Modifier.semantics { heading() },style=MaterialTheme.typography.headlineSmall)
                                        if(page==Page.SETTINGS) SettingsScreen(app.settings,app.downloadStorage,settings,
                                            onOpenAccounts={catalogOpened=null;selected=Page.CATALOGS.name},
                                            onOpenSearch={selected=Page.SEARCH.name})
                                        else CatalogsScreen(app.providers,app.accountUis,catalogCount,openedProvider?.id,{catalogOpened=it},onSourceLogin,
                                            onSourceLibrary={id -> requestedLibrarySource=id;selected=Page.LIBRARY.name})
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Short landscape windows use a labeled, independently scrollable rail.
 * Keep at least 48 dp targets and allow localized labels to wrap at large font scales. */
@Composable
internal fun CompactLandscapeNavigation(selected: String,
    widthLimit: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp.Infinity,onSelect: (String)->Unit) {
    val labels = Page.entries.map { stringResource(it.title) }
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val longest = labels.maxOf { measurer.measure(it, style = style).size.width }
    // Outer 8 dp + inner 16 dp + icon 24 dp + spacing 8 dp + rounding margin.
    val railWidth = minOf(widthLimit,maxOf(144.dp, with(density) { longest.toDp() } + 60.dp))
    Surface(color=MaterialTheme.colorScheme.surfaceContainer,modifier=Modifier.width(railWidth).fillMaxHeight()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).selectableGroup().padding(horizontal=4.dp,vertical=4.dp),
            verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Page.entries.forEach { item ->
                val active=selected==item.name
                val label=stringResource(item.title)
                val foreground=if(active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                Surface(color=if(active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                    shape=MaterialTheme.shapes.large,
                    modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("nav-"+item.name)
                        .selectable(selected=active,role=Role.Tab,onClick={onSelect(item.name)})) {
                    Row(Modifier.padding(horizontal=8.dp,vertical=4.dp),
                        verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Icon(item.icon,contentDescription=null,tint=foreground)
                        Text(label,Modifier.weight(1f),style=MaterialTheme.typography.labelLarge,color=foreground)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(repository: SettingsRepository, storage: DownloadStorage, settings: AppSettings,
    onOpenAccounts:()->Unit={},onOpenSearch:()->Unit={}) {
    val scope = rememberCoroutineScope()
    var error by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun save(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = false
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) save { repository.selectFolder(uri) }
    }
    var pickingExportSlot by rememberSaveable { mutableStateOf<String?>(null) }
    val exportPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val slot=ExportSlot.entries.firstOrNull { it.name==pickingExportSlot }
        pickingExportSlot=null
        if(uri!=null && slot!=null) save { repository.selectFolder(uri,slot) }
    }
    val themes=listOf(AppTheme.SYSTEM to R.string.system_default,AppTheme.LIGHT to R.string.light,AppTheme.DARK to R.string.dark)
    val current=AppCompatDelegate.getApplicationLocales().toLanguageTags()
    val languages=listOf("" to R.string.system_default,"ru" to R.string.russian,"en" to R.string.english)
    val folder = settings.folderUri
    var folderLabel by remember(folder) { mutableStateOf(folder.orEmpty()) }
    var probeStatus by remember(folder) { mutableStateOf<Int?>(null) }
    var permissionRevision by remember { mutableIntStateOf(0) }
    val legacyPermission = remember(folder, permissionRevision) { storage.requiresLegacyPermission(folder) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionRevision++
        probeStatus = if (granted) null else R.string.storage_permission_missing
    }
    LaunchedEffect(folder) {
        if (folder != null) folderLabel = storage.folderLabel(folder)
    }
    var folderExpanded by rememberSaveable { mutableStateOf(false) }
    val themeSummary=stringResource(themes.first { it.first==settings.theme }.second)
    val localeSummary=stringResource(languages.firstOrNull { it.first==current }?.second ?: R.string.system_default)
    val folderValue=if(folder==null) stringResource(R.string.storage_default) else folderLabel
    val folderWarning=folder!=null && !repository.hasFolderAccess(folder) || legacyPermission
    val storageSummary=if(folderWarning) stringResource(R.string.settings_storage_attention,folderValue) else folderValue
    val defaultProfile=AudioProfiles.resolveDefault(settings.defaultAudioProfile,settings.audioProfiles,BuildConfig.MP3_NATIVE)
    SettingsSection("appearance",stringResource(R.string.settings_appearance_group),
        "$themeSummary · $localeSummary",Icons.Default.Settings) {
        CompactSettingChoice(stringResource(R.string.appearance),settings.theme,themes,!busy,
            modifier=Modifier.testTag("settings-theme")) { theme -> save { repository.setTheme(theme) } }
        CompactSettingChoice(stringResource(R.string.language),current,languages,!busy,
            modifier=Modifier.testTag("settings-language")) { tag ->
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
        }
    }
    SettingsSection("downloads",stringResource(R.string.settings_download_group),
        stringResource(R.string.settings_parallel_summary,settings.parallelDownloads),Icons.Default.KeyboardArrowDown) {
        val decrease=stringResource(R.string.parallel_decrease)
        val increase=stringResource(R.string.parallel_increase)
        val currentLimit=stringResource(R.string.parallel_current,settings.parallelDownloads,MAX_PARALLEL_DOWNLOADS)
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("settings-parallel"),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.parallel_downloads),modifier=Modifier.weight(1f),
                style=MaterialTheme.typography.bodyMedium)
            IconButton(modifier=Modifier.size(48.dp).semantics { contentDescription=decrease },enabled=!busy && settings.parallelDownloads>1,
                onClick={save { repository.setParallelDownloads(settings.parallelDownloads-1) }}) {
                Text("−",style=MaterialTheme.typography.titleLarge)
            }
            Text(settings.parallelDownloads.toString(),style=MaterialTheme.typography.titleMedium,
                modifier=Modifier.semantics { contentDescription=currentLimit })
            IconButton(modifier=Modifier.size(48.dp).semantics { contentDescription=increase },enabled=!busy && settings.parallelDownloads<MAX_PARALLEL_DOWNLOADS,
                onClick={save { repository.setParallelDownloads(settings.parallelDownloads+1) }}) {
                Text("+",style=MaterialTheme.typography.titleLarge)
            }
        }
        Text(stringResource(R.string.parallel_downloads_note),style=MaterialTheme.typography.bodySmall,
            color=MaterialTheme.colorScheme.onSurfaceVariant)
        DownloadBatterySettings()
        DownloadNotificationSettings()
    }
    SettingsSection("storage",stringResource(R.string.settings_storage_group),storageSummary,Icons.Default.List) {
        CompactSettingDisclosure(stringResource(R.string.download_folder),
            if(folder==null) stringResource(R.string.storage_default) else folderLabel,
            expanded=folderExpanded,onToggle={folderExpanded=!folderExpanded},modifier=Modifier.testTag("settings-folder"))
        if (folderExpanded && folder == null) Text(stringResource(R.string.storage_default_note), style = MaterialTheme.typography.bodySmall)
        if (folderExpanded) Text(stringResource(R.string.storage_previous_folders_note),
            style = MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if (folder != null && !repository.hasFolderAccess(folder)) {
            Text(stringResource(R.string.folder_lost), color = MaterialTheme.colorScheme.error)
        }
        if (legacyPermission) {
            Text(stringResource(R.string.storage_permission_missing), color = MaterialTheme.colorScheme.error)
            Button(enabled = !busy, onClick = {
                permission.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }) { Text(stringResource(R.string.storage_permission_grant)) }
        }
        if(folderExpanded) {
        Button(onClick = {
            try { picker.launch(folder?.let { android.net.Uri.parse(it) }) }
            catch (_: Exception) { error = true }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.choose_folder)) }
        if (folder != null) OutlinedButton(onClick = { save { repository.clearFolder() } }, enabled = !busy,
            modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.storage_reset))
        }
        OutlinedButton(enabled = !busy && !legacyPermission, modifier = Modifier.fillMaxWidth(), onClick = {
            probeStatus = null
            save {
                try {
                    storage.probe(folder)
                    probeStatus = R.string.storage_probe_ok
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { probeStatus = R.string.storage_probe_failed }
            }
        }) { Text(stringResource(R.string.storage_probe)) }
        }
        probeStatus?.let { Text(stringResource(it), color = if (it == R.string.storage_probe_ok)
            MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
        HorizontalDivider()
        ExportSettingsEditor(settings.exports,folder,folderValue,!busy,
            onSeparate={value->save { repository.setExportSeparate(value) }},
            onSave={slot,rule->save { repository.setExportRule(slot,rule) }},
            onRootDefault={slot,inherit->save { repository.setExportRootDefault(slot,inherit) }},
            onPickRoot={slot->
                pickingExportSlot=slot.name
                try { exportPicker.launch(settings.exports.rootFor(slot,folder)?.let { android.net.Uri.parse(it) }) }
                catch(_: Exception) { pickingExportSlot=null;error=true }
            },
            folderLabel={uri->storage.folderLabel(uri)},hasAccess={repository.hasFolderAccess(it)})
    }
    SettingsSection("audio",stringResource(R.string.settings_audio_group),
        profileLabel(defaultProfile.id,settings.audioProfiles),Icons.Default.PlayArrow) {
        AudioProfilesSection(settings, enabled = !busy,
            onSave = { profile -> save { repository.upsertAudioProfile(profile) } },
            onDelete = { id -> save { repository.deleteAudioProfile(id) } },
            onDefault = { id -> save { repository.setDefaultAudioProfile(id) } })
    }
    SettingsSection("sources",stringResource(R.string.settings_sources_group),
        stringResource(R.string.settings_sources_summary),Icons.Default.Search) {
        OutlinedButton(onClick=onOpenAccounts,modifier=Modifier.fillMaxWidth().testTag("settings-open-accounts")) {
            Text(stringResource(R.string.settings_open_accounts))
        }
        OutlinedButton(onClick=onOpenSearch,modifier=Modifier.fillMaxWidth().testTag("settings-open-search")) {
            Text(stringResource(R.string.settings_open_search))
        }
    }
    SettingsSection("about",stringResource(R.string.settings_about_group),
        BuildConfig.VERSION_NAME,Icons.Default.Info) {
        Text(stringResource(R.string.version, BuildConfig.VERSION_NAME),style=MaterialTheme.typography.bodyMedium,modifier=Modifier.testTag("settings-version"))
        ProjectLicenseSection()
        if (BuildConfig.MP3_NATIVE) LameNoticeSection()
    }
    if (error) Text(stringResource(R.string.settings_error), color = MaterialTheme.colorScheme.error)
}

/** One accessible radio target for the entire row, including its label and empty space. */
@Composable
internal fun SettingsRadioRow(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick
            )
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(16.dp))
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
        )
    }
}

