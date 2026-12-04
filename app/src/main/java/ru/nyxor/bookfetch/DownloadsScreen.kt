package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import coil.ImageLoader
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadsScreen(queue: DownloadQueue, imageLoader: ImageLoader) {
    val jobs by queue.jobs.collectAsStateWithLifecycle(initialValue = emptyList())
    val engineError by queue.engineError.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var notificationGranted by remember { mutableStateOf(Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notificationGranted = it }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pendingRetry by remember { mutableStateOf<String?>(null) }
    var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteFiles by rememberSaveable { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf(false) }
    fun change(action: suspend () -> Unit) {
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
    pendingRetry?.let { id ->
        AlertDialog(onDismissRequest = { pendingRetry = null },
            title = { Text(stringResource(R.string.queue_retry)) },
            text = {
                val row = jobs.firstOrNull { it.id == id }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (row?.bookId?.startsWith("AudioBook:") == true) R.string.audio_confirm else R.string.epub_confirm))
                    if (row?.bookId?.startsWith("AudioBook:") == true) {
                        Text(stringResource(R.string.audio_quality_preference, stringResource(audioQualityLabel(AudioQuality.fromStored(row.audioQuality)))))
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                pendingRetry = null
                change {
                    queue.retry(id, exportAuthorized = true)
                    DownloadForegroundService.requestStart(context, queue)
                }
            }) { Text(stringResource(R.string.queue_retry)) } },
            dismissButton = { TextButton(onClick = { pendingRetry = null }) {
                Text(stringResource(R.string.yandex_cancel))
            } })
    }
    val deleting = jobs.firstOrNull { it.id == pendingDelete }
    deleting?.let { row ->
        val canDeleteFile = QueueStates.canDeleteFile(row)
        AlertDialog(onDismissRequest = { pendingDelete = null; deleteFiles = false },
            title = { Text(stringResource(R.string.queue_delete_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.queue_delete_confirm, row.title))
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value = deleteFiles && canDeleteFile, enabled = canDeleteFile,
                            role = Role.Checkbox, onValueChange = { deleteFiles = it }),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = deleteFiles && canDeleteFile, enabled = canDeleteFile, onCheckedChange = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.queue_delete_files))
                    }
                    Text(stringResource(if (canDeleteFile && deleteFiles) R.string.queue_delete_file_warning
                        else if (canDeleteFile) R.string.queue_delete_keep else R.string.queue_delete_no_file),
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                val removeFile = canDeleteFile && deleteFiles
                pendingDelete = null
                deleteFiles = false
                deleteError = false
                change {
                    try { queue.remove(row.id, removeFile) }
                    catch (e: CancellationException) { throw e }
                    catch (e: EpubFailure) { if (e.code == "delete_file") deleteError = true else throw e }
                }
            }) { Text(stringResource(R.string.queue_remove), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { pendingDelete = null; deleteFiles = false }) {
                Text(stringResource(R.string.yandex_cancel))
            } })
    }
    if (deleteError) Text(stringResource(R.string.queue_delete_failed), color = MaterialTheme.colorScheme.error)
    val activeCount = jobs.count { it.state in setOf(QueueStates.RUNNING, QueueStates.CANCELLING, QueueStates.PAUSING) }
    val queuedCount = jobs.count { it.state == QueueStates.QUEUED }
    Text(stringResource(R.string.queue_counts, activeCount, queuedCount), style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.queue_process_note), style = MaterialTheme.typography.bodySmall)
    DownloadBatterySettings()
    if (Build.VERSION.SDK_INT >= 33 && !notificationGranted) {
        Text(stringResource(R.string.download_notifications_note), style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.download_notifications_enable))
        }
    }
    if (jobs.any { it.state == QueueStates.QUEUED }) {
        Button(onClick = { DownloadForegroundService.requestStart(context, queue) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.queue_start))
        }
    }
    if (error) Text(stringResource(R.string.queue_error), color = MaterialTheme.colorScheme.error)
    if (engineError) Text(stringResource(R.string.download_service_failed), color = MaterialTheme.colorScheme.error)
    if (jobs.isEmpty()) Text(stringResource(R.string.queue_empty))
    jobs.forEach { job ->
        key(job.id) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DownloadCover(job, imageLoader)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(job.title, style = MaterialTheme.typography.titleMedium)
                            Text(if (job.providerId == "yandex") stringResource(R.string.yandex_search_title) + if (job.bookId.startsWith("AudioBook:")) " · MP3/M4A" else " · EPUB" else job.providerId,
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    DownloadJobSummary(job)
                    if (QueueStates.canPause(job) || QueueStates.canResume(job) && job.exportAuthorized ||
                        QueueStates.canCancel(job) || QueueStates.canRetry(job.state) || QueueStates.canRemove(job.state)) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (QueueStates.canPause(job)) OutlinedButton(enabled = !busy, onClick = {
                                change { queue.pause(job.id) }
                            }) { Text(stringResource(R.string.queue_pause)) }
                            if (QueueStates.canResume(job) && job.exportAuthorized) Button(enabled = !busy, onClick = {
                                change {
                                    queue.resume(job.id)
                                    DownloadForegroundService.requestStart(context, queue)
                                }
                            }) { Text(stringResource(R.string.queue_resume)) }
                            if (QueueStates.canCancel(job)) OutlinedButton(enabled = !busy, onClick = {
                                change { queue.cancel(job.id) }
                            }) { Text(stringResource(R.string.yandex_cancel)) }
                            if (QueueStates.canRetry(job.state)) Button(enabled = !busy, onClick = {
                                pendingRetry = job.id
                            }) { Text(stringResource(R.string.queue_retry)) }
                            if (QueueStates.canRemove(job.state)) TextButton(enabled = !busy, onClick = {
                                deleteFiles = false
                                deleteError = false
                                pendingDelete = job.id
                            }) { Text(stringResource(R.string.queue_remove)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadCover(job: DownloadJobEntity, imageLoader: ImageLoader) {
    val url = remember(job.providerId, job.coverUrl) { DownloadPresentation.cover(job.providerId, job.coverUrl) }
    var loaded by remember(url) { mutableStateOf(false) }
    Box(Modifier.width(64.dp).height(90.dp).clip(RoundedCornerShape(6.dp))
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
internal fun DownloadJobSummary(job: DownloadJobEntity) {
    Text(stringResource(when(job.state) {
        QueueStates.QUEUED -> R.string.queue_queued
        QueueStates.RUNNING -> when(job.stage) {
            "audio_cache_check" -> R.string.audio_cache_check
            "audio_connect" -> R.string.audio_connect
            "audio_network_retry" -> R.string.audio_network_retry
            "audio_verify" -> R.string.audio_verify
            "audio_cover" -> R.string.audio_cover_stage
            "audio_metadata" -> R.string.audio_metadata_stage
            "download" -> if (job.bookId.startsWith("AudioBook:")) R.string.audio_transfer else R.string.epub_transfer
            "validate" -> R.string.epub_validate
            "prepare" -> R.string.epub_prepare_stage
            "save" -> if (job.bookId.startsWith("AudioBook:")) R.string.audio_save else R.string.epub_save
            else -> R.string.epub_metadata
        }
        QueueStates.CANCELLING -> R.string.queue_cancelling
        QueueStates.PAUSING -> R.string.queue_pausing
        QueueStates.PAUSED -> R.string.queue_paused
        QueueStates.COMPLETED -> if (job.bookId.startsWith("AudioBook:")) R.string.audio_saved else R.string.epub_saved
        QueueStates.FAILED -> R.string.queue_failed
        QueueStates.CANCELED -> R.string.epub_canceled
        QueueStates.INTERRUPTED -> R.string.queue_interrupted
        else -> R.string.queue_error
    }))
    if (job.bookId.startsWith("AudioBook:")) {
        Text(stringResource(R.string.audio_quality_preference, stringResource(audioQualityLabel(AudioQuality.fromStored(job.audioQuality)))),
            style = MaterialTheme.typography.bodySmall)
    }
    val total = job.totalBytes
    val chapters = job.chaptersTotal?.takeIf { it > 0 }
    val chapterFraction = DownloadPresentation.chapterFraction(job)
    if (chapters != null) Text(stringResource(if ((job.stage == "audio_cache_check" || job.stage == "metadata" || job.state in setOf(QueueStates.PAUSED, QueueStates.FAILED, QueueStates.INTERRUPTED, QueueStates.QUEUED))) R.string.audio_chapters_cached else R.string.audio_chapters_progress, job.chaptersDone ?: 0, chapters),
        style = MaterialTheme.typography.bodyMedium)
    if (job.state in setOf(QueueStates.RUNNING, QueueStates.CANCELLING, QueueStates.PAUSING, QueueStates.PAUSED)) {
        if (chapterFraction != null) LinearProgressIndicator(progress = { chapterFraction }, modifier = Modifier.fillMaxWidth())
        else if (total != null && total > 0) LinearProgressIndicator(
            progress = { (job.bytesDownloaded.toFloat() / total).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth())
        else if (job.state != QueueStates.PAUSED) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (job.stage in setOf("audio_connect", "audio_network_retry", "audio_verify") && job.currentChapter != null && chapters != null) {
        Text(stringResource(R.string.audio_stage_chapter, stringResource(when(job.stage) {
            "audio_connect" -> R.string.audio_connect
            "audio_network_retry" -> R.string.audio_network_retry
            else -> R.string.audio_verify
        }), job.currentChapter, chapters), style = MaterialTheme.typography.bodySmall)
    }
    if (job.stage in setOf("download", "audio_connect", "audio_network_retry", "audio_verify") && job.chapterBytes != null && job.chapterTotalBytes != null && chapters != null) {
        Text(stringResource(R.string.audio_current_chapter, (job.currentChapter ?: ((job.chaptersDone ?: 0) + 1)).coerceIn(1, chapters),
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
    if (job.state == QueueStates.FAILED && job.stage != null) {
        Text(stringResource(R.string.queue_failed_stage, stringResource(when(job.stage) {
            "audio_cache_check" -> R.string.audio_cache_check
            "audio_connect" -> R.string.audio_connect
            "audio_network_retry" -> R.string.audio_network_retry
            "audio_verify" -> R.string.audio_verify
            "audio_cover" -> R.string.audio_cover_stage
            "audio_metadata" -> R.string.audio_metadata_stage
            "download" -> if (job.bookId.startsWith("AudioBook:")) R.string.audio_transfer else R.string.epub_transfer
            "validate" -> R.string.epub_validate
            "prepare" -> R.string.epub_prepare_stage
            "save" -> if (job.bookId.startsWith("AudioBook:")) R.string.audio_save else R.string.epub_save
            else -> R.string.epub_metadata
        })), style = MaterialTheme.typography.bodySmall)
    }
    if (job.state == QueueStates.FAILED) Text(stringResource(when(job.errorCode) {
        "folder" -> R.string.epub_folder
        "auth" -> R.string.epub_auth
        "books_401" -> R.string.books_http_401
        "books_403" -> R.string.books_http_403
        "consent" -> R.string.books_consent_required
        "denied" -> R.string.epub_denied
        "unavailable" -> R.string.epub_unavailable
        "protected" -> R.string.epub_protected
        "epub_limit" -> R.string.epub_limit
        "epub_unsafe" -> R.string.epub_unsafe
        "epub_crc" -> R.string.epub_crc
        "epub_container" -> R.string.epub_container
        "epub_package" -> R.string.epub_package
        "epub_mime_missing" -> R.string.epub_mime_missing
        "epub_mime" -> R.string.epub_mime
        "epub_zip" -> R.string.epub_zip
        "epub_prepare" -> R.string.epub_prepare
        "audio_export_unavailable" -> R.string.audio_export_unavailable
        "audio_origin" -> R.string.audio_origin
        "audio_incomplete" -> R.string.audio_incomplete
        "audio_limit" -> R.string.audio_limit
        "audio_invalid" -> R.string.audio_invalid
        "audio_cache" -> R.string.audio_cache_error
        "audio_metadata" -> R.string.audio_metadata_error
        "rate" -> R.string.search_rate
        "network" -> R.string.search_network
        else -> R.string.epub_invalid
    }), color = MaterialTheme.colorScheme.error)

}

/** A user-controlled shortcut only; never requests an exemption automatically. */
@Composable
private fun DownloadBatterySettings() {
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
