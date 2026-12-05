package ru.nyxor.bookfetch

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.nyxor.bookfetch.provider.*

@Composable
fun YandexSearchScreen(provider: BookProvider, imageLoader: ImageLoader, queue: DownloadQueue, onOpenDownloads: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var activeQuery by remember { mutableStateOf("") }
    var books by remember { mutableStateOf(emptyList<BookReference>()) }
    var cursor by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    var pending by remember { mutableStateOf<BookReference?>(null) }
    var quality by remember { mutableStateOf(AudioQuality.MAX) }
    var outputMode by remember { mutableStateOf(AudioSaveMode.CHAPTERS) }
    var enqueueBusy by remember { mutableStateOf<String?>(null) }
    val enqueueMessages = remember { mutableStateMapOf<String, Int>() }
    val jobs by queue.jobs.collectAsStateWithLifecycle(initialValue = emptyList())
    val engineError by queue.engineError.collectAsStateWithLifecycle()
    val byBook = remember(jobs) { jobs.associateBy { it.providerId to it.bookId } }

    fun startDownload(book: BookReference, selectedQuality: AudioQuality, mode: AudioSaveMode) {
        if (enqueueBusy != null) return
        enqueueBusy = book.id
        enqueueMessages.remove(book.id)
        scope.launch {
            try {
                val added = queue.enqueue(book, exportAuthorized = true, quality = selectedQuality, mergeAudio = mode.merge, audioContainer = mode.container)
                enqueueMessages[book.id] = if (added) R.string.queue_added else R.string.queue_duplicate
                if (added) DownloadForegroundService.requestStart(context, queue)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { enqueueMessages[book.id] = R.string.queue_error }
            finally { enqueueBusy = null }
        }
    }

    fun search(more: Boolean) {
        if (busy) return
        val term = if (more) activeQuery else query.trim()
        if (term.isBlank()) return
        val next = if (more) cursor ?: return else null
        if (!more) { books = emptyList(); cursor = null; activeQuery = term }
        busy = true; error = null; attempted = true
        job = scope.launch {
            try {
                val page = provider.search(term, next)
                books = (if (more) books + page.books else page.books).distinctBy { it.id }.take(500)
                cursor = page.nextCursor?.takeIf { it != next && books.size < 500 }
                try { queue.rememberCovers(page.books) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* search results remain usable */ }
            } catch (e: CancellationException) { throw e }
            catch (e: CatalogFailure) { error = e.code }
            catch (_: Exception) { error = "invalid" }
            finally { busy = false }
        }
    }

    Text(stringResource(R.string.yandex_search_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.yandex_search_note))
    pending?.let { book ->
        AlertDialog(onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.queue_add)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (book.kind == "AudioBook") R.string.audio_confirm else R.string.epub_confirm))
                    if (book.kind == "AudioBook") {
                        Text(stringResource(R.string.audio_quality), style = MaterialTheme.typography.titleSmall)
                        Column(Modifier.fillMaxWidth().selectableGroup()) {
                            AudioQuality.entries.forEach { option ->
                                SettingsRadioRow(label = stringResource(audioQualityLabel(option)),
                                    selected = quality == option, enabled = true, onClick = { quality = option })
                            }
                        }
                        Text(stringResource(R.string.audio_quality_note), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.audio_output_mode), style = MaterialTheme.typography.titleSmall)
                        Column(Modifier.fillMaxWidth().selectableGroup()) {
                            AudioSaveMode.entries.forEach { mode ->
                                SettingsRadioRow(label = stringResource(audioSaveModeLabel(mode)),
                                    selected = outputMode == mode, enabled = true, onClick = { outputMode = mode })
                            }
                        }
                        if (outputMode.merge) Text(stringResource(R.string.audio_merge_note), style = MaterialTheme.typography.bodySmall)
                        if (outputMode == AudioSaveMode.M4B) Text(stringResource(R.string.audio_m4b_note), style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pending = null; startDownload(book, quality, outputMode) }) {
                Text(stringResource(if (book.kind == "AudioBook") R.string.audio_download else R.string.epub_download))
            } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.yandex_cancel)) } })
    }
    OutlinedTextField(value = query, onValueChange = { query = it.take(200) },
        label = { Text(stringResource(R.string.search_hint)) }, modifier = Modifier.fillMaxWidth(),
        singleLine = true, enabled = !busy)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { search(false) }, enabled = !busy && query.isNotBlank()) {
            Text(stringResource(R.string.search))
        }
        if (busy) OutlinedButton(onClick = { job?.cancel() }) { Text(stringResource(R.string.yandex_cancel)) }
    }
    if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    error?.let {
        Text(stringResource(when(it) {
            "network" -> R.string.search_network
            "rate" -> R.string.search_rate
            else -> R.string.search_failed
        }), color = MaterialTheme.colorScheme.error)
    }
    if (attempted && !busy && error == null && books.isEmpty()) Text(stringResource(R.string.search_no_results))
    books.forEach { book ->
        key(book.id) {
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (book.coverUrl != null) AsyncImage(model = book.coverUrl, imageLoader = imageLoader,
                        contentDescription = null, modifier = Modifier.width(64.dp).height(90.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(book.title, style = MaterialTheme.typography.titleMedium)
                        if (book.authors.isNotEmpty()) Text(book.authors.joinToString(", "))
                        Text(stringResource(when(book.kind) {
                            "TextBook" -> R.string.kind_text
                            "AudioBook" -> R.string.kind_audio
                            "ComicBook" -> R.string.kind_comic
                            "TextSerial" -> R.string.kind_serial
                            else -> R.string.kind_series
                        }))
                        if (book.kind in setOf("TextBook", "AudioBook")) {
                            val queued = byBook[book.providerId to book.id]
                            val adding = enqueueBusy == book.id
                            val message = enqueueMessages[book.id]
                            if (queued != null) {
                                DownloadJobSummary(queued, compact = true)
                                if (engineError && queued.state == QueueStates.QUEUED) Text(stringResource(R.string.download_service_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                OutlinedButton(onClick = onOpenDownloads, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.queue_open))
                                }
                            } else if (adding) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text(stringResource(R.string.queue_adding), style = MaterialTheme.typography.bodySmall)
                            } else {
                                Button(enabled = enqueueBusy == null, onClick = { quality = AudioQuality.MAX; outputMode = AudioSaveMode.CHAPTERS; pending = book }) {
                                    Text(stringResource(if (book.kind == "AudioBook") R.string.audio_download else R.string.epub_download))
                                }
                                message?.let {
                                    Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
                                        color = if (it == R.string.queue_error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                                    if (it != R.string.queue_error) TextButton(onClick = onOpenDownloads) {
                                        Text(stringResource(R.string.queue_open))
                                    }
                                }
                            }
                        }
                        book.sourceUrl?.let { url ->
                            TextButton(onClick = {
                                try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                catch (_: Exception) { error = "invalid" }
                            }) { Text(stringResource(R.string.open_source)) }
                        }
                    }
                }
            }
        }
    }
    if (cursor != null) OutlinedButton(enabled = !busy, onClick = { search(true) }) {
        Text(stringResource(R.string.search_more))
    }
}
