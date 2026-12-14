package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.nyxor.bookfetch.provider.*

internal fun ebookFormatLabel(format: EbookFormat): String = when(format) {
    EbookFormat.EPUB -> "EPUB"
    EbookFormat.FB2 -> "FB2"
    EbookFormat.FB2_ZIP -> "FB2.ZIP"
    EbookFormat.PDF -> "PDF"
}

/** No URL, token or account state is exposed to the host. A transfer handler
 * must revalidate the selected format and current export entitlement at execution.
 */
@Composable
internal fun EbookExportDialog(provider: BookProvider, book: BookReference,
    onClose: () -> Unit, onConfirm: (EbookFormat) -> Unit,
    existingFormats: Set<EbookFormat> = emptySet()) {
    var options by remember(provider, book.id) { mutableStateOf<EbookFormatOptions?>(null) }
    var selected by remember(provider, book.id) { mutableStateOf<EbookFormat?>(null) }
    var failure by remember(provider, book.id) { mutableStateOf<String?>(null) }
    var busy by remember(provider, book.id) { mutableStateOf(true) }
    LaunchedEffect(provider, book.id) {
        try {
            val available = withContext(Dispatchers.IO) {
                val comic = book.kind == BookKind.COMIC
                if (book.providerId != provider.id ||
                    (if (comic) !provider.supportsOriginalComicFormats else !provider.supportsEbookFormats))
                    throw CatalogFailure("unavailable")
                provider.ebookFormats(book.id).filter { (it == EbookFormat.PDF) == comic && it !in existingFormats }
            }
            val result = EbookFormatOptions(available)
            options = result
            selected = result.preferred
        } catch (e: CancellationException) { throw e }
        catch (e: CatalogFailure) { failure = e.code }
        catch (_: Exception) { failure = "invalid" }
        finally { busy = false }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.queue_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                DownloadConfirmationIdentity(book.title,if (book.kind == BookKind.COMIC) R.string.kind_comic_pdf else R.string.kind_text,selected?.let(::ebookFormatLabel),book.authors)
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(R.string.ebook_formats_loading))
                } else if (failure != null) {
                    Text(stringResource(when(failure) {
                        "network" -> R.string.search_network
                        "rate" -> R.string.search_rate
                        "unavailable" -> R.string.ebook_formats_unavailable
                        "ebook_local_access" -> R.string.ebook_local_access
                        "ebook_local_format" -> R.string.ebook_local_format
                        "ebook_source_denied" -> R.string.ebook_source_denied
                        "ebook_source_unavailable" -> R.string.ebook_source_unavailable
                        else -> R.string.search_failed
                    }),color=MaterialTheme.colorScheme.error)
                } else if (options?.preferred == null) {
                    Text(stringResource(if(existingFormats.isNotEmpty()) R.string.download_no_other_format else R.string.ebook_formats_unavailable))
                } else {
                    val offered = requireNotNull(options)
                    if(existingFormats.isNotEmpty()) Text(stringResource(R.string.download_existing_formats,
                        existingFormats.joinToString(", ",transform=::ebookFormatLabel)),style=MaterialTheme.typography.bodySmall)
                    if (offered.requiresChoice) {
                        Text(stringResource(R.string.ebook_format),style=MaterialTheme.typography.titleSmall)
                        Column(Modifier.selectableGroup()) {
                            for (format in offered.formats) {
                                Row(Modifier.fillMaxWidth().selectable(selected==format,
                                    onClick={ selected=format },role=Role.RadioButton)
                                    .testTag("ebook-format-"+format.id).heightIn(min=48.dp).padding(vertical=4.dp),
                                    verticalAlignment=Alignment.CenterVertically) {
                                    RadioButton(selected==format,onClick=null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(ebookFormatLabel(format))
                                }
                            }
                        }
                    }
                    Text(stringResource(R.string.epub_confirm))
                }
            }
        },
        confirmButton = {
            ExportDialogActions(stringResource(bookDownloadActionLabel(book.kind)),
                confirmEnabled=!busy && failure==null && selected!=null &&
                    options?.select(selected?.id.orEmpty())!=null,
                onConfirm={ selected?.let { format ->
                    if (!busy && failure==null && options?.select(format.id)==format) onConfirm(format)
                } },onDismiss=onClose,confirmTag="ebook-format-confirm")
        }
    )
}
