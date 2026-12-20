package ru.nyxor.bookfetch

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.nyxor.bookfetch.provider.*

/** Reuses the existing confirmation host for account libraries, without replacing their list. */
internal data class CatalogListActions(val onQuick: (BookReference)->Unit,val enabled: Boolean,
    val addingKey: String?,val messages: Map<String,Int>,val onAlternate: (BookReference)->Unit = {})

/** Match the second tap in the stationary screen, even if the footer has moved. */
private class PaginationTaps {
    private var releasing: PointerInputChange? = null
    private var pageTap: PointerInputChange? = null

    fun onLoadMoreClick() {
        // Only a pointer release can arm this. Accessibility and key clicks work independently.
        pageTap = releasing
    }

    val modifier = Modifier.pointerInput(this) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val previous = pageTap
            pageTap = null
            val repeat = previous != null &&
                down.uptimeMillis - previous.uptimeMillis in 0..viewConfiguration.doubleTapTimeoutMillis &&
                (down.position - previous.position).getDistance() <= viewConfiguration.touchSlop
            val up = waitForUpOrCancellation(PointerEventPass.Initial) ?: return@awaitEachGesture
            if (repeat) up.consume()
            // The button handles its click between the Initial and Final passes of this release.
            releasing = up
            try {
                awaitPointerEvent(PointerEventPass.Final)
            } finally {
                releasing = null
            }
        }
    }
}

@Composable
internal fun ProviderSearchScreen(provider: BookProvider, imageLoader: ImageLoader, queue: DownloadQueue, settings: AppSettings,
    searchState: ProviderSearchState, searchScope: CoroutineScope, scroll: LazyListState,
    query: String, onQueryChange: (String)->Unit, jobs: List<DownloadJobEntity>, modifier: Modifier,
    sources: List<BookProvider> = listOf(provider), onSelectSource: (String) -> Unit = {},
    unified: UnifiedSearchSession? = null, selectedIds: Set<String> = setOf(provider.id),
    onSelectSources: suspend (Set<String>) -> Unit = {},
    libraryContent: (@Composable (CatalogListActions)->Unit)? = null,
    libraryUsesUnifiedKeys: Boolean = false,
    onOpenDownloads: () -> Unit) {
    val context=LocalContext.current
    val language=LocalConfiguration.current.locales[0].language
    val scope=rememberCoroutineScope()
    val focus=LocalFocusManager.current
    val results=searchState.results
    val categories=remember(provider.searchKinds) { SearchCategory.options(provider.searchKinds) }
    val category=searchState.effectiveCategory(provider.searchKinds)
    LaunchedEffect(searchState,provider.searchKinds) {
        if(searchState.category!=category) searchState.category=category
    }
    val books=if (unified != null) unified.snapshot?.books.orEmpty()
        else remember(results.books,category) { results.visible(category) }
    val registry=remember(sources) { ProviderRegistry(sources) }
    fun providerFor(book: BookReference): BookProvider? = registry.get(book.providerId)
    fun bookKey(book: BookReference): String = if (unified == null && !libraryUsesUnifiedKeys) book.id else unifiedBookKey(book)
    val cursor=results.cursor
    val busy=results.status==SearchStatus.LOADING
    val changed=results.activeQuery.isNotBlank() && results.activeQuery!=query.trim()
    val error=results.error

    var pending by remember { mutableStateOf<BookReference?>(null) }
    var pendingAlternate by remember { mutableStateOf(false) }
    var detailRoutes by searchState.catalogRoutes
    var selectedProfile by remember { mutableStateOf(AudioProfileChoice(AudioProfiles.DEFAULT, AudioSelection())) }
    var selectedQuality by remember { mutableStateOf(AudioQuality.MAX) }
    var selectedComicFormat by remember { mutableStateOf(ComicFormat.CBZ) }
    var enqueueBusy by searchState.enqueueBusy
    var serialBook by remember { mutableStateOf<BookReference?>(null) }
    var serialContents by remember { mutableStateOf<SerialContents?>(null) }
    var serialError by remember { mutableStateOf<String?>(null) }
    var serialBusy by remember { mutableStateOf(false) }
    var serialJob by remember { mutableStateOf<Job?>(null) }
    var serialRequest by remember { mutableIntStateOf(0) }
    var seriesBook by remember { mutableStateOf<BookReference?>(null) }
    var seriesMembership by remember { mutableStateOf<SeriesReference?>(null) }
    var seriesContents by remember { mutableStateOf<SeriesContents?>(null) }
    var seriesError by remember { mutableStateOf<String?>(null) }
    var seriesBusy by remember { mutableStateOf(false) }
    var seriesJob by remember { mutableStateOf<Job?>(null) }
    var seriesSelected by remember { mutableStateOf(setOf<String>()) }
    var batchBusy by searchState.batchBusy
    var batchResult by remember { mutableStateOf<Triple<Int,Int,Int>?>(null) }
    val seriesResults=searchState.seriesResults
    val enqueueMessages=searchState.enqueueMessages
    var sourceOpenError by remember { mutableStateOf(false) }
    val engineError by queue.engineError.collectAsStateWithLifecycle()
    val jobsByBook=remember(jobs) { jobs.groupBy { it.providerId to it.bookId } }
    val byBook=remember(jobsByBook) { jobsByBook.mapValues { (_,rows) -> rows.first() } }

    fun prepareDownload(book: BookReference,alternate: Boolean=false) {
        pendingAlternate=alternate
        selectedQuality=AudioQuality.MAX
        selectedComicFormat=if(alternate && book.kind==BookKind.COMIC &&
            jobsByBook[book.providerId to book.id].orEmpty().any { DownloadVariant.of(it).format=="cbz" })
            ComicFormat.PDF else ComicFormat.CBZ
        selectedProfile=AudioProfiles.resolveDefault(settings.defaultAudioProfile,settings.audioProfiles,BuildConfig.MP3_NATIVE)
        pending=book
    }

    fun startDownload(book: BookReference, selected: AudioSelection, quality: AudioQuality, comicFormat: ComicFormat, ebookFormat: EbookFormat? = null, audioSourceVariant: String? = null) {
        if (enqueueBusy != null || batchBusy || providerFor(book)?.offersDownload(book) != true) return
        val key=bookKey(book)
        enqueueBusy = key
        enqueueMessages.remove(key)
        searchScope.launch {
            try {
                val added = queue.enqueue(book, exportAuthorized = true, quality = quality, mergeAudio = selected.mode.merge,
                    audioContainer = selected.mode.container,
                    audioEncoding = selected.encoding.stored.takeIf { selected.mode.transcodes },
                    comicFormat = comicFormat.stored.takeIf { book.kind=="ComicBook" },
                    ebookFormat = ebookFormat?.id, audioSourceVariant = audioSourceVariant)
                enqueueMessages[key] = if (added) R.string.queue_added else R.string.queue_duplicate
                if (added) DownloadForegroundService.requestStart(context, queue)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { enqueueMessages[key] = R.string.queue_error }
            finally { enqueueBusy = null }
        }
    }

    fun openSerial(book: BookReference) {
        val provider=providerFor(book) ?: return
        serialJob?.cancel()
        val request=++serialRequest
        serialBook=book
        serialContents=null
        serialError=null
        serialBusy=true
        serialJob=scope.launch {
            try {
                val result=provider.serial(book.id)
                if (request==serialRequest) serialContents=result
            } catch (e: CancellationException) { throw e }
            catch (e: CatalogFailure) { if (request==serialRequest) serialError=e.code }
            catch (_: Exception) { if (request==serialRequest) serialError="invalid" }
            finally { if (request==serialRequest) serialBusy=false }
        }
    }

    fun closeSerial() {
        serialRequest++
        serialJob?.cancel()
        serialBook=null
        serialBusy=false
    }

    fun openSeries(book: BookReference, membership: SeriesReference? = null) {
        val provider=providerFor(book) ?: return
        seriesJob?.cancel()
        seriesMembership=membership
        seriesBook=book
        seriesContents=null
        seriesError=null
        seriesSelected=emptySet()
        batchResult=null
        selectedQuality=AudioQuality.MAX
        selectedComicFormat=ComicFormat.CBZ
        selectedProfile=AudioProfiles.resolveDefault(settings.defaultAudioProfile,settings.audioProfiles,BuildConfig.MP3_NATIVE)
        seriesBusy=true
        seriesJob=scope.launch {
            try {
                val response=if (membership != null) provider.seriesForBook(book.id,membership.id) else provider.series(book.id)
                seriesContents=response.copy(books=provider.validateBooks(response.books))
            } catch (e: CancellationException) { throw e }
            catch (e: CatalogFailure) { seriesError=e.code }
            catch (_: Exception) { seriesError="invalid" }
            finally { seriesBusy=false }
        }
    }

    fun enqueueSeries(items: List<BookReference>, profile: AudioSelection, quality: AudioQuality, comicFormat: ComicFormat) {
        if (batchBusy || items.isEmpty()) return
        val seriesId=seriesBook?.let(::bookKey) ?: return
        batchBusy=true
        batchResult=null
        var added=0
        var skipped=0
        val failedIds=mutableSetOf<String>()
        searchScope.launch {
            try {
                for (book in items) {
                    try {
                        val audio=book.kind=="AudioBook"
                        if (queue.enqueue(book,exportAuthorized=true,quality=quality,
                                mergeAudio=audio && profile.mode.merge,
                                audioContainer=profile.mode.container.takeIf { audio },
                                audioEncoding=profile.encoding.stored.takeIf { audio && profile.mode.transcodes },
                                comicFormat=comicFormat.stored.takeIf { book.kind=="ComicBook" })) added++
                        else skipped++
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failedIds.add(book.id) }
                }
                val result=Triple(added,skipped,failedIds.size)
                seriesResults[seriesId]=result
                batchResult=result
                // Keep only failed items selected for a retry; duplicates
                // already belong to the queue and need no further action.
                seriesSelected=failedIds.toSet()
                // Retain the summary when variants were skipped or failed.
                if (failedIds.isEmpty() && skipped==0) seriesBook=null
            } finally {
                if (added>0) DownloadForegroundService.requestStart(context,queue)
                batchBusy=false
            }
        }
    }

    fun search(more: Boolean) {
        val current=searchState.results
        val started=current.begin(query,more,provider.maxLoadedSearchResults) ?: return
        if(!more) scroll.requestScrollToItem(0)
        searchState.results=started
        focus.clearFocus()
        sourceOpenError=false
        searchState.job=searchScope.launch(start=CoroutineStart.UNDISPATCHED) {
            try {
                val page=SearchEngine.executeLegacy(provider,started.pendingRequest())
                try { queue.rememberCovers(page.items) }
                catch(e: CancellationException) { throw e }
                catch(_: Exception) { /* optional cover backfill */ }
                searchState.results=started.complete(page)
            } catch(e: CancellationException) {
                searchState.results=started.cancel()
                throw e
            } catch(e: CatalogFailure) { searchState.results=started.fail(e.code) }
            catch(_: Exception) { searchState.results=started.fail("invalid") }
        }
    }

    serialBook?.let { serial ->
        AlertDialog(onDismissRequest={closeSerial()},title={Text(serial.title)},
            text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    if(serialBusy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.serial_loading))
                    }
                    serialError?.let { code ->
                        Text(stringResource(when(code) {
                            "auth" -> R.string.series_auth
                            "network" -> R.string.search_network
                            "rate" -> R.string.search_rate
                            "serial_limit" -> R.string.serial_limit
                            "serial_incomplete" -> R.string.serial_incomplete
                            else -> R.string.search_failed
                        }),color=MaterialTheme.colorScheme.error)
                    }
                    serialContents?.let { contents ->
                        contents.total?.let { Text(stringResource(R.string.serial_count,it)) }
                        when(contents.readable) {
                            false -> Text(stringResource(R.string.serial_denied),color=MaterialTheme.colorScheme.error)
                            null -> Text(stringResource(R.string.serial_unknown))
                            true -> {
                                Text(stringResource(R.string.serial_available_count,
                                    contents.episodes.count { it.readable==true },contents.episodes.size))
                                if(contents.episodes.isEmpty()) Text(stringResource(R.string.serial_empty))
                                contents.episodes.forEach { episode ->
                                    Column(Modifier.fillMaxWidth().padding(vertical=4.dp)) {
                                        Text(if(episode.title.isBlank()) stringResource(R.string.serial_episode,episode.position)
                                            else "${episode.position}. ${episode.title}")
                                        Text(stringResource(when(episode.readable) {
                                            true -> R.string.serial_available
                                            false -> R.string.serial_denied
                                            null -> R.string.serial_unknown
                                        }),style=MaterialTheme.typography.bodySmall,
                                            color=if(episode.readable==false) MaterialTheme.colorScheme.error
                                            else MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    HorizontalDivider()
                                }
                                Text(stringResource(R.string.serial_preview_note),style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton={TextButton(onClick={closeSerial()}){Text(stringResource(R.string.serial_close))}},
            dismissButton={
                if(!serialBusy) TextButton(onClick={openSerial(serial)}){Text(stringResource(R.string.serial_refresh))}
            })
    }
    seriesBook?.let { series ->
        val provider=providerFor(series) ?: return@let
        val individual=seriesMembership != null
        val available=seriesContents?.books.orEmpty().filter {
            if(individual) provider.offersDownload(it) && (it.providerId to it.id) !in byBook
            else SeriesBatchExport.eligible(provider,it,byBook.keys,exact=false)
        }.distinctBy { it.id }
        val selection=available.filter { it.id in seriesSelected }
        val hasAudio=selection.any { it.kind=="AudioBook" }
        AlertDialog(onDismissRequest={ if (!batchBusy) { seriesJob?.cancel(); seriesBook=null } },
            title={Text(seriesMembership?.title ?: series.title)},
            text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    if (seriesBusy || batchBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    seriesError?.let {
                        Text(stringResource(if (it=="auth") R.string.series_auth else R.string.search_failed),
                            color=MaterialTheme.colorScheme.error)
                        TextButton(onClick={openSeries(series,seriesMembership)}) { Text(stringResource(R.string.search)) }
                    }
                    seriesContents?.let { contents ->
                        if(contents.limited) Text(stringResource(R.string.series_limited))
                        if(contents.books.isEmpty()) Text(stringResource(R.string.search_no_results))
                        if (!individual) Row {
                            TextButton(enabled=!batchBusy && available.isNotEmpty(),
                                onClick={seriesSelected=available.map { it.id }.toSet()}) { Text(stringResource(R.string.series_select_all)) }
                            TextButton(enabled=!batchBusy,onClick={seriesSelected=emptySet()}) { Text(stringResource(R.string.series_clear)) }
                        }
                        contents.books.forEach { book ->
                            val eligible=book in available && !batchBusy
                            val checked=book.id in seriesSelected && book in available
                            Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                                .then(if (individual) Modifier else Modifier.toggleable(value=checked,enabled=eligible,role=Role.Checkbox,
                                    onValueChange={ selected -> seriesSelected=if(selected) seriesSelected+book.id else seriesSelected-book.id }))
                                .padding(vertical=4.dp),
                                verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                                if (!individual) {
                                    Checkbox(checked=checked,enabled=eligible,onCheckedChange=null)
                                    Spacer(Modifier.width(8.dp))
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(listOfNotNull(book.position,book.title).joinToString(". "))
                                    Text(stringResource(when(book.kind) {
                                        "AudioBook" -> R.string.kind_audio
                                        "TextBook" -> R.string.kind_text
                                        "TextSerial" -> R.string.kind_serial
                                        else -> R.string.kind_comic
                                    }),style=MaterialTheme.typography.bodySmall)
                                    if ((book.providerId to book.id) in byBook) Text(stringResource(
                                        if(!individual && book in available) R.string.series_batch_existing
                                        else R.string.queue_duplicate),style=MaterialTheme.typography.bodySmall)
                                    else if (!provider.offersDownload(book)) Text(stringResource(R.string.series_unsupported),style=MaterialTheme.typography.bodySmall)
                                }
                                if (individual && eligible) TextButton(enabled=enqueueBusy==null,onClick={
                                    seriesJob?.cancel()
                                    seriesBook=null
                                    selectedQuality=AudioQuality.MAX
                                    selectedComicFormat=ComicFormat.CBZ
                                    selectedProfile=AudioProfiles.resolveDefault(settings.defaultAudioProfile,settings.audioProfiles,BuildConfig.MP3_NATIVE)
                                    pending=book
                                }) { Text(stringResource(R.string.ebook_download)) }
                            }
                        }
                        if(hasAudio) {
                            if (provider.supportsAudioQualitySelection)
                                AudioSourceQualityPicker(selectedQuality) { if(!batchBusy) selectedQuality=it }
                            Text(stringResource(R.string.audio_profile_title))
                            AudioProfilePicker(settings.audioProfiles,profileLabel(selectedProfile.id,settings.audioProfiles),
                                !batchBusy,selectedId=selectedProfile.id) { id,value -> selectedProfile=AudioProfileChoice(id,value) }
                            AudioProfileSummary(selectedProfile.selection)
                        }
                        if(selection.isNotEmpty()) {
                            Text(stringResource(R.string.series_batch_variants),style=MaterialTheme.typography.bodySmall)
                            Text(stringResource(R.string.series_consent))
                        }
                        if(selection.any { it.kind=="ComicBook" }) {
                            ComicFormatPicker(selectedComicFormat,!batchBusy) { selectedComicFormat=it }
                            Text(stringResource(R.string.search_comic_export_notice))
                        }
                        batchResult?.let { Text(stringResource(R.string.series_batch_summary,it.first,it.second,it.third)) }
                    }
                }
            },
            confirmButton={ExportDialogActions(
                if(individual) null else stringResource(R.string.series_download_selected,selection.size),
                confirmEnabled=selection.isNotEmpty() && !batchBusy && !seriesBusy,
                dismissEnabled=!batchBusy,
                onConfirm={enqueueSeries(selection,selectedProfile.selection,selectedQuality,selectedComicFormat)},
                onDismiss={seriesJob?.cancel();seriesBook=null},dismissTag="search-series-close")})
    }
    fun push(route: CatalogDetailRoute) {
        detailRoutes=pushCatalogRoute(detailRoutes,route)
    }
    fun openCatalogSeries(target: SeriesBrowseTarget,seed: BookReference? = null) {
        val candidates=(listOfNotNull(seed)+books).distinctBy { it.providerId to it.id }
        push(CatalogDetailRoute.Series(SeriesBrowseUiState(target,candidates)))
    }
    fun closeCatalogDetails() { detailRoutes=detailRoutes.dropLast(1) }
    fun openPerson(person: BookReference,preferred: PersonWorksMode?=null): Boolean {
        val source=providerFor(person) ?: return false
        val modes=source.personWorksModes(person)
        val initial=preferred?.takeIf { it in modes } ?: defaultPersonMode(modes,unified?.snapshot?.request?.category)
            ?: return false
        push(CatalogDetailRoute.Person(PersonCatalogState(person,modes,initial)))
        return true
    }
    fun openCatalogBook(book: BookReference) {
        val source=providerFor(book) ?: return
        val target=SeriesBrowse.fromEntity(book)
        if(target!=null) openCatalogSeries(target)
        else if(book.kind==BookKind.SERIES && source.supportsSeries) {
            val native=SeriesBrowseTarget(book.providerId,SeriesReference(book.id,book.title))
            push(CatalogDetailRoute.Series(SeriesBrowseUiState(native,emptyList(),book)))
        } else if(!openPerson(book)) push(CatalogDetailRoute.Book(book))
    }
    fun quickCatalogBook(book: BookReference) {
        if((book.providerId to book.id) in byBook) onOpenDownloads()
        else if(enqueueBusy==null && !batchBusy && pending==null) prepareDownload(book)
    }
    fun alternateCatalogBook(book: BookReference) {
        val source=providerFor(book) ?: return
        if(enqueueBusy==null && !batchBusy && pending==null && DownloadVariant.canChooseAnother(source,book))
            prepareDownload(book,alternate=true)
    }
    val catalogPage=activeCatalogPage(detailRoutes)
    BackHandler(enabled=detailRoutes.isNotEmpty() &&
        pending==null && serialBook==null && seriesBook==null && !batchBusy &&
        (catalogPage as? CatalogDetailRoute.Series)?.state?.batchOpen!=true &&
        (catalogPage as? CatalogDetailRoute.Person)?.catalog?.current?.batchOpen!=true) { closeCatalogDetails() }

    pending?.let { book ->
        val provider=providerFor(book) ?: return@let
        if ((provider.supportsEbookFormats && book.kind == BookKind.TEXT) ||
            (provider.supportsOriginalComicFormats && book.kind == BookKind.COMIC)) {
            EbookExportDialog(provider, book, onClose = { pending = null }, onConfirm = { format ->
                pending = null
                startDownload(book, AudioSelection(), AudioQuality.MAX,
                    if (format == EbookFormat.PDF) ComicFormat.PDF else selectedComicFormat, format)
            },existingFormats=jobsByBook[book.providerId to book.id].orEmpty()
                .mapNotNull { EbookFormat.fromId(DownloadVariant.of(it).format) }.toSet())
        } else if (provider.supportsAudioSourceVariants && book.kind == BookKind.AUDIO) {
            AudioSourceExportDialog(provider, book, settings, selectedProfile,
                onClose = { pending = null }, onConfirm = { variant, profile ->
                    pending = null
                    startDownload(book, profile, AudioQuality.MAX, selectedComicFormat, audioSourceVariant = variant)
                })
        } else {
            val existing=jobsByBook[book.providerId to book.id].orEmpty()
            val duplicate=pendingAlternate && existing.any { row ->
                val candidate=when(book.kind) {
                    BookKind.COMIC -> DownloadVariant(book.providerId,book.id,book.kind,selectedComicFormat.stored)
                    BookKind.AUDIO -> {
                        val selection=selectedProfile.selection
                        DownloadVariant(book.providerId,book.id,book.kind,
                            AudioSaveMode.fromStored(selection.mode.merge,selection.mode.container).name,
                            selectedQuality.stored,selection.encoding.stored.takeIf { selection.mode.transcodes })
                    }
                    else -> null
                }
                candidate!=null && DownloadVariant.of(row)==candidate
            }
            AlertDialog(onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.queue_add)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DownloadConfirmationIdentity(book.title,when(book.kind) {
                        "AudioBook" -> R.string.kind_audio
                        "TextSerial" -> R.string.kind_serial
                        "ComicBook" -> if (book.providerId == "litres") R.string.kind_comic_pdf else R.string.kind_comic
                        else -> R.string.kind_text
                    },when(book.kind) {"AudioBook" -> null; "ComicBook" -> selectedComicFormat.label; else -> "EPUB"},book.authors)
                    BookEditionDetails(book)
                    Text(stringResource(when(book.kind) {"AudioBook" -> R.string.audio_confirm; "ComicBook" -> R.string.comic_confirm; else -> R.string.epub_confirm}))
                    if(book.kind=="ComicBook") {
                        ComicFormatPicker(selectedComicFormat) { selectedComicFormat=it }
                        Text(stringResource(R.string.search_comic_export_notice))
                    }
                    if (book.kind == "AudioBook") {
                        if (provider.supportsAudioQualitySelection)
                            AudioSourceQualityPicker(selectedQuality) { selectedQuality = it }
                        Text(stringResource(R.string.audio_profile_title), style = MaterialTheme.typography.titleSmall)
                        AudioProfilePicker(settings.audioProfiles, label = profileLabel(selectedProfile.id,settings.audioProfiles),
                            enabled = true, selectedId=selectedProfile.id,onSelect = { id, value -> selectedProfile = AudioProfileChoice(id,value) })
                        AudioProfileSummary(selectedProfile.selection)
                        Text(stringResource(R.string.audio_profile_settings_hint),style = MaterialTheme.typography.bodySmall)
                    }
                    if(duplicate) Text(stringResource(R.string.queue_duplicate),color=MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = { ExportDialogActions(stringResource(bookDownloadActionLabel(book.kind)),
                confirmEnabled=!duplicate,
                onConfirm = { if(!duplicate) { pending = null; startDownload(book, if (book.kind == "AudioBook") selectedProfile.selection else AudioSelection(),
                    if (book.kind == "AudioBook") selectedQuality else AudioQuality.MAX, selectedComicFormat) } },
                onDismiss = { pending = null }) })
        }
    }
    when(val route=detailRoutes.lastOrNull()) {
        is CatalogDetailRoute.Book -> {
            val book=route.book
            val source=providerFor(book)
            if(source!=null) key(route) {
                val queued=byBook[book.providerId to book.id]
                BookDetailsPage(source,book,imageLoader,route,modifier,onClose={closeCatalogDetails()},
                    onOpenSeries={ membership ->
                        SeriesBrowse.fromMember(book,membership)?.let { target -> openCatalogSeries(target,book) }
                    },
                    queued=queued,existingJobs=jobsByBook[book.providerId to book.id].orEmpty(),
                    engineError=engineError,adding=enqueueBusy==bookKey(book),
                    message=enqueueMessages[bookKey(book)],actionsEnabled=enqueueBusy==null && !batchBusy,
                    onDownload={prepareDownload(book)},onOpenDownloads={
                        onOpenDownloads()
                    },
                    onOpenSerial=if(book.kind==BookKind.SERIAL && source.supportsSerial) ({openSerial(book)}) else null,
                    onOpenCollection=if(book.kind==BookKind.SERIES && source.supportsSeries) ({openCatalogBook(book)}) else null,
                    onSourceError={sourceOpenError=true},
                    onOpenPersonWorks=if(source.personWorksModes(book).isNotEmpty()) ({ mode ->
                        openPerson(book,mode)
                    }) else null,
                    onOpenPerson={ person -> if(person.providerId==book.providerId) openPerson(person) })
            }
            return
        }
        else -> Unit
    }
    suspend fun enqueueExactCatalogBatch(source: BookProvider,items: List<BookReference>,format: EbookFormat,
        variant: String,profile: AudioSelection): SeriesBatchResult {
        if(batchBusy || enqueueBusy!=null) return SeriesBatchResult(0,items.size,emptyList())
        var added=0
        var skipped=0
        val failures=mutableListOf<Pair<String,String>>()
        batchBusy=true
        try {
            for(book in items) {
                try {
                    val choice=SeriesBatchExport.resolve(source,book,format,variant)
                    val audio=book.kind==BookKind.AUDIO
                    val selected=if(audio) profile else AudioSelection()
                    if(queue.enqueue(book,exportAuthorized=true,quality=AudioQuality.MAX,
                        mergeAudio=audio && selected.mode.merge,
                        audioContainer=selected.mode.container.takeIf { audio },
                        audioEncoding=selected.encoding.stored.takeIf { audio && selected.mode.transcodes },
                        comicFormat="pdf".takeIf { choice.ebookFormat==EbookFormat.PDF },
                        ebookFormat=choice.ebookFormat?.id,audioSourceVariant=choice.audioVariant)) added++
                    else skipped++
                } catch(e: CancellationException) { throw e }
                catch(e: CatalogFailure) {
                    failures.add(book.title to e.code)
                    if(e.code in setOf("auth","rate","network")) {
                        skipped+=items.size-added-skipped-failures.size
                        break
                    }
                } catch(_: Exception) { failures.add(book.title to "invalid") }
            }
            return SeriesBatchResult(added,skipped,failures)
        } finally {
            if(added>0) DownloadForegroundService.requestStart(context,queue)
            batchBusy=false
        }
    }
    suspend fun enqueueNativeCatalogBatch(source: BookProvider,items: List<BookReference>,profile: AudioSelection,
        quality: AudioQuality,comic: ComicFormat): SeriesBatchResult {
        if(batchBusy || enqueueBusy!=null) return SeriesBatchResult(0,items.size,emptyList())
        var added=0
        var skipped=0
        val failures=mutableListOf<Pair<String,String>>()
        batchBusy=true
        try {
            for(book in items) {
                try {
                    val audio=book.kind==BookKind.AUDIO
                    if(queue.enqueue(book,exportAuthorized=true,quality=quality,
                        mergeAudio=audio && profile.mode.merge,
                        audioContainer=profile.mode.container.takeIf { audio },
                        audioEncoding=profile.encoding.stored.takeIf { audio && profile.mode.transcodes },
                        comicFormat=comic.stored.takeIf { book.kind==BookKind.COMIC })) added++
                    else skipped++
                } catch(e: CancellationException) { throw e }
                catch(_: Exception) { failures.add(book.title to "invalid") }
            }
            return SeriesBatchResult(added,skipped,failures)
        } finally {
            if(added>0) DownloadForegroundService.requestStart(context,queue)
            batchBusy=false
        }
    }
    when(val route=catalogPage) {
        is CatalogDetailRoute.Person -> {
            val source=registry.get(route.catalog.person.providerId)
            if(source!=null) key(route) {
                PersonWorksPage(source,route.catalog,imageLoader,byBook.keys,settings,modifier,
                    onOpen={openCatalogBook(it)},onClose={closeCatalogDetails()},
                    onQuick={quickCatalogBook(it)},actionsEnabled=enqueueBusy==null && !batchBusy && pending==null,
                    onBatch={ items,format,variant,profile -> enqueueExactCatalogBatch(source,items,format,variant,profile) },
                    onNativeBatch={ items,profile,quality,comic -> enqueueNativeCatalogBatch(source,items,profile,quality,comic) })
            }
            return
        }
        is CatalogDetailRoute.Series -> {
            val source=registry.get(route.state.target.providerId)
            if(source!=null) key(route) {
                SeriesBrowsePage(source,route.state,imageLoader,byBook.keys,settings,modifier,
                    onOpenMember={openCatalogBook(it)},onClose={closeCatalogDetails()},
                    onQuick={quickCatalogBook(it)},actionsEnabled=enqueueBusy==null && !batchBusy && pending==null,
                    onBatch={ items,format,variant,profile -> enqueueExactCatalogBatch(source,items,format,variant,profile) },
                    onNativeBatch={ items,profile,quality,comic -> enqueueNativeCatalogBatch(source,items,profile,quality,comic) }
                    )
            }
            return
        }
        else -> Unit
    }
    if(libraryContent!=null) {
        libraryContent(CatalogListActions(::quickCatalogBook,enqueueBusy==null && !batchBusy && pending==null,
            enqueueBusy,enqueueMessages,::alternateCatalogBook))
        return
    }
    val editionCounts=remember(books) { books.groupingBy { listOf(it.providerId,it.kind,it.title,it.authors,it.publisher,it.translators,it.narrators) }.eachCount() }
    val paginationTaps = unified?.let { remember(it) { PaginationTaps() } }
    val searchItems: LazyListScope.() -> Unit = {
        item(key="search-header",contentType="header") {
            if (unified != null) {
                UnifiedSearchHeader(unified,registry,sources,selectedIds,query,onQueryChange,
                    searchScope,onSelectSources,sourceOpenError,
                    onReset={ sourceOpenError=false; scroll.requestScrollToItem(0); focus.clearFocus() },
                    onPage={ queue.rememberCovers(it) })
            } else Column(verticalArrangement=Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.search),style=MaterialTheme.typography.headlineSmall)
                if (sources.size > 1) {
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick={expanded=true},modifier=Modifier.fillMaxWidth().testTag("search-source")) {
                            Text(stringResource(R.string.search_source,provider.displayName(language)))
                        }
                        DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) {
                            sources.forEach { source ->
                                DropdownMenuItem(text={Text(source.displayName(language))},modifier=Modifier.testTag("search-source-"+source.id),onClick={
                                    expanded=false
                                    if(source.id!=provider.id) onSelectSource(source.id)
                                })
                            }
                        }
                    }
                } else Text(provider.displayName(language),style=MaterialTheme.typography.titleMedium)
                Text(stringResource(if(provider.publicSearch) R.string.search_public_note else R.string.search_provider_note))
                OutlinedTextField(value=query,onValueChange={onQueryChange(it.take(200))},
                    label={Text(stringResource(R.string.search_hint))},modifier=Modifier.fillMaxWidth().testTag("search-query"),
                    singleLine=true,enabled=!busy,
                    keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                    keyboardActions=KeyboardActions(onSearch={search(false)}),
                    trailingIcon={
                        if(query.isNotEmpty() || results.activeQuery.isNotEmpty()) IconButton(enabled=!busy,onClick={
                            if(searchState.results.status!=SearchStatus.LOADING) {
                                onQueryChange("")
                                searchState.results=SearchResults()
                                sourceOpenError=false
                                focus.clearFocus()
                                scroll.requestScrollToItem(0)
                            }
                        }) { Icon(Icons.Default.Clear,contentDescription=stringResource(R.string.search_clear)) }
                    })
                if(categories.size>1) {
                    CompactSettingMenu(
                        title=stringResource(R.string.search_category),
                        value=searchCategoryLabel(category,results,provider.id),
                        enabled=true,
                        modifier=Modifier.testTag("search-category")
                    ) { close ->
                        categories.forEach { option ->
                            DropdownMenuItem(
                                text={Text(searchCategoryLabel(option,results,provider.id))},
                                trailingIcon={if(option==category) Icon(Icons.Default.Check,contentDescription=null)},
                                modifier=Modifier.testTag("search-category-"+option.name),
                                onClick={
                                    close()
                                    if(searchState.category!=option) {
                                        searchState.category=option
                                        scroll.requestScrollToItem(0)
                                    }
                                })
                        }
                    }
                    if(results.activeQuery.isNotBlank() && (results.books.isNotEmpty() || results.status==SearchStatus.SUCCESS))
                        Text(stringResource(R.string.search_category_loaded,books.size,results.books.size),
                            style=MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { search(false) }, enabled = !busy && query.isNotBlank(), modifier=Modifier.testTag("search-submit")) {
                        Text(stringResource(R.string.search))
                    }
                    if (busy) OutlinedButton(onClick = { searchState.job?.cancel() }) { Text(stringResource(R.string.search_cancel_action)) }
                }
                if(results.activeQuery.isNotBlank()) {
                    Text(stringResource(R.string.search_results_for,results.activeQuery),style=MaterialTheme.typography.titleSmall)
                    SearchPaginationSummary(results)
                    if(changed) Text(stringResource(R.string.search_query_changed),style=MaterialTheme.typography.bodySmall)
                }
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if(results.status==SearchStatus.CANCELLED) Text(stringResource(R.string.search_cancelled),style=MaterialTheme.typography.bodySmall)
                if(sourceOpenError) Text(stringResource(R.string.search_failed),color=MaterialTheme.colorScheme.error)
                error?.let {
                    Text(stringResource(when(it) {
                        "network" -> R.string.search_network
                        "rate" -> R.string.search_rate
                        else -> R.string.search_failed
                    }), color = MaterialTheme.colorScheme.error)
                }
                if (!busy && results.noCategoryMatches(category)) {
                    Text(stringResource(R.string.search_category_no_matches))
                    if(cursor!=null) Text(stringResource(R.string.search_category_next_hint),
                        style=MaterialTheme.typography.bodySmall)
                } else if (results.isEmptySuccess && cursor==null) {
                    Text(stringResource(R.string.search_no_results))
                    Text(stringResource(R.string.search_empty_hint),style=MaterialTheme.typography.bodySmall)
                } else if (results.isEmptySuccess) {
                    Text(stringResource(R.string.search_category_no_matches))
                    Text(stringResource(R.string.search_category_next_hint),style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        items(books,key={"book-"+bookKey(it)},contentType={"book"}) { book ->
            val provider=providerFor(book) ?: return@items
            if(unified!=null) {
                CompactSearchBookCard(provider,book,imageLoader,language,
                    duplicateEdition=(editionCounts[listOf(book.providerId,book.kind,book.title,book.authors,book.publisher,book.translators,book.narrators)] ?: 0)>1,
                    queued=byBook[book.providerId to book.id]!=null,
                    adding=enqueueBusy==bookKey(book),message=enqueueMessages[bookKey(book)],
                    modifier=Modifier.testTag("book-details-"+bookKey(book)),
                    quickEnabled=enqueueBusy==null && !batchBusy && pending==null,
                    onQuickAction={
                        if(byBook[book.providerId to book.id]!=null) onOpenDownloads()
                        else if(enqueueBusy==null && !batchBusy && pending==null) prepareDownload(book)
                    },
                    onOpen={openCatalogBook(book)})
            } else Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val cover = remember(provider, book.coverUrl) { book.coverUrl?.let(provider::publicCoverUrl) }
                    if (cover != null) AsyncImage(model = cover, imageLoader = imageLoader,
                        contentDescription = null, modifier = Modifier.width(64.dp).height(90.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(book.title, style = MaterialTheme.typography.titleMedium)
                        if (unified != null) Text(stringResource(R.string.search_source,provider.displayName(language)),
                            style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
                        if (book.authors.isNotEmpty()) Text(book.authors.joinToString(", "))
                        Text(stringResource(when(book.kind) {
                            "TextBook" -> R.string.kind_text
                            "AudioBook" -> R.string.kind_audio
                            "ComicBook" -> if (book.providerId == "litres") R.string.kind_comic_pdf else R.string.kind_comic
                            "TextSerial" -> R.string.kind_serial
                            "Series" -> R.string.kind_series
                            BookKind.PERSON -> R.string.search_kind_person
                            BookKind.AUTHOR -> R.string.search_kind_author
                            else -> R.string.kind_unknown
                        }))
                        BookEditionDetails(book)
                        if((editionCounts[listOf(book.providerId,book.kind,book.title,book.authors,book.publisher,book.translators,book.narrators)] ?: 0)>1)
                            Text(stringResource(R.string.edition_identifier,provider.displayBookId(book)),style=MaterialTheme.typography.bodySmall)
                        book.itemCount?.let { Text(stringResource(if(book.kind=="TextSerial") R.string.serial_count else R.string.series_count,it),style=MaterialTheme.typography.bodySmall) }
                        if (book.kind=="TextSerial" && provider.supportsSerial) {
                            Button(enabled=!batchBusy,onClick={openSerial(book)}) { Text(stringResource(R.string.serial_open)) }
                        }
                        if (book.kind == "Series" && provider.supportsSeries) {
                            Button(enabled=!batchBusy,onClick={openSeries(book)},modifier=Modifier.testTag("search-series-"+book.id)) { Text(stringResource(R.string.series_open)) }
                            seriesResults[bookKey(book)]?.let { result ->
                                Text(stringResource(R.string.series_batch_summary,result.first,result.second,result.third),
                                    style=MaterialTheme.typography.bodySmall,
                                    color=if(result.third>0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                                if(result.first>0 || result.second>0) TextButton(onClick=onOpenDownloads) {
                                    Text(stringResource(R.string.queue_open))
                                }
                            }
                        }
                        if (provider.offersDownload(book)) {
                            val queued = byBook[book.providerId to book.id]
                            val adding = enqueueBusy == bookKey(book)
                            val message = enqueueMessages[bookKey(book)]
                            if (queued != null) {
                                DownloadJobSummary(queued, compact = true)
                                if (engineError && queued.state == QueueStates.QUEUED) Text(stringResource(R.string.download_service_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                OutlinedButton(onClick = onOpenDownloads, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.queue_open))
                                }
                                if(DownloadVariant.canChooseAnother(provider,book)) Button(
                                    enabled=enqueueBusy==null && !batchBusy,onClick={prepareDownload(book)}) {
                                    Text(stringResource(R.string.download_other_format))
                                }
                                message?.let { Text(stringResource(it),style=MaterialTheme.typography.bodySmall) }
                            } else if (adding) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text(stringResource(R.string.queue_adding), style = MaterialTheme.typography.bodySmall)
                            } else {
                                Button(enabled = enqueueBusy == null && !batchBusy, onClick = {
                                    selectedQuality = AudioQuality.MAX
                                    selectedComicFormat = ComicFormat.CBZ
                                    selectedProfile = AudioProfiles.resolveDefault(settings.defaultAudioProfile,settings.audioProfiles,BuildConfig.MP3_NATIVE)
                                    pending = book
                                }) {
                                    Text(stringResource(bookDownloadActionLabel(book.kind)))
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
                        provider.publicSourceUrl(book)?.let { url ->
                            TextButton(onClick = {
                                try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                catch (_: Exception) { sourceOpenError=true }
                            }) { Text(stringResource(R.string.open_source)) }
                        }
                    }
                }
            }
        }
        if (unified != null) {
            item(key="search-unified-more",contentType="footer") {
                UnifiedSearchFooter(unified,registry,selectedIds,query,searchScope,
                    onPage={ queue.rememberCovers(it) }, onLoadMoreClick={ paginationTaps?.onLoadMoreClick() })
            }
        } else if(cursor!=null || (results.totalItems!=null && results.books.isNotEmpty()))
            item(key="search-more",contentType="footer") {
                Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    SearchPaginationSummary(results)
                    if(cursor!=null) OutlinedButton(enabled=!busy && !changed,onClick={search(true)},
                        modifier=Modifier.testTag("search-next-page")) {
                        Text(stringResource(R.string.search_more))
                    }
                }
            }
    }
    Column(Modifier.fillMaxSize().then(paginationTaps?.modifier ?: Modifier)) {
        if (unified != null) UnifiedSearchPendingPage(unified, registry)
        LazyColumn(
            modifier = Modifier.weight(1f).then(modifier),
            state = scroll,
            contentPadding = PaddingValues(if (unified != null) 12.dp else 20.dp),
            verticalArrangement = Arrangement.spacedBy(if (unified != null) 6.dp else 16.dp),
            content = searchItems
        )
    }
}

@Composable
private fun SearchPaginationSummary(results: SearchResults) {
    val total = results.totalItems ?: return
    if (results.loadedPages == 0) return
    Column(Modifier.testTag("search-pagination-summary"),
        verticalArrangement=Arrangement.spacedBy(2.dp)) {
        Text(stringResource(R.string.search_total_loaded,results.books.size,total),
            style=MaterialTheme.typography.bodySmall)
        val pages = results.totalPages
        Text(if(pages != null) stringResource(R.string.search_total_pages,results.loadedPages,pages)
            else stringResource(R.string.search_pages_loaded,results.loadedPages),
            style=MaterialTheme.typography.bodySmall)
        if(results.cursor==null && results.maxLoadedResults?.let { results.books.size>=it }==true && results.books.size<total)
            Text(stringResource(R.string.search_loaded_limit),style=MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun BookEditionDetails(book: BookReference) {
    book.publisher?.let { Text(stringResource(R.string.edition_publisher,it),style=MaterialTheme.typography.bodySmall) }
    if(book.translators.isNotEmpty()) Text(stringResource(R.string.edition_translator,book.translators.joinToString(", ")),style=MaterialTheme.typography.bodySmall)
    if(book.narrators.isNotEmpty()) Text(stringResource(R.string.edition_narrator,book.narrators.joinToString(", ")),style=MaterialTheme.typography.bodySmall)
}

@Composable
private fun searchCategoryLabel(category: SearchCategory, results: SearchResults, providerId: String): String {
    val label=stringResource(when(category) {
        SearchCategory.ALL -> R.string.search_category_all
        SearchCategory.TEXT_ALL -> R.string.search_category_text_all
        SearchCategory.TEXT -> R.string.search_category_text
        SearchCategory.SERIAL -> R.string.search_category_serial
        SearchCategory.AUDIO -> R.string.search_category_audio
        SearchCategory.COMIC -> if (providerId == "litres") R.string.search_category_comic_pdf else R.string.search_category_comic
        SearchCategory.SERIES -> R.string.search_category_series
    })
    return if(results.books.isNotEmpty() || results.status==SearchStatus.SUCCESS)
        stringResource(R.string.search_category_count,label,results.count(category)) else label
}
