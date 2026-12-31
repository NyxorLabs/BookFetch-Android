package ru.nyxor.bookfetch

import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.EbookFormat
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.ProviderRegistry

// Provider-specific adapters implement this; the queue never receives credentials or URLs.
fun interface DownloadHandler {
    suspend fun run(job: DownloadJobEntity, progress: suspend (EpubProgress) -> Unit): SavedEpub
}

internal object QueueStates {
    const val QUEUED = "QUEUED"
    const val RUNNING = "RUNNING"
    const val CANCELLING = "CANCELLING"
    const val PAUSING = "PAUSING"
    const val PAUSED = "PAUSED"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
    const val CANCELED = "CANCELED"
    const val INTERRUPTED = "INTERRUPTED"

    fun canRetry(state: String) = state in setOf(FAILED, CANCELED, INTERRUPTED)
    fun canRetry(job: DownloadJobEntity) = job.errorCode != "publication_uncertain" && canRetry(job.state)
    fun canResume(state: String) = state == PAUSED || state == INTERRUPTED
    fun usesEpisodeCache(job: DownloadJobEntity) = job.isSerial
    fun usesChapterCache(job: DownloadJobEntity) = job.isAudio || usesEpisodeCache(job)
    fun retainsChapterCache(job: DownloadJobEntity, error: String?) =
        if (usesEpisodeCache(job)) error in setOf("network","rate","folder","storage_full","serial_cache","epub_prepare","serial_merge")
        else job.isAudio && retainsAudioCache(error)
    fun retainsAudioCache(error: String?) = error in setOf("network", "rate", "folder", "storage_full", "audio_cache", "audio_invalid", "audio_metadata", "audio_transcode", "audio_transcode_limit")
    /** Single-file transfers use the same private validator-bound cache.
     * Yandex's original EPUB/CBZ (and CBZ-to-PDF) route predates explicit
     * ebookFormat; a null format is intentional for those jobs. */
    fun usesEbookCache(job: DownloadJobEntity): Boolean = when (job.bookKind) {
        BookKind.TEXT -> job.ebookFormat?.let { EbookFormat.fromId(it) }?.let { it != EbookFormat.PDF } == true ||
            (job.providerId == "yandex" && job.ebookFormat == null)
        BookKind.COMIC -> (job.comicFormat == "pdf" && job.ebookFormat == "pdf") ||
            (job.providerId == "yandex" && job.ebookFormat == null && job.comicFormat in setOf(null,"cbz","pdf"))
        else -> false
    }
    fun retainsEbookCache(job: DownloadJobEntity, error: String?) =
        usesEbookCache(job) && error in setOf("network","rate","storage_full")
    fun canResume(job: DownloadJobEntity) = job.errorCode != "publication_uncertain" && (canResume(job.state) ||
        (job.state == FAILED && (retainsChapterCache(job,job.errorCode) ||
            retainsEbookCache(job,job.errorCode)) && job.bytesDownloaded > 0))
    fun canRemove(state: String) = canRetry(state) || state == COMPLETED || state == PAUSED
    fun canPause(job: DownloadJobEntity) = job.state == QUEUED ||
        (job.state == RUNNING && (job.stage in setOf("metadata", "transfer_network_retry", "metadata_network_retry", "comic_resource", "comic_archive_metadata", "comic_archive_connect", "audio_cache_check", "audio_connect", "audio_network_retry", "download", "audio_verify") ||
            (job.stage == "audio_transcode" && job.isAudio &&
                AudioSaveMode.fromStored(job.mergeAudio,job.audioContainer) == AudioSaveMode.MP3_CHAPTERS)))
    fun canDeleteFile(job: DownloadJobEntity) = job.state == COMPLETED && !job.outputUri.isNullOrBlank()
    fun canCancel(job: DownloadJobEntity) = job.state in setOf(QUEUED, PAUSED) ||
        (job.state == RUNNING && job.stage != "save")

    fun reset(job: DownloadJobEntity) = job.copy(state = QUEUED, stage = null,
        errorCode = null, bytesDownloaded = 0, totalBytes = null, outputUri = null,
        chaptersDone = null, chaptersTotal = null, chapterBytes = null, chapterTotalBytes = null, currentChapter = null,
            transcodeChapterPermille = null, transcodeStartedAtMs = null, transcodeAudioMs = null, transcodeReusedChapters = null)
}

class DownloadQueue(private val dao: DownloadDao, private val handlers: Map<String, DownloadHandler>,
    private val deleteOutput: suspend (String, Long) -> Unit,
    private val clearPartial: suspend (String) -> Unit,
    private val readPartial: suspend (String) -> Pair<Long, Long?>,
    private val parallelism: Flow<Int> = flowOf(1),
    private val readAudioCache: suspend (String) -> AudioCacheProgress? = { null },
    private val readSerialCache: suspend (String) -> AudioCacheProgress? = { null },
    private val publicationJournal: PublicationJournal? = null,
    private val providers: ProviderRegistry = ProviderRegistry(),
    private val onFailure: (DownloadJobEntity)->Unit = {},
    private val onFailureCleared: (String)->Unit = {},
    private val captureExportSnapshot: suspend (BookReference)->String? = { null }) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    // One lock for recovery, state changes and final removal.
    // initialized and active are accessed only while this mutex is held.
    private var initialized = false

    private suspend fun ensureInitialized() = mutex.withLock { ensureInitializedLocked() }

    private suspend fun ensureInitializedLocked() {
        if (initialized) return
        // Retry a transient database failure once, without caching a failed
        // Deferred. Further calls can retry after a persistent failure clears.
        repeat(2) { attempt ->
            try {
                initializeQueue()
                initialized = true
                _engineError.value = false
                return
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                _engineError.value = true
                if (attempt == 1) throw e
                delay(100)
            }
        }
    }

    private suspend fun initializeQueue() {
        // Inspect the durable save intent before recoverInterrupted clears stage.
        for (row in dao.observeAll().first()) {
            // Removal reserves its row before external I/O outside the mutex.
            if (row.id in _removing.value) continue
            recoverPublication(row, interrupted = row.state in setOf(QueueStates.RUNNING, QueueStates.PAUSING, QueueStates.CANCELLING))
        }
        dao.recoverInterrupted()
        // Repair the display after process death using actual cache inventory.
        for (row in dao.observeAll().first()) {
            if (row.id in _removing.value) continue
            // A missing source is not a failed transfer. Preserve its cached bytes,
            // options and history until the source is installed again.
            if (!hasHandler(row.providerId)) {
                if (row.state == QueueStates.QUEUED)
                    dao.upsert(row.copy(state = QueueStates.PAUSED, stage = null))
                continue
            }
            if (row.errorCode == "publication_uncertain") continue
            if (!QueueStates.usesChapterCache(row)) {
                // A crash or Android cache eviction can make the persisted byte
                // count stale. Reconcile only resumable single-file jobs with
                // their actual validator-bound private partial; never touch a
                // completed output or an authorization/protection failure.
                val resumableState = row.state in setOf(QueueStates.PAUSED, QueueStates.INTERRUPTED, QueueStates.QUEUED) ||
                    (row.state == QueueStates.FAILED && QueueStates.retainsEbookCache(row,row.errorCode))
                if (QueueStates.usesEbookCache(row) && resumableState) {
                    val refreshed = retained(row,row.state,row.errorCode).copy(stage = row.stage)
                    if (refreshed != row) dao.upsert(refreshed)
                }
                continue
            }
            if (row.state == QueueStates.CANCELED || row.state == QueueStates.COMPLETED ||
                (row.state == QueueStates.FAILED && !QueueStates.retainsChapterCache(row,row.errorCode))) {
                clearPartial(row.id)
            } else if (row.state in setOf(QueueStates.PAUSED, QueueStates.INTERRUPTED, QueueStates.QUEUED, QueueStates.FAILED)) {
                dao.upsert(retained(row, row.state, row.errorCode))
            }
        }
    }
    private data class Active(val id: String, val transfer: Deferred<SavedEpub>)
    private val active = linkedMapOf<String, Active>()
    private val _engineError = MutableStateFlow(false)
    val engineError = _engineError.asStateFlow()
    val jobs = dao.observeAll()
    fun hasHandler(providerId: String): Boolean = providerId in handlers
    private val _removing = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val removing = _removing.asStateFlow()
    private val _removalErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val removalErrors = _removalErrors.asStateFlow()

    // Both transfer hosts use this. Serial ownership prevents
    // overlapping workers even if Android recreates a stopping service.
    private val runner = Mutex()

    init {
        scope.launch {
            try { ensureInitialized() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { _engineError.value = true }
        }
    }

    fun reportStartFailure() { _engineError.value = true }

    suspend fun runUntilIdle(requeueOnCancellation: () -> Boolean = { false }) = runner.withLock {
        var interruptedByHost = false
        try {
            ensureInitialized()
            _engineError.value = false
            drain()
        } catch (e: CancellationException) {
            interruptedByHost = true
            throw e
        } catch (_: Exception) {
            _engineError.value = true
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                mutex.withLock {
                    val interrupted = active.values.toList()
                    active.clear()
                    for (running in interrupted) {
                        try {
                            val row = dao.find(running.id) ?: continue
                            if (row.state !in setOf(QueueStates.RUNNING, QueueStates.CANCELLING, QueueStates.PAUSING)) continue
                            if (recoverPublication(row, interrupted = true, announceFailure = true)) continue
                            val state = when (row.state) {
                                QueueStates.PAUSING -> QueueStates.PAUSED
                                QueueStates.CANCELLING -> QueueStates.CANCELED
                                else -> interruptedTransferState(row, interruptedByHost && requeueOnCancellation())
                            }
                            if (state == QueueStates.CANCELED) clearPartial(row.id)
                            dao.upsert(retained(row, state))
                        } catch (_: Exception) {
                            _engineError.value = true
                            // No active transfers remain after this host exits.
                            // Recover retained receipts on the next entry.
                            initialized = false
                        }
                    }
                }
            }
        }
    }

    /** Commit Room first; the receipt survives any process death before that
     * transaction. Cleanup is never a prerequisite for recording success. */
    private suspend fun complete(row: DownloadJobEntity, output: SavedEpub) {
        dao.upsert(row.copy(state = QueueStates.COMPLETED, stage = null,
            bytesDownloaded = output.bytes, totalBytes = output.bytes,
            outputUri = output.uri, errorCode = output.warning, chapterBytes = null,
            chapterTotalBytes = null, currentChapter = null, transcodeChapterPermille = null,
            transcodeStartedAtMs = null, transcodeAudioMs = null, transcodeReusedChapters = null))
        runCatching { onFailureCleared(row.id) }
        publicationJournal?.clear(row.id)
        clearPartial(row.id)
    }

    // Persist history first; notification failures must never abort the queue.
    private suspend fun persistTerminal(row: DownloadJobEntity, announceFailure: Boolean=true) {
        dao.upsert(row)
        if(announceFailure && row.state==QueueStates.FAILED)
            runCatching { onFailure(row) }
    }

    private suspend fun uncertain(row: DownloadJobEntity, announceFailure: Boolean) {
        persistTerminal(row.copy(state = QueueStates.FAILED, stage = "save",
            errorCode = "publication_uncertain", outputUri = null,
            chapterBytes = null, chapterTotalBytes = null, currentChapter = null,
            transcodeChapterPermille = null, transcodeStartedAtMs = null,
            transcodeAudioMs = null, transcodeReusedChapters = null), announceFailure && row.state!=QueueStates.FAILED)
    }

    private suspend fun recoverPublication(row: DownloadJobEntity, interrupted: Boolean, announceFailure: Boolean=false): Boolean {
        val journal = publicationJournal ?: return false
        if (row.state == QueueStates.COMPLETED) {
            // A prior Room commit already won. Never recreate a deleted output.
            journal.clear(row.id)
            return false
        }
        return when (val receipt = journal.read(row.id)) {
            is PublicationJournal.State.Published -> { complete(row,receipt.output); true }
            PublicationJournal.State.Uncertain -> { uncertain(row,announceFailure); true }
            PublicationJournal.State.None -> {
                if (row.errorCode == "publication_uncertain" || (interrupted && row.stage == "save")) {
                    uncertain(row,announceFailure)
                    true
                } else false
            }
        }
    }

    private suspend fun retained(row: DownloadJobEntity, state: String, error: String? = null): DownloadJobEntity {
        val base = row.copy(state = state, stage = null, errorCode = error,
            chapterBytes = null, chapterTotalBytes = null, currentChapter = null,
            transcodeChapterPermille = null, transcodeStartedAtMs = null, transcodeAudioMs = null, transcodeReusedChapters = null)
        if (QueueStates.usesChapterCache(row)) {
            val snapshot = if (QueueStates.usesEpisodeCache(row)) readSerialCache(row.id) else readAudioCache(row.id)
            return base.copy(bytesDownloaded = snapshot?.bytes ?: 0L, totalBytes = null,
                chaptersDone = snapshot?.chaptersDone, chaptersTotal = snapshot?.chaptersTotal)
        }
        val (bytes, total) = readPartial(row.id)
        return base.copy(bytesDownloaded = bytes, totalBytes = total,
            chaptersDone = null, chaptersTotal = null)
    }

    // True means a new job was inserted. An existing job is not silently restarted.
    suspend fun enqueue(book: BookReference, exportAuthorized: Boolean, quality: AudioQuality = AudioQuality.MAX, audioOutput: AudioSelection? = null, comicFormat: String? = null, ebookFormat: String? = null, audioSourceVariant: String? = null): Boolean {
        require(exportAuthorized)
        require(audioOutput == null || book.kind == BookKind.AUDIO)
        val output = if (book.kind == BookKind.AUDIO) (audioOutput ?: AudioSelection()).forJob() else null
        val aacMode = output?.mp3ToAacBookMode
        val source = audioSourceVariant ?: quality.stored.takeIf { book.providerId == "yandex" }
        val fields = output?.let { requireNotNull(it.jobFields(book.providerId, source)) }
        val aac = aacMode != null || output?.m4aChapterBitrate != null
        val mergeAudio = fields?.merge == true
        val audioContainer = fields?.container
        val audioEncoding = fields?.encoding
        val provider = providers.get(book.providerId)
        require(output?.splitNero != true || (provider?.supportsNeroChapterExport == true && audioSourceVariant == null))
        require(audioSourceVariant == null || (book.kind == BookKind.AUDIO && provider?.acceptsAudioSourceVariant(audioSourceVariant) == true))
        require(book.kind != BookKind.AUDIO || provider?.supportsAudioSourceVariants != true || audioSourceVariant != null)
        require(audioSourceVariant !in setOf("standard_quality_mp3","standard_quality_mp3_64kbps") ||
            aac || AudioProfiles.mp3SourceSelection(requireNotNull(output),
                BuildConfig.MP3_NATIVE) != null)
        require(audioSourceVariant != "zip_with_mp3" || aacMode == AudioSaveMode.M4B ||
            (!mergeAudio && audioContainer == null && audioEncoding == null))
        if (audioSourceVariant == "mobile_version_mp4") {
            require(AudioProfiles.singleM4bSelection(requireNotNull(output), BuildConfig.MP3_NATIVE) == output)
        }
        val needsEbookFormat = book.kind == BookKind.TEXT && provider?.supportsEbookFormats == true
        val originalComic = book.kind == BookKind.COMIC && provider?.supportsOriginalComicFormats == true
        require(when {
            originalComic -> comicFormat == "pdf" && ebookFormat == "pdf"
            needsEbookFormat -> ebookFormat != null && EbookFormat.fromId(ebookFormat)?.let { it != EbookFormat.PDF } == true
            else -> ebookFormat == null
        })
        require(comicFormat == null || (book.kind=="ComicBook" && comicFormat in setOf("cbz","pdf")))
        require(aac || output == null || output.available(BuildConfig.MP3_NATIVE))
        require(book.providerId in handlers && BookKind.downloadable(book.kind) && book.id.isNotBlank())
        require(providers.get(book.providerId)?.acceptsDownloadReference(book) != false)
        val inserted = mutex.withLock {
            ensureInitializedLocked()
            val candidate=DownloadJobEntity(id = UUID.randomUUID().toString(),
                providerId = book.providerId, bookId = book.id, title = book.title, bookKind = book.kind,
                state = QueueStates.QUEUED, createdAt = System.currentTimeMillis(), exportAuthorized = exportAuthorized,
                coverUrl = providers.coverUrl(book.providerId, book.coverUrl),
                audioQuality = if (book.kind == "AudioBook") audioSourceVariant ?: quality.stored else null,
                mergeAudio = book.kind == "AudioBook" && mergeAudio,
                audioContainer = audioContainer, audioEncoding = audioEncoding, audioSnapshot = output?.toJson()?.toString(),
                comicFormat = comicFormat, ebookFormat = ebookFormat)
            val variant=DownloadVariant.of(candidate)
            // Serialized with other queue writes. Existing IDs, outputs and cache ownership stay intact.
            if(dao.observeAll().first().any { row -> row.providerId==book.providerId &&
                row.bookId==book.id && DownloadVariant.of(row)==variant }) return@withLock false
            // Capture only when inserting a new edition/variant; duplicate requests
            // and retries never replace the original storage snapshot.
            dao.upsert(candidate.copy(exportSnapshot=captureExportSnapshot(book)))
            true
        }
        return inserted
    }

    // Backfill older records from exact IDs in results already retrieved by the user.
    suspend fun rememberCovers(books: List<BookReference>) {
        mutex.withLock {
            ensureInitializedLocked()
            val missing=dao.observeAll().first().filter { it.coverUrl==null }
                .groupBy { it.providerId to it.bookId }
            for (book in books.distinctBy { it.providerId to it.id }) {
                val url = providers.coverUrl(book.providerId, book.coverUrl) ?: continue
                for(row in missing[book.providerId to book.id].orEmpty()) dao.upsert(row.copy(coverUrl=url))
            }
        }
    }

    suspend fun retry(id: String, exportAuthorized: Boolean) {
        require(exportAuthorized)
        mutex.withLock {
            ensureInitializedLocked()
            val row = dao.find(id) ?: return@withLock
            if (id in _removing.value || !hasHandler(row.providerId) || !QueueStates.canRetry(row)) return@withLock
            clearPartial(row.id)
            dao.upsert(QueueStates.reset(row).copy(exportAuthorized = exportAuthorized))
            runCatching { onFailureCleared(row.id) }
        }
    }

    /** A completed job can be retried only after explicit confirmation and a
     * fresh absence check. Never delete remaining published files. */
    internal suspend fun retryMissing(id: String,expectedOutput: String?,exportAuthorized: Boolean,
        check: suspend (DownloadJobEntity)->SavedOutputPresence): Boolean {
        require(exportAuthorized)
        return mutex.withLock {
            ensureInitializedLocked()
            val row=dao.find(id) ?: return@withLock false
            if(id in _removing.value || !hasHandler(row.providerId) ||
                row.state!=QueueStates.COMPLETED || row.outputUri.isNullOrBlank() ||
                row.outputUri!=expectedOutput || !check(row).allowsRedownload) return@withLock false
            clearPartial(row.id)
            dao.upsert(QueueStates.reset(row).copy(exportAuthorized=exportAuthorized))
            true
        }
    }

    suspend fun pause(id: String) {
        mutex.withLock {
            ensureInitializedLocked()
            val row = dao.find(id) ?: return@withLock
            if (id in _removing.value || !QueueStates.canPause(row)) return@withLock
            if (row.state == QueueStates.QUEUED) {
                dao.upsert(retained(row, QueueStates.PAUSED))
            } else {
                val running = active[id] ?: return@withLock
                dao.upsert(row.copy(state = QueueStates.PAUSING))
                running.transfer.cancel()
            }
        }
    }

    suspend fun resume(id: String) {
        mutex.withLock {
            ensureInitializedLocked()
            val row = dao.find(id) ?: return@withLock
            if (id in _removing.value || !hasHandler(row.providerId) || !QueueStates.canResume(row) || !row.exportAuthorized) return@withLock
            dao.upsert(retained(row, QueueStates.QUEUED))
            runCatching { onFailureCleared(row.id) }
        }
    }

    suspend fun cancel(id: String) {
        mutex.withLock {
            ensureInitializedLocked()
            val row = dao.find(id) ?: return@withLock
            if (id in _removing.value || !QueueStates.canCancel(row)) return@withLock
            if (row.state in setOf(QueueStates.QUEUED, QueueStates.PAUSED)) {
                clearPartial(id)
                dao.upsert(row.copy(state = QueueStates.CANCELED, stage = null, bytesDownloaded = 0, totalBytes = null, chaptersDone = null, chaptersTotal = null,
                    chapterBytes = null, chapterTotalBytes = null, currentChapter = null,
            transcodeChapterPermille = null, transcodeStartedAtMs = null, transcodeAudioMs = null, transcodeReusedChapters = null))
            } else {
                val running = active[id] ?: return@withLock
                dao.upsert(row.copy(state = QueueStates.CANCELLING))
                running.transfer.cancel()
            }
        }
    }

    /** UI deletion is owned by the application queue, not the current screen. */
    fun requestRemove(id: String, deleteFile: Boolean) {
        scope.launch {
            try { remove(id, deleteFile) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* remove publishes the per-job error */ }
        }
    }

    suspend fun remove(id: String, deleteFile: Boolean = false) {
        withContext(NonCancellable + Dispatchers.IO) {
            val row = mutex.withLock {
                ensureInitializedLocked()
                val current = dao.find(id) ?: return@withLock null
                if (id in _removing.value || !QueueStates.canRemove(current.state)) return@withLock null
                _removalErrors.update { it - id }
                _removing.update { it + (id to deleteFile) }
                current
            } ?: return@withContext
            try {
                // Reserve this job while doing slow storage work outside the
                // queue mutex. Other jobs can report progress and be controlled.
                if (deleteFile) {
                    if (!QueueStates.canDeleteFile(row)) throw EpubFailure("delete_file")
                    deleteOutput(requireNotNull(row.outputUri), row.bytesDownloaded)
                }
                clearPartial(row.id)
                mutex.withLock { dao.delete(row); runCatching { onFailureCleared(row.id) }; publicationJournal?.clear(row.id) }
            } catch (e: Exception) {
                _removalErrors.update { it + (id to if (e is EpubFailure && e.code == "delete_file") "delete_file" else "queue") }
                throw e
            } finally {
                mutex.withLock { _removing.update { it - id } }
            }
        }
    }

    private suspend fun drain() = supervisorScope {
        val wake = Channel<Unit>(Channel.CONFLATED)
        val limit = MutableStateFlow(normalizeParallelism(parallelism.first()))
        val queuedWatcher = launch {
            jobs.map { rows -> rows.filter { it.state == QueueStates.QUEUED }.map { it.id } }
                .distinctUntilChanged().collect { wake.trySend(Unit) }
        }
        val watcher = launch {
            parallelism.collect {
                limit.value = normalizeParallelism(it)
                wake.trySend(Unit)
            }
        }
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val finished = mutex.withLock { active.values.filter { it.transfer.isCompleted } }
                for (item in finished) finish(item)
                // Claim jobs FIFO while capacity is available. Reducing the limit
                // never cancels work already running.
                val idle = mutex.withLock {
                    ensureInitializedLocked()
                    while (active.size < limit.value) {
                        val row = dao.nextQueued() ?: break
                        // Also guard a row inserted after initial recovery.
                        if (!hasHandler(row.providerId)) {
                            dao.upsert(row.copy(state = QueueStates.PAUSED, stage = null))
                            continue
                        }
                        val running = row.copy(state = QueueStates.RUNNING, stage = "metadata",
                            bytesDownloaded = row.bytesDownloaded, totalBytes = row.totalBytes,
                            errorCode = null, outputUri = null,
                            chapterBytes = null, chapterTotalBytes = null, currentChapter = null,
            transcodeChapterPermille = null, transcodeStartedAtMs = null, transcodeAudioMs = null, transcodeReusedChapters = null)
                        val transfer = async(start = CoroutineStart.LAZY) {
                            val handler = handlers[running.providerId] ?: throw EpubFailure("unavailable")
                            handler.run(running) { progress ->
                                currentCoroutineContext().ensureActive()
                                mutex.withLock {
                                    currentCoroutineContext().ensureActive()
                                    val latest = requireNotNull(dao.find(running.id))
                                    if (latest.state != QueueStates.RUNNING) throw CancellationException()
                                    dao.upsert(latest.copy(stage = progress.stage,
                                        bytesDownloaded = progress.bytes,
                                        totalBytes = if (progress.stage == "download") progress.total
                                            else progress.total ?: latest.totalBytes,
                                        coverUrl = latest.coverUrl ?: providers.coverUrl(latest.providerId, progress.coverUrl),
                                        chaptersDone = progress.chaptersDone ?: latest.chaptersDone,
                                        chaptersTotal = progress.chaptersTotal ?: latest.chaptersTotal,
                                        chapterBytes = progress.chapterBytes,
                                        chapterTotalBytes = progress.chapterTotalBytes, currentChapter = progress.currentChapter,
                                        transcodeChapterPermille = progress.transcodeChapterPermille,
                                        transcodeStartedAtMs = progress.transcodeStartedAtMs, transcodeAudioMs = progress.transcodeAudioMs,
                                        transcodeReusedChapters = progress.transcodeReusedChapters))
                                }
                            }
                        }
                        active[running.id] = Active(running.id, transfer)
                        transfer.invokeOnCompletion { wake.trySend(Unit) }
                        dao.upsert(running)
                        transfer.start()
                    }
                    active.isEmpty()
                }
                if (idle) break
                wake.receive()
            }
        } finally {
            watcher.cancel()
            queuedWatcher.cancel()
            // Includes lazy transfers whose database claim failed before start.
            withContext(NonCancellable) { mutex.withLock { active.values.forEach { it.transfer.cancel() } } }
            wake.close()
        }
    }

    private suspend fun finish(item: Active) {
        var saved: SavedEpub? = null
        var error: String? = null
        var cancelled = false
        try {
            saved = item.transfer.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            cancelled = true
        } catch (e: EpubFailure) {
            error = e.code
        } catch (_: Exception) {
            error = "invalid"
        }
        withContext(NonCancellable + Dispatchers.IO) {
            mutex.withLock {
                val row = requireNotNull(dao.find(item.id))
                if (recoverPublication(row, interrupted = cancelled, announceFailure = true)) {
                    active.remove(item.id)
                    return@withLock
                }
                val output = saved
                if (output != null) {
                    complete(row, output)
                    active.remove(item.id)
                    return@withLock
                }
                if (error == "publication_uncertain") {
                    uncertain(row,true)
                    active.remove(item.id)
                    return@withLock
                }
                val keepFailure = QueueStates.retainsChapterCache(row,error) || QueueStates.retainsEbookCache(row,error)
                if (row.state == QueueStates.CANCELLING ||
                    (row.state != QueueStates.PAUSING && !keepFailure)) clearPartial(row.id)
                persistTerminal(when {
                    row.state == QueueStates.PAUSING -> retained(row, QueueStates.PAUSED)
                    cancelled || row.state == QueueStates.CANCELLING ->
                        row.copy(state = QueueStates.CANCELED, stage = null, errorCode = null,
                            bytesDownloaded = 0, totalBytes = null, chaptersDone = null, chaptersTotal = null,
                            chapterBytes = null, chapterTotalBytes = null, currentChapter = null,
            transcodeChapterPermille = null, transcodeStartedAtMs = null, transcodeAudioMs = null, transcodeReusedChapters = null)
                    keepFailure -> retained(row, QueueStates.FAILED, error ?: "invalid").copy(stage = row.stage)
                    QueueStates.usesChapterCache(row) -> row.copy(state = QueueStates.FAILED, errorCode = error ?: "invalid",
                        bytesDownloaded = 0, totalBytes = null, chaptersDone = null, chaptersTotal = null,
                        chapterBytes = null, chapterTotalBytes = null, currentChapter = null,
            transcodeChapterPermille = null, transcodeStartedAtMs = null, transcodeAudioMs = null, transcodeReusedChapters = null)
                    else -> row.copy(state = QueueStates.FAILED, errorCode = error ?: "invalid")
                })
                active.remove(item.id)
            }
        }
    }
}

/** A system-stopped transfer may return to the queue, but never automatically
 * repeat a potentially partially published final save. */
internal fun interruptedTransferState(row: DownloadJobEntity, reschedule: Boolean): String =
    if (reschedule && row.stage in setOf("metadata", "transfer_network_retry", "metadata_network_retry", "comic_resource", "comic_archive_metadata", "comic_archive_connect", "audio_cache_check", "audio_connect",
            "audio_network_retry", "download", "audio_verify", "audio_cover", "audio_metadata", "audio_merge",
            "audio_merge_finalize", "audio_merge_verify", "audio_transcode", "comic_pdf", "comic_pdf_verify"))
        QueueStates.QUEUED else QueueStates.INTERRUPTED
