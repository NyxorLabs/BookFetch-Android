package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun DownloadsScreen(queue: DownloadQueue) {
    val jobs by queue.jobs.collectAsStateWithLifecycle(initialValue = emptyList())
    val engineError by queue.engineError.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pendingRetry by remember { mutableStateOf<String?>(null) }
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
            text = { Text(stringResource(R.string.epub_confirm)) },
            confirmButton = { TextButton(onClick = {
                pendingRetry = null
                change { queue.retry(id, exportAuthorized = true) }
            }) { Text(stringResource(R.string.queue_retry)) } },
            dismissButton = { TextButton(onClick = { pendingRetry = null }) {
                Text(stringResource(R.string.yandex_cancel))
            } })
    }
    Text(stringResource(R.string.queue_process_note), style = MaterialTheme.typography.bodySmall)
    if (jobs.any { it.state == QueueStates.QUEUED }) {
        Button(onClick = { queue.start() }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.queue_start))
        }
    }
    if (error || engineError) Text(stringResource(R.string.queue_error), color = MaterialTheme.colorScheme.error)
    if (jobs.isEmpty()) Text(stringResource(R.string.queue_empty))
    jobs.forEach { job ->
        key(job.id) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(job.title, style = MaterialTheme.typography.titleMedium)
                    Text(if (job.providerId == "yandex") stringResource(R.string.yandex_search_title) + " · EPUB" else job.providerId,
                        style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(when(job.state) {
                        QueueStates.QUEUED -> R.string.queue_queued
                        QueueStates.RUNNING -> when(job.stage) {
                            "download" -> R.string.epub_transfer
                            "validate" -> R.string.epub_validate
                            "prepare" -> R.string.epub_prepare_stage
                            "save" -> R.string.epub_save
                            else -> R.string.epub_metadata
                        }
                        QueueStates.CANCELLING -> R.string.queue_cancelling
                        QueueStates.COMPLETED -> R.string.epub_saved
                        QueueStates.FAILED -> R.string.queue_failed
                        QueueStates.CANCELED -> R.string.epub_canceled
                        QueueStates.INTERRUPTED -> R.string.queue_interrupted
                        else -> R.string.queue_error
                    }))
                    val total = job.totalBytes
                    if (job.state in setOf(QueueStates.RUNNING, QueueStates.CANCELLING)) {
                        if (total != null && total > 0) LinearProgressIndicator(
                            progress = { (job.bytesDownloaded.toFloat() / total).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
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
                            "download" -> R.string.epub_transfer
                            "validate" -> R.string.epub_validate
                            "prepare" -> R.string.epub_prepare_stage
                            "save" -> R.string.epub_save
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
                        "rate" -> R.string.search_rate
                        "network" -> R.string.search_network
                        else -> R.string.epub_invalid
                    }), color = MaterialTheme.colorScheme.error)
                    if (QueueStates.canCancel(job)) OutlinedButton(enabled = !busy, onClick = {
                        change { queue.cancel(job.id) }
                    }) { Text(stringResource(R.string.yandex_cancel)) }
                    if (QueueStates.canRetry(job.state)) Button(enabled = !busy, onClick = {
                        pendingRetry = job.id
                    }) { Text(stringResource(R.string.queue_retry)) }
                    if (QueueStates.canRemove(job.state)) TextButton(enabled = !busy, onClick = {
                        change { queue.remove(job.id) }
                    }) { Text(stringResource(R.string.queue_remove)) }
                }
            }
        }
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
