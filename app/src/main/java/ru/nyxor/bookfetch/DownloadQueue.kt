package ru.nyxor.bookfetch

import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.nyxor.bookfetch.provider.BookReference

// Provider-specific adapters implement this; the queue never receives credentials or URLs.
fun interface DownloadHandler {
    suspend fun run(job: DownloadJobEntity, progress: suspend (EpubProgress) -> Unit): SavedEpub
}

internal object QueueStates {
    const val QUEUED = "QUEUED"
    const val RUNNING = "RUNNING"
    const val CANCELLING = "CANCELLING"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
    const val CANCELED = "CANCELED"
    const val INTERRUPTED = "INTERRUPTED"

    fun canRetry(state: String) = state in setOf(FAILED, CANCELED, INTERRUPTED)
    fun canRemove(state: String) = canRetry(state) || state == COMPLETED
    fun canDeleteFile(job: DownloadJobEntity) = job.state == COMPLETED && !job.outputUri.isNullOrBlank()
    fun canCancel(job: DownloadJobEntity) = job.state == QUEUED ||
        (job.state == RUNNING && job.stage != "save")

    fun reset(job: DownloadJobEntity) = job.copy(state = QUEUED, stage = null,
        errorCode = null, bytesDownloaded = 0, totalBytes = null, outputUri = null)
}

class DownloadQueue(private val dao: DownloadDao, private val handlers: Map<String, DownloadHandler>,
    private val deleteOutput: suspend (String, Long) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val initialized = scope.async { dao.recoverInterrupted() }
    private data class Active(val id: String, val transfer: Deferred<SavedEpub>)
    private var active: Active? = null
    private val _engineError = MutableStateFlow(false)
    val engineError = _engineError.asStateFlow()
    val jobs = dao.observeAll()

    // Only the foreground service invokes this. Serial ownership prevents
    // overlapping workers even if Android recreates a stopping service.
    private val runner = Mutex()

    fun reportStartFailure() { _engineError.value = true }

    suspend fun runUntilIdle() = runner.withLock {
        try {
            initialized.await()
            _engineError.value = false
            drain()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _engineError.value = true
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                mutex.withLock {
                    val running = active
                    active = null
                    if (running != null) {
                        val row = dao.find(running.id)
                        if (row != null && row.state in setOf(QueueStates.RUNNING, QueueStates.CANCELLING)) {
                            dao.upsert(row.copy(state = QueueStates.INTERRUPTED, stage = null, errorCode = null))
                        }
                    }
                }
            }
        }
    }

    // True means a new job was inserted. An existing job is not silently restarted.
    suspend fun enqueue(book: BookReference, exportAuthorized: Boolean): Boolean {
        require(exportAuthorized)
        require(book.providerId in handlers && book.kind == "TextBook")
        initialized.await()
        val inserted = mutex.withLock {
            if (dao.findBook(book.providerId, book.id) != null) return@withLock false
            dao.upsert(DownloadJobEntity(id = UUID.randomUUID().toString(),
                providerId = book.providerId, bookId = book.id, title = book.title,
                state = QueueStates.QUEUED, createdAt = System.currentTimeMillis(), exportAuthorized = exportAuthorized))
            true
        }
        return inserted
    }

    suspend fun retry(id: String, exportAuthorized: Boolean) {
        require(exportAuthorized)
        initialized.await()
        mutex.withLock {
            val row = dao.find(id) ?: return@withLock
            if (!QueueStates.canRetry(row.state)) return@withLock
            dao.upsert(QueueStates.reset(row).copy(exportAuthorized = exportAuthorized))
        }
    }

    suspend fun cancel(id: String) {
        initialized.await()
        mutex.withLock {
            val row = dao.find(id) ?: return@withLock
            if (!QueueStates.canCancel(row)) return@withLock
            if (row.state == QueueStates.QUEUED) {
                dao.upsert(row.copy(state = QueueStates.CANCELED, stage = null))
            } else {
                val running = active?.takeIf { it.id == id } ?: return@withLock
                dao.upsert(row.copy(state = QueueStates.CANCELLING))
                running.transfer.cancel()
            }
        }
    }

    suspend fun remove(id: String, deleteFile: Boolean = false) {
        initialized.await()
        mutex.withLock {
            val row = dao.find(id) ?: return@withLock
            if (!QueueStates.canRemove(row.state)) return@withLock
            // Do not lose the saved URI if deleting the output fails. Once confirmed,
            // finish the operation even if the screen is left.
            withContext(NonCancellable + Dispatchers.IO) {
                if (deleteFile) {
                    if (!QueueStates.canDeleteFile(row)) throw EpubFailure("delete_file")
                    deleteOutput(requireNotNull(row.outputUri), row.bytesDownloaded)
                }
                dao.delete(row)
            }
        }
    }

    private suspend fun drain() = supervisorScope {
        while (true) {
            currentCoroutineContext().ensureActive()
            val item = mutex.withLock {
                val row = dao.nextQueued() ?: return@withLock null
                val running = row.copy(state = QueueStates.RUNNING, stage = "metadata",
                    bytesDownloaded = 0, totalBytes = null, errorCode = null, outputUri = null)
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
                                totalBytes = progress.total ?: latest.totalBytes))
                        }
                    }
                }
                Active(running.id, transfer).also {
                    active = it
                    dao.upsert(running)
                    transfer.start()
                }
            } ?: return@supervisorScope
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
            withContext(NonCancellable + Dispatchers.IO) { mutex.withLock {
                try {
                    val row = requireNotNull(dao.find(item.id))
                    val output = saved
                    dao.upsert(when {
                        output != null -> row.copy(state = QueueStates.COMPLETED, stage = null,
                            bytesDownloaded = output.bytes, totalBytes = output.bytes,
                            outputUri = output.uri, errorCode = null)
                        cancelled || row.state == QueueStates.CANCELLING ->
                            row.copy(state = QueueStates.CANCELED, stage = null, errorCode = null)
                        else -> row.copy(state = QueueStates.FAILED, errorCode = error ?: "invalid")
                    })
                } finally {
                    active = null
                }
            } }
        }
    }
}
