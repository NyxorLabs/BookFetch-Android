package ru.nyxor.bookfetch.provider.litres

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookReference

private enum class LibrarySection { ALL, IN_PROGRESS, MY_BOOKS }

private class LibraryView(
    val library: FoundationLibrary?,
    val outcome: FoundationAccountOutcome,
    val accountState: FoundationAccountState
)

/** Read-only QA presentation. Session tokens never enter Compose state. */
@Composable
internal fun FoundationLibraryDialog(
    account: FoundationAccount,
    coverLoader: ImageLoader,
    catalog: LitresPublicCatalog,
    onClose: () -> Unit,
    onAccountOutcome: (FoundationAccountOutcome, FoundationAccountState) -> Unit
) {
    var section by remember { mutableStateOf(LibrarySection.ALL) }
    var attempt by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(true) }
    var view by remember { mutableStateOf<LibraryView?>(null) }
    var metadataIncomplete by remember { mutableStateOf(false) }

    LaunchedEffect(attempt) {
        busy = true
        view = null
        metadataIncomplete = false
        try {
            val result = withContext(Dispatchers.IO) {
                val loaded = account.library(FoundationLibraryQuery.FIRST_PAGE)
                val status = when (loaded) {
                    is FoundationLibraryResult.Loaded -> FoundationAccountOutcome.Verified
                    is FoundationLibraryResult.Refused -> FoundationAccountOutcome.Refused(loaded.reason)
                    FoundationLibraryResult.NoSession -> FoundationAccountOutcome.NoSession
                    FoundationLibraryResult.StorageFailure -> FoundationAccountOutcome.StorageFailure
                }
                LibraryView((loaded as? FoundationLibraryResult.Loaded)?.library, status, account.state())
            }
            view = result
            onAccountOutcome(result.outcome, result.accountState)
            // Keep the authenticated library available even if public metadata fails.
            // No session values or authenticated transport are passed to enrichment.
            val original = result.library
            if (original != null) {
                val enriched = catalog.enrichUnknown(original)
                view = LibraryView(enriched.library, result.outcome, result.accountState)
                metadataIncomplete = enriched.incomplete
            }
        } finally {
            busy = false
        }
    }

    val loaded = view?.library
    val error = view?.outcome
    val canRefresh = loaded != null ||
        error == FoundationAccountOutcome.Refused(FoundationAuthResult.TransportFailure)
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(stringResource(R.string.litres_library_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(R.string.litres_library_loading))
                } else if (loaded != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(section == LibrarySection.ALL, { section = LibrarySection.ALL },
                            label = { Text(stringResource(R.string.litres_library_all, loaded.books.size)) },
                            modifier = Modifier.testTag("litres-library-all"))
                        FilterChip(section == LibrarySection.MY_BOOKS, { section = LibrarySection.MY_BOOKS },
                            label = { Text(stringResource(R.string.litres_library_my_books, loaded.library.books.size)) },
                            modifier = Modifier.testTag("litres-library-my-books"))
                    }
                    FilterChip(section == LibrarySection.IN_PROGRESS, { section = LibrarySection.IN_PROGRESS },
                        label = { Text(stringResource(R.string.litres_library_in_progress, loaded.inProgress.books.size)) },
                        modifier = Modifier.testTag("litres-library-in-progress"))
                    val books = when (section) {
                        LibrarySection.ALL -> loaded.books
                        LibrarySection.IN_PROGRESS -> loaded.inProgress.books
                        LibrarySection.MY_BOOKS -> loaded.library.books
                    }
                    if (!loaded.complete) Text(stringResource(R.string.litres_library_partial),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                    if (metadataIncomplete) Text(stringResource(R.string.litres_library_metadata_partial),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                    if (books.isEmpty()) Text(stringResource(R.string.litres_library_empty))
                    else key(section) {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)
                            .testTag("litres-library-results"),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(books, key = { it.id }) { book ->
                                LibraryBookRow(book, coverLoader)
                            }
                        }
                    }
                } else {
                    val message = when (error) {
                        FoundationAccountOutcome.NoSession -> R.string.litres_signed_out
                        FoundationAccountOutcome.StorageFailure -> R.string.litres_storage_failure
                        is FoundationAccountOutcome.Refused -> when (val reason = error.result) {
                            FoundationAuthResult.TransportFailure -> R.string.litres_network_failure
                            FoundationAuthResult.ChallengeRequired -> R.string.litres_foundation_challenge
                            FoundationAuthResult.ConfigurationRequired -> R.string.litres_configuration_required
                            is FoundationAuthResult.Rejected -> when (reason.status) {
                                401 -> R.string.litres_foundation_unauthorized
                                403, 429 -> R.string.litres_foundation_refused
                                else -> R.string.litres_library_failed
                            }
                            else -> R.string.litres_invalid_response
                        }
                        else -> R.string.litres_library_failed
                    }
                    Text(stringResource(message), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = onClose) {
                Text(stringResource(R.string.litres_browser_close))
            }
        },
        dismissButton = {
            TextButton(enabled = !busy && canRefresh, onClick = { busy = true; attempt++ }) {
                Text(stringResource(R.string.litres_library_refresh))
            }
        }
    )
}

@Composable
private fun LibraryBookRow(book: BookReference, coverLoader: ImageLoader) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            book.coverUrl?.let(FoundationLibraryProtocol::cover)?.let { url ->
                AsyncImage(model = url, imageLoader = coverLoader, contentDescription = null,
                    modifier = Modifier.width(48.dp).height(72.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(book.title, style = MaterialTheme.typography.titleSmall)
                if (book.authors.isNotEmpty())
                    Text(book.authors.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(when (book.kind) {
                    BookKind.TEXT -> R.string.litres_library_text
                    BookKind.AUDIO -> R.string.litres_library_audio
                    BookKind.COMIC -> R.string.litres_library_comic
                    else -> R.string.litres_library_unknown
                }), style = MaterialTheme.typography.labelSmall)
                if (book.narrators.isNotEmpty())
                    Text(stringResource(R.string.litres_library_narrator, book.narrators.joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
