package ru.nyxor.bookfetch

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class BookFetchApplication : Application() {
    val publicHttp by lazy { okhttp3.OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build() }
    val coverLoader by lazy { coil.ImageLoader.Builder(this).okHttpClient(publicHttp).build() }
    val providers get() = modules.catalogs
    internal val accountUis get() = modules.accounts
    val settings by lazy { SettingsRepository(this) }
    private val publicationJournal by lazy { PublicationJournal(java.io.File(noBackupFilesDir,"publication-receipts")) }
    val downloadStorage by lazy { DownloadStorage(this, settings, publicationJournal) }
    private val partials by lazy { EpubPartialCache(java.io.File(cacheDir, "epub-partials")) }
    private val audioCache by lazy { AudioChapterCache(java.io.File(cacheDir, "audio-chapters")) }
    private val serialCache by lazy { SerialEpisodeCache(java.io.File(cacheDir,"serial-episodes")) }
    private val modules by lazy {
        compiledProviders(ProviderServices(this,publicHttp,coverLoader,downloadStorage,
            partials,audioCache,serialCache,BuildConfig.MP3_NATIVE))
    }
    val downloadQueue by lazy {
        val handlers = modules.transferIds.associateWith {
            DownloadHandler { job, progress ->
                val snapshot=job.exportSnapshot?.let {
                    try { ExportJobSnapshot.decode(it) }
                    catch(_: Exception) { throw EpubFailure("folder") }
                }
                val folder=if(snapshot==null) settings.settings.first().folderUri else snapshot.root
                downloadStorage.withExportSnapshot(job.id,snapshot) {
                    modules.download(job.toProviderDownloadRequest(),folder,progress)
                }
            }
        }
        DownloadQueue(database.downloads(), handlers, deleteOutput = downloadStorage::deleteSavedOutput,
            clearPartial = { id -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { clearDownloadCaches(id,partials,audioCache,serialCache) } },
            readPartial = { id -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val part = partials.load(id)
                if (part != null) part.bytes to part.total else { partials.clear(id); 0L to null }
            } }, parallelism = settings.settings.map { it.parallelDownloads },
            readAudioCache = { id -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { audioCache.snapshot(id) } },
            readSerialCache = { id -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { serialCache.snapshot(id) } },
            publicationJournal = publicationJournal, providers = providers,
            onFailure = { publishDownloadFailure(it) },
            onFailureCleared = { clearDownloadFailure(it) },
            captureExportSnapshot = { book ->
                val current=settings.settings.first()
                ExportJobSnapshot.capture(current.exports,current.folderUri,book).encode()
            })
    }
    val database by lazy {
        Room.databaseBuilder(this, BookFetchDatabase::class.java, "bookfetch.db")
            .addMigrations(BookFetchDatabase.MIGRATION_1_2, BookFetchDatabase.MIGRATION_2_3, BookFetchDatabase.MIGRATION_3_4, BookFetchDatabase.MIGRATION_4_5, BookFetchDatabase.MIGRATION_5_6, BookFetchDatabase.MIGRATION_6_7, BookFetchDatabase.MIGRATION_7_8, BookFetchDatabase.MIGRATION_8_9, BookFetchDatabase.MIGRATION_9_10, BookFetchDatabase.MIGRATION_10_11, BookFetchDatabase.MIGRATION_11_12, BookFetchDatabase.MIGRATION_12_13, BookFetchDatabase.MIGRATION_13_14, BookFetchDatabase.MIGRATION_14_15, BookFetchDatabase.MIGRATION_15_16).build()
    }
}

/** Production and isolated regression tests use the same per-job cleanup path. */
internal fun clearDownloadCaches(id: String,epub: EpubPartialCache,audio: AudioChapterCache,serial: SerialEpisodeCache) {
    epub.clear(id)
    audio.clear(id)
    serial.clear(id)
}
