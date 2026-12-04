package ru.nyxor.bookfetch

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.nyxor.bookfetch.provider.*

@Composable
fun YandexSearchScreen(provider: BookProvider, imageLoader: ImageLoader, downloader: YandexEpubDownloader, folder: String?) {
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
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var downloadBusy by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf<EpubProgress?>(null) }
    var downloadStatus by remember { mutableStateOf<String?>(null) }

    fun startDownload(book: BookReference) {
        if (downloadBusy) return
        downloadBusy = true
        downloadProgress = null
        downloadStatus = null
        downloadJob = scope.launch {
            try {
                downloader.download(book, folder) { value ->
                    withContext(Dispatchers.Main) { downloadProgress = value }
                }
                downloadStatus = "saved"
            } catch (e: CancellationException) { downloadStatus = "canceled"; throw e }
            catch (e: EpubFailure) { downloadStatus = e.code }
            catch (_: Exception) { downloadStatus = "invalid" }
            finally { downloadBusy = false; downloadProgress = null }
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
            title = { Text(stringResource(R.string.epub_download)) },
            text = { Text(stringResource(R.string.epub_confirm)) },
            confirmButton = { TextButton(onClick = { pending = null; startDownload(book) }) {
                Text(stringResource(R.string.epub_download))
            } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.yandex_cancel)) } })
    }
    if (downloadBusy) {
        val p = downloadProgress
        Text(stringResource(when(p?.stage) {
            "download" -> R.string.epub_transfer
            "validate" -> R.string.epub_validate
            "save" -> R.string.epub_save
            else -> R.string.epub_metadata
        }))
        val total = p?.total
        if (p != null && total != null && total > 0) {
            LinearProgressIndicator(progress = { (p.bytes.toFloat() / total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth())
        } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = { downloadJob?.cancel() }) { Text(stringResource(R.string.yandex_cancel)) }
    }
    downloadStatus?.let { code ->
        Text(stringResource(when(code) {
            "saved" -> R.string.epub_saved
            "canceled" -> R.string.epub_canceled
            "folder" -> R.string.epub_folder
            "auth" -> R.string.epub_auth
            "denied" -> R.string.epub_denied
            "unavailable" -> R.string.epub_unavailable
            "protected" -> R.string.epub_protected
            "rate" -> R.string.search_rate
            "network" -> R.string.search_network
            else -> R.string.epub_invalid
        }), color = if (code == "saved" || code == "canceled") MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.error)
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
                        if (book.kind == "TextBook") {
                            Button(enabled = !downloadBusy, onClick = { pending = book }) {
                                Text(stringResource(R.string.epub_download))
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
