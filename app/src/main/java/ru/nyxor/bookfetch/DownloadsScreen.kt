package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Clear
import java.text.Collator
import java.util.Locale
import androidx.compose.material.icons.filled.MoreVert
import coil.ImageLoader
import ru.nyxor.bookfetch.provider.ProviderRegistry
import ru.nyxor.bookfetch.provider.BookReference
import coil.compose.AsyncImage
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadsScreen(queue: DownloadQueue, imageLoader: ImageLoader,jobs: List<DownloadJobEntity>,
    scroll: LazyListState,modifier: Modifier, providers: ProviderRegistry = ProviderRegistry(),
    targetJobId: String?=null,onTargetOpened:()->Unit={}) {
    val engineError by queue.engineError.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val language = LocalConfiguration.current.locales[0].language
    var error by remember { mutableStateOf(false) }
    val busy = remember { mutableStateMapOf<String, Boolean>() }
    val removing by queue.removing.collectAsStateWithLifecycle()
    val removalErrors by queue.removalErrors.collectAsStateWithLifecycle()
    fun isBusy(id: String) = busy[id] == true || id in removing
    var pendingCancel by remember { mutableStateOf<String?>(null) }
    var pendingRetry by remember { mutableStateOf<String?>(null) }
    var pendingRetryMissing by remember { mutableStateOf(false) }
    var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteFiles by rememberSaveable { mutableStateOf(false) }
    fun change(id: String, action: suspend () -> Unit) {
        if (isBusy(id)) return
        busy[id] = true
        error = false
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy.remove(id) }
        }
    }
    val cancelling=jobs.firstOrNull { it.id==pendingCancel && QueueStates.canCancel(it) && it.id !in removing }
    LaunchedEffect(pendingCancel,cancelling?.id) {
        if(pendingCancel!=null && cancelling==null) pendingCancel=null
    }
    cancelling?.let { row ->
        DestructiveConfirmation(
            title=stringResource(R.string.queue_cancel_title),
            message=stringResource(R.string.queue_cancel_warning,row.title),
            confirmLabel=stringResource(R.string.queue_cancel_confirm),
            enabled=!isBusy(row.id),
            onDismiss={pendingCancel=null},
            onConfirm={
                pendingCancel=null
                change(row.id) { queue.cancel(row.id) }
            },
            detail={
                if(QueueStates.canPause(row)) Text(stringResource(R.string.queue_cancel_pause_hint),
                    style=MaterialTheme.typography.bodySmall)
            }
        )
    }
    val retrying=jobs.firstOrNull { it.id==pendingRetry && queue.hasHandler(it.providerId) &&
        (if(pendingRetryMissing) it.state==QueueStates.COMPLETED && !it.outputUri.isNullOrBlank()
         else QueueStates.canRetry(it)) && it.id !in removing }
    LaunchedEffect(pendingRetry,retrying?.id) {
        if(pendingRetry!=null && retrying==null) pendingRetry=null
    }
    retrying?.let { row ->
        val id=row.id
        AlertDialog(onDismissRequest = { pendingRetry = null },
            title = { Text(stringResource(R.string.queue_retry)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DownloadConfirmationIdentity(row.title,savedKindLabel(row),when { row.isAudio -> null; row.isComic -> comicFormatLabel(row); else -> row.ebookFormat?.let { ru.nyxor.bookfetch.provider.EbookFormat.fromId(it) }?.let(::ebookFormatLabel) ?: "EPUB" })
                    Text(stringResource(if(pendingRetryMissing) R.string.queue_redownload_warning else R.string.queue_retry_warning))
                    Text(stringResource(when {row.isAudio -> R.string.audio_confirm; row.isComic -> R.string.comic_confirm; else -> R.string.epub_confirm}))
                    if(row.isComic && row.ebookFormat != "pdf") Text(stringResource(R.string.cbz_cdn_notice))
                    if (row.isAudio) {
                        if (row.providerId != "litres") Text(stringResource(R.string.audio_quality_preference, stringResource(audioQualityLabel(AudioQuality.fromStored(row.audioQuality)))))
                        else audioSourceVariantLabel(row.audioQuality)?.let { Text(stringResource(R.string.audio_source_variant_value,it)) }
                        Text(audioJobOutputLabel(row))
                    }
                }
            },
            confirmButton = { TextButton(enabled = !isBusy(id), onClick = {
                val missing=pendingRetryMissing
                pendingRetry = null
                change(id) {
                    val accepted=if(missing) queue.retryMissing(id,row.outputUri,true) {
                        SavedBookAccess.presence(context,it)
                    } else {
                        queue.retry(id, exportAuthorized = true)
                        true
                    }
                    if(accepted) DownloadForegroundService.requestStart(context, queue)
                    else error=true
                }
            }) { Text(stringResource(R.string.queue_retry)) } },
            dismissButton = { TextButton(onClick = { pendingRetry = null }) {
                Text(stringResource(R.string.search_cancel_action))
            } })
    }
    val deleting = jobs.firstOrNull { it.id == pendingDelete && QueueStates.canRemove(it.state) && it.id !in removing }
    LaunchedEffect(pendingDelete,deleting?.id) {
        if(pendingDelete!=null && deleting==null) {
            pendingDelete=null
            deleteFiles=false
        }
    }
    deleting?.let { row ->
        val canDeleteFile = QueueStates.canDeleteFile(row)
        AlertDialog(onDismissRequest = { pendingDelete = null; deleteFiles = false },
            title = { Text(stringResource(R.string.queue_delete_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.queue_delete_confirm, row.title))
                    if(row.errorCode=="publication_uncertain") Text(stringResource(R.string.queue_publication_uncertain),
                        style=MaterialTheme.typography.bodySmall)
                    if(row.state!=QueueStates.COMPLETED) Text(stringResource(R.string.queue_delete_partial_warning),
                        style=MaterialTheme.typography.bodySmall)
                    if(row.state==QueueStates.COMPLETED) Text(stringResource(R.string.queue_delete_library_note),
                        style=MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value = deleteFiles && canDeleteFile, enabled = canDeleteFile,
                            role = Role.Checkbox, onValueChange = { deleteFiles = it }),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = deleteFiles && canDeleteFile, enabled = canDeleteFile, onCheckedChange = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.queue_delete_files))
                    }
                    Text(stringResource(if (canDeleteFile && deleteFiles) R.string.queue_delete_file_warning
                        else if (canDeleteFile || row.errorCode=="publication_uncertain") R.string.queue_delete_keep else R.string.queue_delete_no_file),
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(enabled = !isBusy(row.id), onClick = {
                val removeFile = canDeleteFile && deleteFiles
                pendingDelete = null
                deleteFiles = false
                queue.requestRemove(row.id, removeFile)
            },modifier=Modifier.testTag("delete-confirm")) {
                Text(stringResource(if(canDeleteFile && deleteFiles) R.string.queue_remove_record_files else R.string.queue_remove_record),
                    color=MaterialTheme.colorScheme.error)
            } },
            dismissButton = { TextButton(onClick = { pendingDelete = null; deleteFiles = false }) {
                Text(stringResource(R.string.search_cancel_action))
            } })
    }
    val activeCount = jobs.count { it.state in setOf(QueueStates.RUNNING, QueueStates.CANCELLING, QueueStates.PAUSING) }
    val queuedCount = jobs.count { it.state == QueueStates.QUEUED && queue.hasHandler(it.providerId) }
    val sections=remember(jobs) { downloadSections(jobs) }
    var sectionName by rememberSaveable { mutableStateOf(DownloadSectionFilter.ALL.name) }
    val sectionFilter=DownloadSectionFilter.fromStored(sectionName)
    val visibleSections=sections.filter { sectionFilter.matches(it.first) }
    // A cold route is only composed after the first real queue snapshot.
    // Use the record's actual current section; never retry automatically.
    LaunchedEffect(targetJobId) {
        val id=targetJobId ?: return@LaunchedEffect
        val section=sections.firstOrNull { (_,rows) -> rows.any { it.id==id } }
        val filter=DownloadSectionFilter.entries.firstOrNull { it.label==section?.first }
            ?: DownloadSectionFilter.PROBLEMS
        sectionName=filter.name
        val index=section?.second?.indexOfFirst { it.id==id } ?: -1
        scroll.requestScrollToItem(if(index>=0) index+2 else 0)
        onTargetOpened()
    }
    LazyColumn(modifier=modifier,state=scroll,contentPadding=PaddingValues(horizontal=12.dp,vertical=8.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item(key="downloads-header",contentType="header") {
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.downloads),style=MaterialTheme.typography.headlineSmall)
                DownloadListControls(sections,sectionFilter,activeCount,queuedCount,onSelect={
                    sectionName=it.name
                    scroll.requestScrollToItem(0)
                }) {
                    Text(stringResource(R.string.queue_process_note), style = MaterialTheme.typography.bodySmall)
                    DownloadBatterySettings()
                    DownloadNotificationSettings()
                }
                if (queuedCount > 0) {
                    Button(onClick = { DownloadForegroundService.requestStart(context, queue) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.queue_start))
                    }
                }
                if (error) Text(stringResource(R.string.queue_error), color = MaterialTheme.colorScheme.error)
                if (engineError) Text(stringResource(R.string.download_service_failed), color = MaterialTheme.colorScheme.error)
                if (jobs.isEmpty()) Text(stringResource(R.string.queue_empty))
                else if(visibleSections.all { it.second.isEmpty() })
                    Text(stringResource(R.string.download_section_empty),modifier=Modifier.testTag("download-filter-empty"))
            }
        }
        visibleSections.forEach { (heading,rows) ->
            if(rows.isNotEmpty()) item(key="section-"+heading,contentType="heading") {
                Text(stringResource(R.string.search_category_count,stringResource(heading),rows.size),
                    style=MaterialTheme.typography.titleMedium)
            }
            items(rows,key={"job-"+it.id},contentType={"job"}) { job ->
                val presence=rememberSavedOutputPresence(job,job.id in removing)
                DownloadQueueCard(job,imageLoader,providers,language,queue.hasHandler(job.providerId),
                    isBusy(job.id),removing[job.id],removalErrors[job.id],
                    onPause={change(job.id) { queue.pause(job.id) }},
                    onResume={change(job.id) {
                        queue.resume(job.id)
                        DownloadForegroundService.requestStart(context, queue)
                    }},
                    onCancel={pendingCancel=job.id},onRetry={pendingRetryMissing=job.state==QueueStates.COMPLETED;pendingRetry=job.id},
                    onRemove={deleteFiles=false;pendingDelete=job.id},presence=presence)
            }
        }
    }
}

internal enum class DownloadSectionFilter(val label: Int) {
    ALL(R.string.search_category_all),
    ACTIVE(R.string.download_section_active),
    PROBLEMS(R.string.download_section_problems),
    READY(R.string.download_section_ready);

    fun matches(heading: Int) = this==ALL || label==heading
    companion object {
        fun fromStored(value: String) = entries.firstOrNull { it.name==value } ?: ALL
    }
}

/** Counts and the selector stay visible; optional system settings do not
 * consume the first viewport until explicitly expanded. */
@Composable
internal fun DownloadListControls(sections: List<Pair<Int,List<DownloadJobEntity>>>,
    selected: DownloadSectionFilter,active: Int,queued: Int,
    onSelect: (DownloadSectionFilter)->Unit,settings: @Composable ColumnScope.()->Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val count=sections.filter { selected.matches(it.first) }.sumOf { it.second.size }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.queue_counts,active,queued),style=MaterialTheme.typography.bodyMedium)
        val problems=sections.firstOrNull { it.first==R.string.download_section_problems }?.second?.size ?: 0
        if(selected==DownloadSectionFilter.ACTIVE && problems>0) TextButton(
            onClick={onSelect(DownloadSectionFilter.PROBLEMS)},
            modifier=Modifier.heightIn(min=48.dp).testTag("download-problems-shortcut")) {
            Text(stringResource(R.string.search_category_count,
                stringResource(R.string.download_section_problems),problems))
        }
        CompactSettingMenu(stringResource(R.string.download_filter_label),
            stringResource(R.string.search_category_count,stringResource(selected.label),count),true,
            modifier=Modifier.testTag("download-filter")) { close ->
            DownloadSectionFilter.entries.forEach { option ->
                val optionCount=sections.filter { option.matches(it.first) }.sumOf { it.second.size }
                DropdownMenuItem(text={Text(stringResource(R.string.search_category_count,
                    stringResource(option.label),optionCount))},
                    modifier=Modifier.testTag("download-filter-"+option.name),
                    onClick={close();onSelect(option)})
            }
        }
        CompactSettingDisclosure(stringResource(R.string.download_extra_settings),null,expanded,
            onToggle={expanded=!expanded},modifier=Modifier.testTag("download-extra-settings"))
        if(expanded) Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp),content=settings)
    }
}

/** Only composed rows are checked; repeat on returning from a file manager. */
@Composable
private fun rememberSavedOutputPresence(job: DownloadJobEntity,removing: Boolean): SavedOutputPresence? {
    if(job.state!=QueueStates.COMPLETED || removing || job.outputUri.isNullOrBlank()) return null
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var revision by remember(job.id,job.outputUri) { mutableIntStateOf(0) }
    DisposableEffect(lifecycle,job.id,job.outputUri) {
        val observer=LifecycleEventObserver { _,event -> if(event==Lifecycle.Event.ON_RESUME) revision++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var presence by remember(job.id,job.outputUri,revision) { mutableStateOf<SavedOutputPresence?>(null) }
    LaunchedEffect(job.id,job.outputUri,revision) { presence=SavedBookAccess.presence(context,job) }
    return presence
}

/** Shared queue card for every provider. Queue mutations remain in DownloadsScreen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadQueueCard(job: DownloadJobEntity,imageLoader: ImageLoader,
    providers: ProviderRegistry,language: String,sourceAvailable: Boolean,busy: Boolean,
    removing: Boolean?,removalError: String?,onPause:()->Unit,onResume:()->Unit,
    onCancel:()->Unit,onRetry:()->Unit,onRemove:()->Unit,presence: SavedOutputPresence?=null,
    transferTiming: @Composable (DownloadJobEntity)->TransferTimingSample? = { QueueTransferTiming(it) }) {
    val stable=stableQueueCard(job)
    val canRemove=QueueStates.canRemove(job.state) && removing==null
    var menu by remember(job.id) { mutableStateOf(false) }
    LaunchedEffect(canRemove,busy) { if(!canRemove || busy) menu=false }
    Card(Modifier.fillMaxWidth().testTag("download-card-"+job.id)) {
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.Top) {
                // At accessibility font sizes give the complete title and
                // source name the width normally occupied by decorative art.
                if((!stable && job.state!=QueueStates.COMPLETED) || LocalDensity.current.fontScale<1.8f)
                    DownloadCover(job,imageLoader,providers,compact=true)
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                    Text(job.title,style=MaterialTheme.typography.titleMedium)
                    val sourceName=providers.get(job.providerId)?.displayName(language) ?: job.providerId
                    Text(sourceName+" · "+stringResource(savedKindLabel(job)),
                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    if(job.state==QueueStates.COMPLETED) SavedOutputSummary(job)
                }
                if(canRemove) Box {
                    IconButton(enabled=!busy,onClick={menu=true},modifier=Modifier.size(48.dp).testTag("download-more-"+job.id)) {
                        Icon(Icons.Default.MoreVert,contentDescription=stringResource(R.string.queue_more_actions))
                    }
                    DropdownMenu(expanded=menu && !busy,onDismissRequest={menu=false}) {
                        DropdownMenuItem(text={Text(stringResource(R.string.queue_remove))},
                            modifier=Modifier.testTag("delete-job-"+job.id),onClick={menu=false;onRemove()})
                    }
                } else if(stable) Spacer(Modifier.size(48.dp))
            }
            val timing=if(job.state==QueueStates.RUNNING && job.stage=="download") transferTiming(job) else null
            if(job.state==QueueStates.COMPLETED) SavedOutputWarnings(job)
            else DownloadJobSummary(job,queueCard=true,queueTiming=timing)
            if(!sourceAvailable && job.state!=QueueStates.COMPLETED)
                Text(stringResource(R.string.queue_source_missing),style=MaterialTheme.typography.bodySmall)
            if(job.state==QueueStates.COMPLETED && removing==null) {
                when(presence) {
                    SavedOutputPresence.MISSING -> Text(stringResource(R.string.queue_output_missing),
                        color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                    SavedOutputPresence.PARTIAL -> Text(stringResource(R.string.queue_output_partial),
                        color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                    SavedOutputPresence.UNKNOWN -> Text(stringResource(R.string.queue_output_unknown),
                        style=MaterialTheme.typography.bodySmall)
                    else -> Unit
                }
                if(presence!=SavedOutputPresence.MISSING) SavedBookActions(job)
                if(!sourceAvailable && presence?.allowsRedownload==true)
                    Text(stringResource(R.string.queue_source_missing),style=MaterialTheme.typography.bodySmall)
            }
            removalError?.let { code ->
                Text(stringResource(if(code=="delete_file") R.string.queue_delete_failed else R.string.queue_error),
                    color=MaterialTheme.colorScheme.error)
            }
            if(removing!=null) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp)
                    Text(stringResource(if(removing) R.string.queue_deleting_files else R.string.queue_deleting_record))
                }
            } else {
                val pause=QueueStates.canPause(job)
                val resume=sourceAvailable && QueueStates.canResume(job) && job.exportAuthorized
                val cancel=QueueStates.canCancel(job)
                if(job.state==QueueStates.FAILED && resume && QueueStates.canRetry(job))
                    Text(stringResource(R.string.queue_resume_or_restart),style=MaterialTheme.typography.bodySmall)
                val retry=sourceAvailable && (QueueStates.canRetry(job) ||
                    (job.state==QueueStates.COMPLETED && presence?.allowsRedownload==true))
                if(stable) StableDownloadActions(job.id,pause,resume,cancel,busy,onPause,onResume,onCancel)
                else if(pause || resume || cancel || retry) FlowRow(Modifier.fillMaxWidth(),
                    horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                    if(pause) OutlinedButton(enabled=!busy,onClick=onPause,modifier=Modifier.testTag("pause-job-"+job.id)) {
                        Text(stringResource(R.string.queue_pause))
                    }
                    if(resume) Button(enabled=!busy,onClick=onResume,modifier=Modifier.testTag("resume-job-"+job.id)) {
                        Text(stringResource(R.string.queue_resume))
                    }
                    if(cancel) OutlinedButton(enabled=!busy,onClick=onCancel,modifier=Modifier.testTag("cancel-job-"+job.id)) {
                        Text(stringResource(R.string.queue_cancel_action))
                    }
                    if(retry) Button(enabled=!busy,onClick=onRetry,modifier=Modifier.testTag("retry-job-"+job.id)) {
                        Text(stringResource(R.string.queue_retry))
                    }
                }
            }
        }
    }
}

internal fun downloadSections(jobs: List<DownloadJobEntity>): List<Pair<Int,List<DownloadJobEntity>>> {
    val problems=setOf(QueueStates.FAILED,QueueStates.CANCELED,QueueStates.INTERRUPTED)
    return listOf(
        R.string.download_section_active to jobs.filter { it.state!=QueueStates.COMPLETED && it.state !in problems },
        R.string.download_section_problems to jobs.filter { it.state in problems },
        R.string.download_section_ready to jobs.filter { it.state==QueueStates.COMPLETED }
    )
}

internal enum class SavedLibraryKind(val label: Int) {
    ALL(R.string.search_category_all),
    TEXT(R.string.search_category_short_books),
    AUDIO(R.string.search_category_audio),
    COMIC(R.string.search_category_comic),
    SERIAL(R.string.search_category_short_serial);
    fun matches(job: DownloadJobEntity): Boolean = when(this) {
        ALL -> true
        TEXT -> job.bookKind == ru.nyxor.bookfetch.provider.BookKind.TEXT
        AUDIO -> job.isAudio
        COMIC -> job.isComic
        SERIAL -> job.isSerial
    }
    companion object {
        fun fromStored(value: String) = entries.firstOrNull { it.name == value } ?: ALL
    }
}

internal enum class SavedLibrarySort(val label: Int) {
    RECENT(R.string.saved_library_sort_recent),
    TITLE_ASC(R.string.account_library_sort_alphabet),
    TITLE_DESC(R.string.account_library_sort_descending);
    companion object {
        fun fromStored(value: String) = entries.firstOrNull { it.name == value } ?: RECENT
    }
}

/** Only completed records belong to the local library. Filtering and sorting
 * are presentation operations; no record, output URI or identity is modified. */
internal fun filterSavedLibraryJobs(jobs: List<DownloadJobEntity>, kind: SavedLibraryKind,
    query: String, sort: SavedLibrarySort, locale: Locale): List<DownloadJobEntity> {
    val term = query.trim()
    val shown = jobs.filter { it.state == QueueStates.COMPLETED &&
        kind.matches(it) && it.title.contains(term, ignoreCase = true) }
    if (sort == SavedLibrarySort.RECENT)
        return shown.sortedWith(compareByDescending<DownloadJobEntity> { it.createdAt }.thenBy { it.id })
    val collator = Collator.getInstance(locale)
    return shown.sortedWith(Comparator { a, b ->
        val title = if (sort == SavedLibrarySort.TITLE_DESC) collator.compare(b.title, a.title)
            else collator.compare(a.title, b.title)
        if (title != 0) title else a.id.compareTo(b.id)
    })
}

@Composable
private fun SavedLibraryControls(completed: List<DownloadJobEntity>, kind: SavedLibraryKind,
    sort: SavedLibrarySort, query: String, shown: Int, onKind: (SavedLibraryKind) -> Unit,
    onSort: (SavedLibrarySort) -> Unit, onQuery: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(value = query, onValueChange = { onQuery(it.take(200)) },
            singleLine = true, label = { Text(stringResource(R.string.saved_library_search_title)) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) {
                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.search_clear))
                }
            }, modifier = Modifier.fillMaxWidth().testTag("saved-library-search"))
        CompactSettingDisclosure(stringResource(R.string.saved_library_filters),
            stringResource(kind.label) + " · " + stringResource(sort.label), expanded,
            onToggle = { expanded = !expanded }, modifier = Modifier.testTag("saved-library-filters"))
        if (expanded) {
            CompactSettingMenu(stringResource(R.string.search_category), stringResource(kind.label), true,
                modifier = Modifier.testTag("saved-library-kind")) { close ->
                SavedLibraryKind.entries.forEach { option ->
                    val count = completed.count(option::matches)
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.search_category_count,
                            stringResource(option.label), count)) },
                        modifier = Modifier.testTag("saved-library-kind-" + option.name),
                        onClick = { close(); onKind(option) })
                }
            }
            CompactSettingMenu(stringResource(R.string.account_library_sort), stringResource(sort.label), true,
                modifier = Modifier.testTag("saved-library-sort")) { close ->
                SavedLibrarySort.entries.forEach { option ->
                    DropdownMenuItem(text = { Text(stringResource(option.label)) },
                        modifier = Modifier.testTag("saved-library-sort-" + option.name),
                        onClick = { close(); onSort(option) })
                }
            }
        }
        Text(stringResource(R.string.account_library_shown, shown, completed.size),
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("saved-library-count"))
    }
}

@Composable
internal fun SavedBooksScreen(jobs: List<DownloadJobEntity>,imageLoader: ImageLoader,
    scroll: LazyListState,modifier: Modifier, providers: ProviderRegistry = ProviderRegistry(),onDownloads: ()->Unit,
    onOpenDownload: ((String)->Unit)?=null,
    onAlternate: ((BookReference)->Unit)?=null, alternateEnabled: Boolean=true,
    alternateMessages: Map<String,Int> = emptyMap()) {
    val completed=remember(jobs) { jobs.filter { it.state==QueueStates.COMPLETED } }
    var query by rememberSaveable { mutableStateOf("") }
    var kindName by rememberSaveable { mutableStateOf(SavedLibraryKind.ALL.name) }
    var sortName by rememberSaveable { mutableStateOf(SavedLibrarySort.RECENT.name) }
    val kind=SavedLibraryKind.fromStored(kindName)
    val sort=SavedLibrarySort.fromStored(sortName)
    val locale=LocalConfiguration.current.locales[0]
    val language=locale.language
    val shown=remember(jobs,kind,query,sort,locale) { filterSavedLibraryJobs(jobs,kind,query,sort,locale) }
    LazyColumn(modifier=modifier,state=scroll,contentPadding=PaddingValues(horizontal=12.dp,vertical=8.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item(key="library-header",contentType="header") {
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.library),style=MaterialTheme.typography.headlineSmall)
                if(completed.isEmpty()) Text(stringResource(R.string.library_empty))
                else {
                    SavedLibraryControls(completed,kind,sort,query,shown.size,
                        onKind={ if(kind!=it) { kindName=it.name; scroll.requestScrollToItem(0) } },
                        onSort={ if(sort!=it) { sortName=it.name; scroll.requestScrollToItem(0) } },
                        onQuery={ if(query!=it) { query=it; scroll.requestScrollToItem(0) } })
                    if(shown.isEmpty()) {
                        Text(stringResource(R.string.catalog_filter_empty))
                        TextButton(onClick={query="";kindName=SavedLibraryKind.ALL.name;scroll.requestScrollToItem(0)},
                            modifier=Modifier.testTag("saved-library-reset")) {
                            Text(stringResource(R.string.search_options_reset))
                        }
                    }
                }
            }
        }
        items(shown,key={"saved-"+it.id},contentType={"saved"}) { job ->
            val alternate=if(onAlternate!=null) savedAlternateReference(job,providers) else null
            Card(Modifier.fillMaxWidth().testTag("saved-card-"+job.id)) {
                Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        if(LocalDensity.current.fontScale<1.8f)
                            DownloadCover(job,imageLoader,providers,compact=true)
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                            Text(job.title,style=MaterialTheme.typography.titleMedium)
                            val source=providers.get(job.providerId)?.displayName(language) ?: job.providerId
                            Text(source+" · "+stringResource(savedKindLabel(job)),
                                style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
                            SavedOutputSummary(job)
                        }
                        if(alternate!=null && onAlternate!=null) SavedAlternateMenu(job.id,alternateEnabled) {
                            onAlternate(alternate)
                        }
                    }
                    if(alternate!=null) alternateMessages[unifiedBookKey(alternate)]?.let { message ->
                        Text(stringResource(message),style=MaterialTheme.typography.bodySmall,
                            modifier=Modifier.testTag("saved-alternate-message-"+job.id))
                    }
                    SavedOutputWarnings(job)
                    val presence=rememberSavedOutputPresence(job,false)
                    when(presence) {
                        SavedOutputPresence.MISSING, SavedOutputPresence.PARTIAL -> {
                            Text(stringResource(if(presence==SavedOutputPresence.MISSING)
                                R.string.queue_output_missing else R.string.queue_output_partial),
                                color=MaterialTheme.colorScheme.error,
                                modifier=Modifier.testTag("saved-missing-"+job.id))
                            TextButton(onClick={if(onOpenDownload!=null) onOpenDownload(job.id) else onDownloads()},
                                modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)
                                    .testTag("saved-view-download-"+job.id)) {
                                Text(stringResource(R.string.queue_view_record))
                            }
                        }
                        SavedOutputPresence.UNKNOWN -> Text(stringResource(R.string.queue_output_unknown),
                            style=MaterialTheme.typography.bodySmall)
                        else -> Unit
                    }
                    if(presence!=SavedOutputPresence.MISSING) SavedBookActions(job)
                }
            }
        }
        item(key="library-footer",contentType="footer") {
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.library_history_note),style=MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick=onDownloads,modifier=Modifier.fillMaxWidth()) { Text(stringResource(R.string.queue_open)) }
            }
        }
    }
}

/** Secondary action does not add another full-width row to every saved card. */
@Composable
private fun SavedAlternateMenu(id: String,enabled: Boolean,onSelect: ()->Unit) {
    var expanded by remember(id) { mutableStateOf(false) }
    Box {
        IconButton(onClick={expanded=true},enabled=enabled,
            modifier=Modifier.size(48.dp).testTag("saved-more-"+id)) {
            Icon(Icons.Default.MoreVert,contentDescription=stringResource(R.string.queue_more_actions))
        }
        DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) {
            DropdownMenuItem(text={Text(stringResource(R.string.download_other_format))},
                enabled=enabled,modifier=Modifier.heightIn(min=48.dp).testTag("saved-other-format-"+id),
                onClick={expanded=false;onSelect()})
        }
    }
}

/** Show the saved output, rather than repeating the requested conversion action.
 * Native source files and failed merges must not be described as successful merges. */
@Composable
private fun SavedOutputSummary(job: DownloadJobEntity) {
    val mode=AudioSaveMode.fromStored(job.mergeAudio,job.audioContainer)
    val mergeFailed=job.errorCode?.startsWith("audio_merge_skipped|")==true
    val format=when {
        job.isAudio -> when {
            mergeFailed -> stringResource(R.string.audio_separate)
            job.isM4aChapters -> audioJobOutputLabel(job)
            mode.transcodes -> listOfNotNull(
                stringResource(if(mode.merge) R.string.saved_mp3_single else R.string.saved_mp3_parts),
                Mp3Encoding.fromStored(job.audioEncoding)?.let { mp3EncodingLabel(it) }).joinToString(" · ")
            job.providerId=="litres" && job.audioQuality=="mobile_version_mp4" ->
                stringResource(R.string.audio_source_m4b)
            job.isOriginalAudioZip ->
                stringResource(R.string.audio_source_zip)
            mode==AudioSaveMode.M4A -> stringResource(R.string.saved_m4a_single)
            mode==AudioSaveMode.M4B -> stringResource(R.string.saved_m4b_single)
            else -> listOfNotNull(
                if(job.providerId=="litres") audioSourceVariantLabel(job.audioQuality) else null,
                stringResource(R.string.audio_separate)).joinToString(" · ")
        }
        job.isComic -> comicFormatLabel(job)
        else -> ru.nyxor.bookfetch.provider.EbookFormat.fromId(job.ebookFormat ?: "epub")
            ?.let(::ebookFormatLabel) ?: ""
    }
    Text(listOf(format,downloadSizeText(job.bytesDownloaded)).filter { it.isNotBlank() }.joinToString(" · "),
        style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("saved-output-summary"))
}

@Composable
private fun SavedOutputWarnings(job: DownloadJobEntity) {
    val mergeFailed=job.errorCode?.startsWith("audio_merge_skipped|")==true
    val tagWarning=if(mergeFailed) job.errorCode?.substringAfter('|') else job.errorCode
    if (mergeFailed) Text(stringResource(R.string.audio_merge_skipped), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    val report = remember(tagWarning) { AudioTagDiagnostics.decode(tagWarning) }
    if (report != null) {
        Text(stringResource(R.string.audio_tags_report, report.skipped, report.total),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        for (reason in report.reasons) {
            val label = stringResource(when (reason.code) {
                "id3_header" -> R.string.audio_tags_id3_header
                "metadata_limit" -> R.string.audio_tags_metadata_limit
                "mp4_movie" -> R.string.audio_tags_mp4_movie
                "mp4_meta" -> R.string.audio_tags_mp4_meta
                "mp4_fragmented" -> R.string.audio_tags_mp4_fragmented
                "mp4_top" -> R.string.audio_tags_mp4_top
                "chapter_limit" -> R.string.audio_tags_chapter_limit
                "book_limit" -> R.string.audio_tags_book_limit
                "validation" -> R.string.audio_tags_validation
                "validation_protected" -> R.string.audio_tags_validation_protected
                "cover_skipped" -> R.string.audio_tags_cover_skipped
                "merged_text_unreadable" -> R.string.audio_tags_merged_text_unreadable
                "merged_author_missing" -> R.string.audio_tags_merged_author_missing
                "merged_chapters_limit" -> R.string.audio_tags_merged_chapters_limit
                else -> R.string.audio_tags_structure
            })
            Text(stringResource(R.string.audio_tags_reason, label, reason.count, reason.first),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    } else if (tagWarning == "audio_tags_skipped")
        Text(stringResource(R.string.audio_tags_skipped), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)

}

@Composable
private fun DownloadCover(job: DownloadJobEntity, imageLoader: ImageLoader, providers: ProviderRegistry,compact: Boolean=false) {
    val url = remember(providers, job.providerId, job.coverUrl) { providers.coverUrl(job.providerId, job.coverUrl) }
    var loaded by remember(url) { mutableStateOf(false) }
    Box(Modifier.width(if(compact) 48.dp else 64.dp).height(if(compact) 68.dp else 90.dp).clip(RoundedCornerShape(6.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (!loaded) Icon(Icons.Default.List, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (url != null) AsyncImage(model = url, imageLoader = imageLoader, contentDescription = null,
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
            onSuccess = { loaded = true }, onError = { loaded = false })
    }
}

@Composable
private fun downloadSizeText(bytes: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    val size = remember(bytes, locale) { formatDownloadSize(bytes, locale) }
    val unit = stringResource(when (size.unit) {
        DownloadSizeUnit.BYTE -> R.string.size_unit_b
        DownloadSizeUnit.KB -> R.string.size_unit_kb
        DownloadSizeUnit.MB -> R.string.size_unit_mb
        DownloadSizeUnit.GB -> R.string.size_unit_gb
        DownloadSizeUnit.TB -> R.string.size_unit_tb
        DownloadSizeUnit.PB -> R.string.size_unit_pb
        DownloadSizeUnit.EB -> R.string.size_unit_eb
    })
    return stringResource(R.string.size_value, size.number, unit)
}

@Composable
private fun mergeProgressText(job: DownloadJobEntity, fraction: Float?): String {
    val total = job.chapterTotalBytes
    val done = job.chapterBytes
    val percent = ((fraction ?: 0f) * 100).toInt().coerceIn(0,100)
    return when (job.stage) {
        "audio_merge" -> if (total != null && done != null)
            stringResource(R.string.audio_merge_progress,done.coerceIn(0,total).toInt(),total.toInt(),percent)
            else stringResource(R.string.audio_merge_stage)
        "audio_transcode" -> stringResource(job.transcodeProgressLabel,percent)
        "audio_merge_verify" -> if (fraction != null) stringResource(R.string.audio_merge_verify_progress,percent)
            else stringResource(R.string.audio_merge_verify)
        else -> stringResource(R.string.audio_merge_finalize)
    }
}

@Composable
private fun TranscodeProgress(job: DownloadJobEntity,queueCard: Boolean) {
    val chapter = job.currentChapter
    val count = job.chaptersTotal
    val part = DownloadPresentation.transcodeChapterFraction(job)
    val overall = DownloadPresentation.mergeFraction(job)
    val (now,eta) = QueueTranscodeTiming(job)
    val reused = job.transcodeReusedChapters
    if (reused != null && reused > 0 && count != null) {
        Text(stringResource(R.string.audio_transcode_reused,reused,count),style = MaterialTheme.typography.bodyMedium)
    }
    if (chapter != null && count != null) {
        Text(stringResource(R.string.audio_transcode_chapter,chapter,count), style = MaterialTheme.typography.bodyMedium)
    }
    if (chapter == null) {
        Text(stringResource(R.string.audio_transcode_cache_check),style = MaterialTheme.typography.bodySmall)
    } else if (part != null) {
        Text(stringResource(R.string.audio_transcode_chapter_percent,(part*100).toInt()), style = MaterialTheme.typography.bodySmall)
        BookFetchProgress(progress = { part }, modifier = Modifier.fillMaxWidth().then(
            if(queueCard) Modifier.testTag("download-card-progress-chapter") else Modifier))
    } else {
        Text(stringResource(R.string.audio_transcode_unknown_duration), style = MaterialTheme.typography.bodySmall)
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    job.transcodeAudioMs?.let {
        Text(stringResource(R.string.audio_transcode_audio_time,DownloadPresentation.processingTime(it)), style = MaterialTheme.typography.bodySmall)
    }
    if (overall != null) {
        Text(stringResource(R.string.audio_transcode_overall,(overall*100).toInt()),
            style = if(queueCard) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium)
        BookFetchProgress(progress = { overall }, modifier = Modifier.fillMaxWidth().then(
            if(queueCard) Modifier.testTag("download-card-progress-overall") else Modifier))
    }
    DownloadPresentation.transcodeElapsedMs(job,now)?.let { elapsed ->
        Text(stringResource(R.string.audio_transcode_elapsed,DownloadPresentation.processingTime(elapsed)), style = MaterialTheme.typography.bodySmall)
    }
    Text(when {
        overall!=null && overall>=1f -> stringResource(R.string.download_notification_finishing)
        eta!=null && eta>0 -> stringResource(R.string.audio_transcode_eta,DownloadPresentation.processingTime(eta))
        else -> stringResource(R.string.audio_transcode_eta_calculating)
    },style=MaterialTheme.typography.bodySmall)
}

/** A fixed set of adaptive slots for in-flight queue cards. Cached counters
 * remain authoritative; layout must never depend on remembering old values. */
private fun stableQueueCard(job: DownloadJobEntity) = job.state in setOf(
    QueueStates.QUEUED,QueueStates.RUNNING,QueueStates.PAUSING,QueueStates.PAUSED,QueueStates.CANCELLING)

private fun compactQueueStatus(job: DownloadJobEntity): Int = when(job.state) {
    QueueStates.QUEUED -> R.string.queue_card_queued
    QueueStates.PAUSING -> R.string.queue_card_pausing
    QueueStates.PAUSED -> R.string.queue_card_paused
    QueueStates.CANCELLING -> R.string.queue_card_cancelling
    else -> when(job.stage) {
        "audio_cache_check" -> R.string.queue_card_cache
        "audio_connect" -> R.string.queue_card_connect
        "audio_network_retry" -> R.string.queue_card_retry
        "transfer_network_retry", "metadata_network_retry" -> R.string.queue_card_retry
        "audio_verify" -> R.string.queue_card_verify
        "audio_cover" -> R.string.queue_card_cover
        "audio_metadata" -> R.string.queue_card_tags
        "audio_merge" -> R.string.queue_card_merge
        "audio_merge_finalize" -> R.string.queue_card_finalize
        "audio_merge_verify" -> R.string.queue_card_merge_verify
        "audio_transcode" -> if (job.isM4aChapters) R.string.audio_aac_stage else R.string.queue_card_transcode
        "comic_resource" -> R.string.queue_card_download
        "comic_archive_metadata" -> R.string.queue_card_metadata
        "comic_archive_connect" -> R.string.queue_card_connect
        "comic_pdf" -> R.string.queue_card_pdf
        "comic_pdf_verify" -> R.string.queue_card_pdf_verify
        "download" -> R.string.queue_card_download
        "validate" -> R.string.queue_card_verify
        "prepare" -> R.string.queue_card_prepare
        "save" -> R.string.queue_card_save
        else -> R.string.queue_card_metadata
    }
}

@Composable
private fun StableDownloadLine(text: String,samples: List<String>,
    style: TextStyle=MaterialTheme.typography.bodySmall,
    color: Color=Color.Unspecified,modifier: Modifier=Modifier,slotTag: String?=null) {
    val measurer=rememberTextMeasurer(cacheSize=64)
    val density=LocalDensity.current
    // Resolve the inherited Material text style exactly as Text does.
    val resolved=LocalTextStyle.current.merge(style)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width=constraints.maxWidth
        val reserve=remember(samples,resolved,width,measurer,density) {
            // Reserve measured pixel HEIGHT, not a count of nominal lines.
            // Text minLines can differ from actual paragraph layout at large
            // accessibility fonts, including font padding and line-height trim.
            val height=samples.maxOfOrNull {
                measurer.measure(it,style=resolved,constraints=Constraints(minWidth=width,maxWidth=width),
                    density=density).size.height
            } ?: 0
            with(density) { height.toDp() }
        }
        // Keep real text unrestricted. Do not truncate or force an inaccurate
        // number to fit; unusual values may grow beyond the reserved range.
        Box(Modifier.fillMaxWidth().heightIn(min=reserve).then(
            if(slotTag!=null) Modifier.testTag(slotTag) else Modifier)) {
            Text(text,modifier.fillMaxWidth(),style=resolved,color=color)
        }
    }
}

@Composable
private fun StableDownloadActions(id: String,pause: Boolean,resume: Boolean,cancel: Boolean,busy: Boolean,
    onPause:()->Unit,onResume:()->Unit,onCancel:()->Unit) {
    val pauseText=stringResource(R.string.queue_pause)
    val resumeText=stringResource(R.string.queue_resume)
    val cancelText=stringResource(R.string.queue_card_cancel)
    val labels=listOf(pauseText,resumeText,cancelText)
    val style=MaterialTheme.typography.labelLarge
    val density=LocalDensity.current
    val measurer=rememberTextMeasurer()
    val required=with(density) {
        labels.maxOf { measurer.measure(it,style=style,softWrap=false).size.width }.toDp()
    }+36.dp
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("download-actions-"+id)) {
        // Use the larger of Pause/Resume/Cancel in every state, not the
        // currently visible button. This also keeps Cancel from moving sideways.
        val stacked=density.fontScale>=1.8f || maxWidth<required*2+8.dp
        val buttonWidth=if(stacked) maxWidth else (maxWidth-8.dp)/2
        val textWidth=with(density) { (buttonWidth-32.dp).coerceAtLeast(1.dp).roundToPx() }
        val textHeight=with(density) {
            labels.maxOf {
                measurer.measure(it,style=style,constraints=Constraints(maxWidth=textWidth)).size.height
            }.toDp()
        }
        val minHeight=maxOf(48.dp,textHeight+24.dp)
        val primary: @Composable (Modifier)->Unit = { mod ->
            val sized=mod.heightIn(min=minHeight)
            if(resume) Button(onClick=onResume,enabled=!busy,
                modifier=sized.testTag("resume-job-"+id),
                contentPadding=PaddingValues(horizontal=16.dp,vertical=10.dp)) {
                Text(resumeText,Modifier.fillMaxWidth(),style=style,textAlign=TextAlign.Center)
            } else if(pause) OutlinedButton(onClick=onPause,enabled=!busy,
                modifier=sized.testTag("pause-job-"+id),
                contentPadding=PaddingValues(horizontal=16.dp,vertical=10.dp)) {
                Text(pauseText,Modifier.fillMaxWidth(),style=style,textAlign=TextAlign.Center)
            } else Spacer(mod.height(minHeight))
        }
        val secondary: @Composable (Modifier)->Unit = { mod ->
            if(cancel) OutlinedButton(onClick=onCancel,enabled=!busy,
                modifier=mod.heightIn(min=minHeight).testTag("cancel-job-"+id),
                contentPadding=PaddingValues(horizontal=16.dp,vertical=10.dp)) {
                Text(cancelText,Modifier.fillMaxWidth(),style=style,textAlign=TextAlign.Center)
            } else Spacer(mod.height(minHeight))
        }
        if(stacked) Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            primary(Modifier.fillMaxWidth())
            secondary(Modifier.fillMaxWidth())
        } else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            primary(Modifier.weight(1f))
            secondary(Modifier.weight(1f))
        }
    }
}

@Composable
private fun QueueTranscodeTiming(job: DownloadJobEntity): Pair<Long,Long?> =
    key(job.id,job.transcodeStartedAtMs,job.transcodeReusedChapters) {
        val latestJob by rememberUpdatedState(job)
        val timing by produceState(android.os.SystemClock.elapsedRealtime() to (null as Long?)) {
            val estimator=TranscodeEtaEstimator()
            while(true) {
                val now=android.os.SystemClock.elapsedRealtime()
                value=now to estimator.update(latestJob,now)
                delay(1000)
            }
        }
        timing
    }

/** Restart the estimator on phase/part/total changes, so an old sample cannot
 * leak into a new part or the first frame after resuming. */
@Composable
private fun QueueTransferTiming(job: DownloadJobEntity): TransferTimingSample? =
    key(job.id,job.state,job.stage,job.currentChapter,job.chaptersTotal,job.chapterTotalBytes,job.totalBytes) {
        val latest by rememberUpdatedState(job)
        val timing by produceState<TransferTimingSample?>(null) {
            val estimator=TransferRateEstimator()
            while(true) {
                value=estimator.update(latest,android.os.SystemClock.elapsedRealtime())
                delay(1000)
            }
        }
        timing
    }

@Composable
private fun StableQueueProgress(job: DownloadJobEntity,timing: TransferTimingSample?) {
    val running=job.state==QueueStates.RUNNING
    val stopping=job.state in setOf(QueueStates.PAUSING,QueueStates.CANCELLING)
    val snapshot=if(stopping) job.copy(state=QueueStates.RUNNING) else job
    val processing=DownloadPresentation.isMergeStage(job.stage) && (running || stopping)
    val transcoding=job.stage=="audio_transcode" && (running || stopping)
    val mp3=job.isAudio && (AudioSaveMode.fromStored(job.mergeAudio,job.audioContainer).transcodes || transcoding)
    val chapters=job.chaptersTotal?.takeIf { it>0 }
    val multipart=job.isAudio || job.isSerial || job.isComic
    val singleAudioFile=job.providerId=="litres" && job.audioQuality in setOf("zip_with_mp3","mobile_version_mp4")
    val countLabel=when {
        job.isSerial -> R.string.serial_downloaded_count
        singleAudioFile -> R.string.audio_files_downloaded
        job.isAudio -> R.string.audio_transcode_downloaded
        job.stage=="comic_pdf" -> R.string.comic_pdf_pages
        else -> R.string.queue_parts_count
    }
    val currentLabel=when {
        job.isSerial -> R.string.serial_current_episode
        singleAudioFile -> R.string.audio_current_file
        job.isAudio -> R.string.audio_current_chapter
        else -> R.string.queue_current_part_bytes
    }
    val countUnknown=stringResource(when {
        singleAudioFile -> R.string.audio_files_unknown
        job.isAudio -> R.string.audio_chapters_unknown
        else -> R.string.queue_parts_unknown
    })
    // Decimal size formatting uses at most three integral and two fractional digits.
    val sizes=listOf(999L,999_990L,999_990_000L,999_990_000_000L,
        999_990_000_000_000L,999_990_000_000_000_000L,Long.MAX_VALUE).map { downloadSizeText(it) }
    val times=listOf("00:00:10","99:59:59","999:59:59","999999:59:59")
    val countSample=9999
    val chapterPercent=notificationChapterPercent(snapshot)
    val fraction=if(running || stopping) DownloadPresentation.activeFraction(snapshot)
        else DownloadPresentation.retainedFraction(job)
    val clock=if(running && transcoding) QueueTranscodeTiming(job) else null
    if(multipart) {
        val countSamples=listOf(stringResource(if(job.isComic) R.string.queue_parts_count else countLabel,
            countSample,countSample),countUnknown)+
            if(job.isComic) listOf(stringResource(R.string.comic_pdf_pages,countSample,countSample)) else emptyList()
        StableDownloadLine(if(chapters!=null && (!job.isComic || job.stage=="comic_pdf" || !processing))
            stringResource(countLabel,(job.chaptersDone ?: 0).coerceIn(0,chapters),chapters)
            else countUnknown,countSamples,slotTag="download-slot-count")
        val partIndex=job.currentChapter
        val transferStage=job.stage in setOf("download","audio_connect","audio_network_retry","audio_verify")
        val detail=when {
            transcoding && partIndex!=null && chapters!=null ->
                stringResource(R.string.audio_transcode_chapter,partIndex,chapters)
            transcoding && partIndex==null -> stringResource(R.string.audio_transcode_cache_check)
            processing && job.stage=="audio_merge" && job.chapterBytes!=null && job.chapterTotalBytes!=null ->
                stringResource(R.string.queue_card_merged,job.chapterBytes,job.chapterTotalBytes)
            transferStage && partIndex!=null && chapters!=null && job.chapterBytes!=null && job.chapterTotalBytes!=null ->
                stringResource(currentLabel,partIndex,downloadSizeText(job.chapterBytes),downloadSizeText(job.chapterTotalBytes))
            transferStage && partIndex!=null && chapters!=null ->
                stringResource(R.string.queue_part_index,partIndex,chapters)
            else -> stringResource(R.string.queue_part_unknown)
        }
        // Mixed units/lengths can wrap differently from one nominal largest
        // value. Cover both endpoints, mixed pairs, and the short actual forms.
        val detailSamples=sizes.flatMap { a -> sizes.map { b ->
            stringResource(currentLabel,countSample,a,b)
        }}+listOf(stringResource(currentLabel,10,downloadSizeText(990000),downloadSizeText(1000000)),
            stringResource(currentLabel,11,downloadSizeText(1000000),downloadSizeText(1000000)),
            stringResource(R.string.queue_part_index,countSample,countSample),
            stringResource(R.string.queue_part_unknown))+
            (if(job.isAudio && job.mergeAudio) listOf(stringResource(R.string.queue_card_merged,countSample,countSample)) else emptyList())+
            (if(mp3) listOf(stringResource(R.string.audio_transcode_chapter,countSample,countSample),
                stringResource(R.string.audio_transcode_cache_check)) else emptyList())
        StableDownloadLine(detail,detailSamples,slotTag="download-slot-detail")
        val percentLabel=if(job.isAudio && !singleAudioFile) R.string.audio_transcode_chapter_percent else R.string.queue_part_percent
        StableDownloadLine(if(chapterPercent!=null) stringResource(percentLabel,chapterPercent)
            else stringResource(R.string.queue_part_progress_unknown),
            listOf(stringResource(percentLabel,100),stringResource(percentLabel,99),stringResource(R.string.queue_part_progress_unknown)),
            slotTag="download-slot-part-percent")
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            if(chapterPercent!=null) BookFetchProgress(progress={chapterPercent/100f},
                modifier=Modifier.fillMaxWidth().testTag("download-card-progress-chapter"))
            else if(running && (transferStage || transcoding) && partIndex!=null)
                LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    if(mp3) {
        // Secondary processing diagnostics are explicitly opened on demand,
        // not two permanent blank rows in the ordinary transfer card.
        var details by remember(job.id) { mutableStateOf(false) }
        TextButton(onClick={details=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)
            .testTag("download-processing-details")) {
            Text(stringResource(R.string.queue_card_processing_details))
        }
        if(details) {
            // Resolve strings and font scale in the parent screen. Android
            // dialogs have their own window/resource context; a locale or
            // density override in the screen must also apply to its details.
            // Recompute on each job/configuration change, never remember stale
            // progress text or use the system locale as a fallback.
            val title=stringResource(R.string.queue_card_processing_details)
            val close=stringResource(R.string.queue_card_close)
            val reused=job.transcodeReusedChapters
            val cacheText=if(transcoding && reused!=null && chapters!=null)
                stringResource(R.string.audio_transcode_reused,reused,chapters)
                else stringResource(R.string.queue_card_cache_count_unknown)
            val audioText=if(transcoding && job.transcodeAudioMs!=null)
                stringResource(R.string.audio_transcode_audio_time,
                    DownloadPresentation.processingTime(job.transcodeAudioMs))
                else stringResource(R.string.queue_card_processed_unknown)
            val screenDensity=LocalDensity.current
            AlertDialog(onDismissRequest={details=false},
                modifier=Modifier.testTag("download-processing-dialog"),
                title={CompositionLocalProvider(LocalDensity provides screenDensity) {
                    Text(title,Modifier.testTag("download-processing-title"))
                }},
                text={CompositionLocalProvider(LocalDensity provides screenDensity) {
                    Column(Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Text(cacheText,Modifier.testTag("download-processing-cache"))
                        Text(audioText,Modifier.testTag("download-processing-audio"))
                    }
                }},
                confirmButton={CompositionLocalProvider(LocalDensity provides screenDensity) {
                    TextButton(onClick={details=false},modifier=Modifier.heightIn(min=48.dp)
                        .testTag("download-processing-close")) { Text(close) }
                }})
        }
    }
    val overallText=when {
        transcoding && fraction!=null -> stringResource(R.string.audio_transcode_overall,(fraction*100).toInt())
        processing && !transcoding -> if(fraction!=null)
            stringResource(R.string.download_notification_overall,(fraction*100).toInt())
            else stringResource(R.string.queue_overall_unknown)
        fraction!=null && !running && !stopping -> stringResource(R.string.queue_retained_progress,(fraction*100).toInt())
        fraction!=null -> stringResource(R.string.download_notification_overall,(fraction*100).toInt())
        else -> stringResource(R.string.queue_overall_unknown)
    }
    val overallSamples=listOf(stringResource(R.string.download_notification_overall,100),
        stringResource(R.string.queue_retained_progress,100),stringResource(R.string.queue_overall_unknown))+
        (if(mp3) listOf(stringResource(R.string.audio_transcode_overall,100)) else emptyList())
    StableDownloadLine(overallText,overallSamples,style=MaterialTheme.typography.labelMedium,
        slotTag="download-slot-overall")
    Box(Modifier.fillMaxWidth().height(4.dp)) {
        if(fraction!=null) BookFetchProgress(progress={fraction},modifier=Modifier.fillMaxWidth().testTag("download-card-progress-overall"))
        else if(running) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    val downloaded=downloadSizeText(job.bytesDownloaded)
    StableDownloadLine(if(job.totalBytes!=null)
        stringResource(R.string.queue_bytes_total,downloaded,downloadSizeText(job.totalBytes)) else downloaded,
        sizes.flatMap { a -> sizes.map { b -> stringResource(R.string.queue_bytes_total,a,b) }}+sizes,
        slotTag="download-slot-bytes")
    // No remembered rate/ETA for paused/queued/processing states. Placeholders
    // are explicit unknowns, not an estimate of zero or a stale forecast.
    val sample=timing?.takeIf { running && job.stage=="download" }
    val elapsed=clock?.let { DownloadPresentation.transcodeElapsedMs(job,it.first) }
    val eta=clock?.second
    val rateText=when {
        transcoding -> if(elapsed!=null) stringResource(R.string.audio_transcode_elapsed,DownloadPresentation.processingTime(elapsed))
            else stringResource(R.string.queue_elapsed_unknown)
        sample!=null -> stringResource(R.string.queue_card_rate,downloadSizeText(sample.bytesPerSecond))
        else -> stringResource(R.string.queue_rate_unknown)
    }
    Box(Modifier.fillMaxWidth().testTag("download-slot-rate")) {
        StableDownloadLine(rateText,(sizes+downloadSizeText(9_999_999L)).map { stringResource(R.string.queue_card_rate,it) }+
            stringResource(R.string.queue_rate_unknown)+
            if(mp3) times.map { stringResource(R.string.audio_transcode_elapsed,it) }+
                stringResource(R.string.queue_elapsed_unknown) else emptyList(),
            modifier=if(sample!=null) Modifier.testTag("download-rate") else Modifier)
    }
    val etaText=when {
        transcoding && fraction!=null && fraction>=1f -> stringResource(R.string.download_notification_finishing)
        transcoding && eta!=null && eta>0 -> stringResource(R.string.queue_card_eta,DownloadPresentation.processingTime(eta))
        transcoding && running -> stringResource(R.string.queue_card_eta_calculating)
        sample?.remainingMs!=null -> stringResource(if(sample.currentPart) R.string.queue_card_part_eta else R.string.queue_card_eta,
            DownloadPresentation.processingTime(sample.remainingMs))
        else -> stringResource(R.string.queue_eta_unknown)
    }
    Box(Modifier.fillMaxWidth().testTag("download-slot-eta")) {
        StableDownloadLine(etaText,times.map { stringResource(R.string.queue_card_eta,it) }+
            stringResource(R.string.queue_eta_unknown)+
            (if(multipart) times.map { stringResource(R.string.queue_card_part_eta,it) } else emptyList())+
            (if(mp3) listOf(stringResource(R.string.download_notification_finishing),
                stringResource(R.string.queue_card_eta_calculating)) else emptyList()),
            modifier=if(sample?.remainingMs!=null) Modifier.testTag("download-eta") else Modifier)
    }
}

@Composable
internal fun DownloadJobSummary(job: DownloadJobEntity, compact: Boolean = false,queueCard: Boolean=false,
    queueTiming: TransferTimingSample?=null) {
    val stable = compact && job.state in setOf(QueueStates.RUNNING, QueueStates.CANCELLING, QueueStates.PAUSING, QueueStates.PAUSED, QueueStates.QUEUED)
    val outputMode = AudioSaveMode.fromStored(job.mergeAudio,job.audioContainer)
    val mergeFailed = job.errorCode?.startsWith("audio_merge_skipped|") == true
    val status = stringResource(when(job.state) {
        QueueStates.QUEUED -> R.string.queue_queued
        QueueStates.RUNNING -> when(job.stage) {
            "audio_cache_check" -> R.string.audio_cache_check
            "audio_connect" -> R.string.audio_connect
            "audio_network_retry" -> R.string.audio_network_retry
            "transfer_network_retry" -> R.string.audio_network_retry
            "metadata_network_retry" -> R.string.metadata_network_retry
            "audio_verify" -> R.string.audio_verify
            "audio_cover" -> R.string.audio_cover_stage
            "audio_metadata" -> R.string.audio_metadata_stage
            "audio_merge" -> R.string.audio_merge_stage
            "audio_merge_finalize" -> R.string.audio_merge_finalize
            "audio_merge_verify" -> R.string.audio_merge_verify
            "audio_transcode" -> job.transcodeStageLabel
            "comic_resource" -> R.string.cbz_resource_stage
            "comic_archive_metadata" -> R.string.cbz_archive_metadata_stage
            "comic_archive_connect" -> R.string.cbz_archive_connect_stage
            "comic_pdf" -> R.string.comic_pdf_stage
            "comic_pdf_verify" -> R.string.comic_pdf_verify
            "download" -> when { QueueStates.usesEpisodeCache(job) -> R.string.serial_transfer; job.isAudio -> R.string.audio_transfer; job.ebookFormat != null -> R.string.ebook_transfer; job.isComic -> R.string.cbz_transfer; else -> R.string.epub_transfer }
            "validate" -> when { job.ebookFormat != null -> R.string.ebook_validate; job.isComic -> R.string.cbz_validate; else -> R.string.epub_validate }
            "prepare" -> when { QueueStates.usesEpisodeCache(job) -> R.string.serial_merge_stage; job.isComic -> R.string.cbz_prepare; job.ebookFormat == "fb2" -> R.string.fb2_extract; else -> R.string.epub_prepare_stage }
            "save" -> if (job.isAudio) R.string.audio_save else R.string.epub_save
            else -> R.string.epub_metadata
        }
        QueueStates.CANCELLING -> R.string.queue_cancelling
        QueueStates.PAUSING -> R.string.queue_pausing
        QueueStates.PAUSED -> R.string.queue_paused
        QueueStates.COMPLETED -> when { job.isAudio -> R.string.audio_saved_ready; job.isComic -> comicSavedLabel(job); job.ebookFormat != null -> R.string.ebook_saved; else -> R.string.epub_saved }
        QueueStates.FAILED -> R.string.queue_failed
        QueueStates.CANCELED -> R.string.epub_canceled
        QueueStates.INTERRUPTED -> R.string.queue_interrupted
        else -> R.string.queue_error
    })
    if(queueCard && stableQueueCard(job)) StableDownloadLine(stringResource(compactQueueStatus(job)),
        listOf(R.string.queue_card_queued,
            R.string.queue_card_pausing,
            R.string.queue_card_paused,
            R.string.queue_card_cancelling,
            R.string.queue_card_cache,
            R.string.queue_card_connect,
            R.string.queue_card_retry,
            R.string.queue_card_verify,
            R.string.queue_card_cover,
            R.string.queue_card_tags,
            R.string.queue_card_merge,
            R.string.queue_card_finalize,
            R.string.queue_card_merge_verify,
            R.string.queue_card_transcode, R.string.audio_aac_stage,
            R.string.queue_card_download,
            R.string.queue_card_metadata,
            R.string.queue_card_pdf,
            R.string.queue_card_pdf_verify,
            R.string.queue_card_prepare,
            R.string.queue_card_save).map { stringResource(it) },
        style=MaterialTheme.typography.labelLarge,
        color=if(job.state==QueueStates.RUNNING) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        slotTag="download-slot-status")
    else if (stable) Text(status, style = MaterialTheme.typography.bodyMedium, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
    else if(queueCard) Text(status,style=MaterialTheme.typography.labelLarge,color=when(job.state) {
        QueueStates.FAILED,QueueStates.INTERRUPTED -> MaterialTheme.colorScheme.error
        QueueStates.RUNNING,QueueStates.COMPLETED -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    })
    else Text(status)
    if(queueCard) {
        val formatParts=mutableListOf<String>()
        if(job.isAudio) {
            if(job.providerId!="litres") formatParts.add(stringResource(audioQualityLabel(AudioQuality.fromStored(job.audioQuality))))
            else audioSourceVariantLabel(job.audioQuality)?.let { formatParts.add(it) }
            // A skipped merge means the requested output was not produced.
            if(!mergeFailed) {
                formatParts.add(audioJobOutputLabel(job))
                if(outputMode.transcodes) Mp3Encoding.fromStored(job.audioEncoding)?.let {
                    formatParts.add(mp3EncodingLabel(it))
                }
            } else formatParts.add(stringResource(R.string.audio_separate))
        } else if(job.isComic) formatParts.add(comicFormatLabel(job))
        else (job.ebookFormat ?: "epub".takeIf { job.bookKind==ru.nyxor.bookfetch.provider.BookKind.TEXT || job.isSerial })
            ?.let { ru.nyxor.bookfetch.provider.EbookFormat.fromId(it) }
            ?.let { formatParts.add(ebookFormatLabel(it)) }
        if(formatParts.isNotEmpty()) Text(formatParts.joinToString(" · "),
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
    if (job.isAudio) {
        if (job.providerId != "litres") Text(stringResource(R.string.audio_quality_preference, stringResource(audioQualityLabel(AudioQuality.fromStored(job.audioQuality)))),
            style = MaterialTheme.typography.bodySmall)
        else audioSourceVariantLabel(job.audioQuality)?.let {
            Text(stringResource(R.string.audio_source_variant_value,it),style=MaterialTheme.typography.bodySmall)
        }
        if (job.mergeAudio || outputMode.transcodes || job.isM4aChapters) Text(audioJobOutputLabel(job), style = MaterialTheme.typography.bodySmall)
        if (outputMode.transcodes) Mp3Encoding.fromStored(job.audioEncoding)?.let {
            Text(mp3EncodingLabel(it),style = MaterialTheme.typography.bodySmall)
        }
    }
    if(job.isComic) Text(stringResource(R.string.comic_format_value,comicFormatLabel(job)),style=MaterialTheme.typography.bodySmall)
    (job.ebookFormat ?: "epub".takeIf { !job.isAudio && !job.isComic })?.takeUnless { job.isComic }?.let { ru.nyxor.bookfetch.provider.EbookFormat.fromId(it) }?.let { format ->
        Text(stringResource(R.string.comic_format_value,ebookFormatLabel(format)),style=MaterialTheme.typography.bodySmall)
    }
    }
    if(queueCard && stableQueueCard(job)) {
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            StableQueueProgress(job,queueTiming)
        }
        return
    }
    val total = job.totalBytes
    val chapters = job.chaptersTotal?.takeIf { it > 0 }
    val merging = DownloadPresentation.isMergeStage(job.stage) && job.state in setOf(QueueStates.RUNNING, QueueStates.CANCELLING)
    val phaseFraction=DownloadPresentation.activeFraction(job)
    val retainedFraction=DownloadPresentation.retainedFraction(job)
    val singleAudioFile = job.providerId == "litres" && job.audioQuality in setOf("zip_with_mp3","mobile_version_mp4")
    val transferredLabel=when {
        QueueStates.usesEpisodeCache(job) -> R.string.serial_downloaded_count
        singleAudioFile -> R.string.audio_files_downloaded
        else -> R.string.audio_transcode_downloaded
    }
    val currentUnitLabel = when {
        QueueStates.usesEpisodeCache(job) -> R.string.serial_current_episode
        singleAudioFile -> R.string.audio_current_file
        else -> R.string.audio_current_chapter
    }
    val mergeFraction = DownloadPresentation.mergeFraction(job)
    if (job.stage == "audio_transcode" && job.state == QueueStates.RUNNING) {
        if (chapters != null) Text(stringResource(transferredLabel,job.chaptersDone ?: 0,chapters),
            style = MaterialTheme.typography.bodySmall)
        TranscodeProgress(job,queueCard)
        Text(downloadSizeText(job.bytesDownloaded),style = MaterialTheme.typography.bodySmall)
        return
    }
    if (job.stage in setOf("comic_pdf","comic_pdf_verify") && job.state in setOf(QueueStates.RUNNING,QueueStates.CANCELLING)) {
        if(phaseFraction!=null) BookFetchProgress(progress={phaseFraction},modifier=Modifier.fillMaxWidth())
        else LinearProgressIndicator(Modifier.fillMaxWidth())
        if(chapters!=null && job.stage=="comic_pdf") Text(stringResource(R.string.comic_pdf_pages,job.chaptersDone ?: 0,chapters),style=MaterialTheme.typography.bodySmall)
        Text(downloadSizeText(job.bytesDownloaded),style=MaterialTheme.typography.bodySmall)
        return
    }
    if (stable) {
        if (QueueStates.usesEpisodeCache(job) && chapters!=null)
            Text(stringResource(R.string.serial_downloaded_count,job.chaptersDone ?: 0,chapters),style=MaterialTheme.typography.bodySmall)
        if (job.isAudio) {
            Text(if (chapters != null) stringResource(transferredLabel, job.chaptersDone ?: 0, chapters)
                else stringResource(if(singleAudioFile) R.string.audio_files_unknown else R.string.audio_chapters_unknown), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val fraction=if(job.state==QueueStates.RUNNING) phaseFraction else retainedFraction
        if(fraction!=null) BookFetchProgress(progress={fraction},modifier=Modifier.fillMaxWidth())
        else if(job.state==QueueStates.RUNNING || job.state==QueueStates.CANCELLING || job.state==QueueStates.PAUSING)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        if (QueueStates.usesChapterCache(job)) {
            val chapter = if (merging) mergeProgressText(job,mergeFraction) else if (job.stage in setOf("download","audio_connect","audio_network_retry","audio_verify") && chapters != null && job.chapterBytes != null && job.chapterTotalBytes != null)
                stringResource(currentUnitLabel, (job.currentChapter ?: ((job.chaptersDone ?: 0) + 1)).coerceIn(1, chapters),
                    downloadSizeText(job.chapterBytes), downloadSizeText(job.chapterTotalBytes)) else ""
            Text(chapter, style = MaterialTheme.typography.bodySmall, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        val downloaded = downloadSizeText(job.bytesDownloaded)
        Text(if (total != null) stringResource(R.string.queue_bytes_total, downloaded, downloadSizeText(total)) else stringResource(R.string.queue_bytes, downloaded),
            style = MaterialTheme.typography.bodySmall, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        return
    }
    if(chapters!=null && !job.isComic) Text(stringResource(transferredLabel,job.chaptersDone ?: 0,chapters),
        style=MaterialTheme.typography.bodyMedium)
    if (job.state in setOf(QueueStates.RUNNING, QueueStates.CANCELLING, QueueStates.PAUSING, QueueStates.PAUSED)) {
        if(queueCard && job.state==QueueStates.RUNNING && !merging) {
            val current=notificationChapterPercent(job)
            if(current!=null) {
                Text(stringResource(R.string.audio_transcode_chapter_percent,current),style=MaterialTheme.typography.bodySmall)
                BookFetchProgress(progress={current/100f},modifier=Modifier.fillMaxWidth().testTag("download-card-progress-chapter"))
            }
            if(phaseFraction!=null) {
                Text(stringResource(R.string.download_notification_overall,(phaseFraction*100).toInt()),
                    style=MaterialTheme.typography.labelMedium)
                BookFetchProgress(progress={phaseFraction},modifier=Modifier.fillMaxWidth().testTag("download-card-progress-overall"))
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if (merging) {
            if (mergeFraction != null) BookFetchProgress(progress = { mergeFraction }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(mergeProgressText(job,mergeFraction), style = MaterialTheme.typography.bodySmall)
        } else {
            val fraction=if(job.state==QueueStates.PAUSED) retainedFraction else phaseFraction
            if(fraction!=null) BookFetchProgress(progress={fraction},modifier=Modifier.fillMaxWidth())
            else if(job.state!=QueueStates.PAUSED) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    if (job.stage in setOf("audio_connect", "audio_network_retry", "audio_verify") && job.currentChapter != null && chapters != null) {
        Text(stringResource(if(singleAudioFile) R.string.audio_stage_file else R.string.audio_stage_chapter, stringResource(when(job.stage) {
            "audio_connect" -> R.string.audio_connect
            "audio_network_retry" -> R.string.audio_network_retry
            "transfer_network_retry" -> R.string.audio_network_retry
            "metadata_network_retry" -> R.string.metadata_network_retry
            else -> R.string.audio_verify
        }), job.currentChapter, chapters), style = MaterialTheme.typography.bodySmall)
    }
    if (job.stage in setOf("download", "audio_connect", "audio_network_retry", "audio_verify") && job.chapterBytes != null && job.chapterTotalBytes != null && chapters != null) {
        Text(stringResource(currentUnitLabel, (job.currentChapter ?: ((job.chaptersDone ?: 0) + 1)).coerceIn(1, chapters),
            downloadSizeText(job.chapterBytes), downloadSizeText(job.chapterTotalBytes)), style = MaterialTheme.typography.bodySmall)
    }
    if (job.bytesDownloaded > 0 || total != null) {
        val downloaded = downloadSizeText(job.bytesDownloaded)
        Text(when {
            job.state == QueueStates.COMPLETED -> stringResource(R.string.queue_final_size, downloaded)
            total != null -> stringResource(R.string.queue_bytes_total, downloaded, downloadSizeText(total))
            else -> stringResource(R.string.queue_bytes, downloaded)
        }, style = MaterialTheme.typography.bodySmall)
    }
    if (job.state == QueueStates.COMPLETED) SavedOutputWarnings(job)
    if (job.state == QueueStates.FAILED && job.stage != null) {
        Text(stringResource(R.string.queue_failed_stage, stringResource(when(job.stage) {
            "audio_cache_check" -> R.string.audio_cache_check
            "audio_connect" -> R.string.audio_connect
            "audio_network_retry" -> R.string.audio_network_retry
            "transfer_network_retry" -> R.string.audio_network_retry
            "metadata_network_retry" -> R.string.metadata_network_retry
            "audio_verify" -> R.string.audio_verify
            "audio_cover" -> R.string.audio_cover_stage
            "audio_metadata" -> R.string.audio_metadata_stage
            "audio_merge" -> R.string.audio_merge_stage
            "audio_merge_finalize" -> R.string.audio_merge_finalize
            "audio_merge_verify" -> R.string.audio_merge_verify
            "audio_transcode" -> job.transcodeStageLabel
            "comic_resource" -> R.string.cbz_resource_stage
            "comic_archive_metadata" -> R.string.cbz_archive_metadata_stage
            "comic_archive_connect" -> R.string.cbz_archive_connect_stage
            "comic_pdf" -> R.string.comic_pdf_stage
            "comic_pdf_verify" -> R.string.comic_pdf_verify
            "download" -> when { QueueStates.usesEpisodeCache(job) -> R.string.serial_transfer; job.isAudio -> R.string.audio_transfer; job.ebookFormat != null -> R.string.ebook_transfer; job.isComic -> R.string.cbz_transfer; else -> R.string.epub_transfer }
            "validate" -> when { job.ebookFormat != null -> R.string.ebook_validate; job.isComic -> R.string.cbz_validate; else -> R.string.epub_validate }
            "prepare" -> when { QueueStates.usesEpisodeCache(job) -> R.string.serial_merge_stage; job.isComic -> R.string.cbz_prepare; job.ebookFormat == "fb2" -> R.string.fb2_extract; else -> R.string.epub_prepare_stage }
            "save" -> if (job.isAudio) R.string.audio_save else R.string.epub_save
            else -> R.string.epub_metadata
        })), style = MaterialTheme.typography.bodySmall)
    }
    if (job.state == QueueStates.FAILED) Text(stringResource(when(job.errorCode) {
        "publication_uncertain" -> R.string.queue_publication_uncertain
        "folder" -> R.string.epub_folder
        "storage_full" -> R.string.storage_full
        "auth" -> R.string.epub_auth
        "books_401" -> R.string.books_http_401
        "books_403" -> R.string.books_http_403
        "consent" -> R.string.books_consent_required
        "ebook_invalid" -> R.string.ebook_invalid
        "denied" -> R.string.epub_denied
        "unavailable" -> when { job.isComic -> R.string.cbz_unavailable; job.isAudio -> R.string.audio_export_unavailable; else -> R.string.epub_unavailable }
        "audio_access" -> R.string.audio_access_failed
        "audio_access_profile" -> R.string.audio_access_profile
        "audio_access_art" -> R.string.audio_access_art
        "audio_access_identity" -> R.string.audio_access_identity
        "audio_access_drm" -> R.string.audio_access_drm
        "audio_access_pending" -> R.string.audio_access_pending
        "audio_access_denied" -> R.string.audio_access_denied
        "audio_access_purchase" -> R.string.audio_access_purchase
        "audio_access_subscription" -> R.string.audio_access_subscription
        "audio_access_subscription_false" -> R.string.audio_access_subscription_false
        "audio_access_subscription_missing" -> R.string.audio_access_subscription_missing
        "audio_access_subscription_null" -> R.string.audio_access_subscription_null
        "audio_access_subscription_type" -> R.string.audio_access_subscription_type
        "audio_access_availability" -> R.string.audio_access_availability
        "audio_access_status" -> R.string.audio_access_status
        "audio_manifest" -> R.string.audio_manifest_failed
        "audio_link" -> R.string.audio_link_failed
        "cbz_invalid" -> R.string.cbz_invalid
        "pdf_invalid" -> R.string.comic_pdf_invalid
        "pdf_unsupported" -> R.string.comic_pdf_unsupported
        "cbz_unavailable" -> R.string.cbz_unavailable
        "cbz_no_archive" -> R.string.cbz_no_archive
        "cbz_origin" -> R.string.cbz_origin
        "cbz_metadata_missing" -> R.string.cbz_metadata_missing
        "cbz_metadata_invalid" -> R.string.cbz_metadata_invalid
        "cbz_file_missing" -> R.string.cbz_file_missing
        "cbz_archive_forbidden" -> R.string.cbz_archive_forbidden
        "cbz_redirect" -> R.string.cbz_redirect
        "protected" -> when { job.isComic -> R.string.cbz_protected; job.isAudio -> R.string.audio_protected; else -> R.string.epub_protected }
        "epub_limit" -> R.string.epub_limit
        "epub_unsafe" -> R.string.epub_unsafe
        "epub_crc" -> R.string.epub_crc
        "epub_container" -> R.string.epub_container
        "epub_package" -> R.string.epub_package
        "epub_mime_missing" -> R.string.epub_mime_missing
        "epub_mime" -> R.string.epub_mime
        "epub_zip" -> R.string.epub_zip
        "epub_prepare" -> R.string.epub_prepare
        "serial_limit" -> R.string.serial_limit
        "serial_incomplete" -> R.string.serial_incomplete
        "serial_cache" -> R.string.serial_cache_error
        "serial_merge" -> R.string.serial_merge_error
        "audio_export_unavailable" -> R.string.audio_export_unavailable
        "audio_origin" -> R.string.audio_origin
        "audio_incomplete" -> R.string.audio_incomplete
        "audio_limit" -> R.string.audio_limit
        "audio_nero_source" -> R.string.audio_nero_source
        "audio_invalid" -> if (runCatching { job.audioOutput()?.splitNero }.getOrNull() == true)
            R.string.audio_nero_source else R.string.audio_invalid
        "audio_cache" -> R.string.audio_cache_error
        "audio_metadata" -> R.string.audio_metadata_error
        "audio_id3_chapters_invalid" -> R.string.audio_id3_chapters_invalid
        "audio_chapters_missing_or_invalid" -> if (runCatching { job.audioOutput()?.splitNero }.getOrNull() == true)
            R.string.audio_nero_invalid else R.string.audio_m4b_chapters_invalid
        "audio_zip_order" -> R.string.audio_zip_order_error
        "audio_chapter_title" -> R.string.audio_chapter_title_missing
        "audio_transcode_unsupported" -> when {
            runCatching { job.audioOutput()?.splitNero }.getOrNull() == true -> R.string.audio_nero_source
            runCatching { job.audioOutput()?.splitId3 }.getOrNull() == true -> R.string.audio_id3_split_unsupported
            outputMode == AudioSaveMode.MP3_CHAPTERS -> R.string.audio_m4b_split_unsupported
            else -> R.string.audio_aac_unsupported
        }
        "audio_aac_conversion" -> R.string.audio_aac_conversion
        "audio_transcode" -> R.string.audio_transcode_error
        "audio_transcode_limit" -> R.string.audio_limit
        "rate" -> R.string.search_rate
        "network" -> R.string.queue_network_failure
        else -> when { job.isComic -> R.string.cbz_invalid; job.isAudio -> R.string.audio_invalid; else -> R.string.epub_invalid }
    }), color = MaterialTheme.colorScheme.error)

}

/** A user-controlled shortcut only; never requests an exemption automatically. */
@Composable
internal fun DownloadBatterySettings() {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    fun exempt() = power?.isIgnoringBatteryOptimizations(context.packageName) == true
    var unrestricted by remember { mutableStateOf(exempt()) }
    var lowPowerStandby by remember { mutableStateOf(Build.VERSION.SDK_INT >= 33 && power?.isLowPowerStandbyEnabled == true) }
    var settingsError by remember { mutableStateOf(false) }
    DisposableEffect(owner, power) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                unrestricted = exempt()
                lowPowerStandby = Build.VERSION.SDK_INT >= 33 && power?.isLowPowerStandbyEnabled == true
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    if (!unrestricted || lowPowerStandby) {
        Text(stringResource(if (!unrestricted) R.string.download_battery_note else R.string.download_low_power_note),
            style = MaterialTheme.typography.bodySmall)
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
            settingsError = false
            try {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package",context.packageName,null)))
            } catch (_: Exception) {
                try { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                catch (_: Exception) { settingsError = true }
            }
        }) { Text(stringResource(R.string.download_battery_settings)) }
        if (settingsError) Text(stringResource(R.string.download_battery_open_failed), color = MaterialTheme.colorScheme.error)
    }
}


/** Shared notification permission prompt. Never launch it automatically. */
@Composable
internal fun DownloadNotificationSettings() {
    val context=LocalContext.current
    val owner=LocalLifecycleOwner.current
    fun granted()=Build.VERSION.SDK_INT<33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED
    var notificationGranted by remember { mutableStateOf(granted()) }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notificationGranted=it }
    DisposableEffect(owner,context) {
        val observer=LifecycleEventObserver { _,event ->
            if(event==Lifecycle.Event.ON_RESUME) notificationGranted=granted()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    if(Build.VERSION.SDK_INT>=33 && !notificationGranted) {
        Text(stringResource(R.string.download_notifications_note),style=MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick={permission.launch(Manifest.permission.POST_NOTIFICATIONS)},modifier=Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.download_notifications_enable))
        }
    }
}
