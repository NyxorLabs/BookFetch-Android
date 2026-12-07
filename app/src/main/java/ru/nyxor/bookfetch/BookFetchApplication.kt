package ru.nyxor.bookfetch

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import ru.nyxor.bookfetch.provider.BookReference

class BookFetchApplication : Application() {
    val publicHttp by lazy { okhttp3.OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build() }
    val providers by lazy { ru.nyxor.bookfetch.provider.ProviderRegistry(
        listOf(ru.nyxor.bookfetch.provider.YandexCatalogProvider(publicHttp) { yandexId.bookToken() })) }
    val coverLoader by lazy { coil.ImageLoader.Builder(this).okHttpClient(publicHttp).build() }
    val yandexId by lazy { YandexIdAccount(this, publicHttp) }
    val yandexVault by lazy { YandexTokenVault(this) }
    internal val accountUis by lazy {
        ProviderAccountRegistry(providers, listOf(YandexAccountUi(yandexId, yandexVault, coverLoader)))
    }
    val settings by lazy { SettingsRepository(this) }
    private val publicationJournal by lazy { PublicationJournal(java.io.File(noBackupFilesDir,"publication-receipts")) }
    val downloadStorage by lazy { DownloadStorage(this, settings, publicationJournal) }
    private val partials by lazy { EpubPartialCache(java.io.File(cacheDir, "epub-partials")) }
    private val epubDownloader by lazy { YandexEpubDownloader(this, yandexId, downloadStorage, partials) }
    private val audioCache by lazy { AudioChapterCache(java.io.File(cacheDir, "audio-chapters")) }
    private val audioDownloader by lazy { YandexAudioDownloader(this, yandexId, downloadStorage, audioCache) }
    private val serialCache by lazy { SerialEpisodeCache(java.io.File(cacheDir,"serial-episodes")) }
    private val serialDownloader by lazy { YandexSerialDownloader(yandexId,downloadStorage,serialCache,publicHttp) }
    val downloadQueue by lazy {
        DownloadQueue(database.downloads(), mapOf("yandex" to DownloadHandler { job, progress ->
            val folder = settings.settings.first().folderUri
            if (job.isAudio) audioDownloader.download(job, folder, progress)
            else if (job.isSerial) serialDownloader.download(job,folder,progress)
            else {
                val book = BookReference(job.providerId, job.bookId, job.title, kind = job.bookKind)
                epubDownloader.download(job.id, book, folder, job.exportAuthorized, progress, job.comicFormat)
            }
        }), deleteOutput = downloadStorage::deleteSavedOutput,
            clearPartial = { id -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { clearDownloadCaches(id,partials,audioCache,serialCache) } },
            readPartial = { id -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val part = partials.load(id)
                if (part != null) part.bytes to part.total else { partials.clear(id); 0L to null }
            } }, parallelism = settings.settings.map { it.parallelDownloads },
            readAudioCache = { id -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { audioCache.snapshot(id) } },
            readSerialCache = { id -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { serialCache.snapshot(id) } },
            publicationJournal = publicationJournal, providers = providers)
    }
    val database by lazy {
        Room.databaseBuilder(this, BookFetchDatabase::class.java, "bookfetch.db")
            .addMigrations(BookFetchDatabase.MIGRATION_1_2, BookFetchDatabase.MIGRATION_2_3, BookFetchDatabase.MIGRATION_3_4, BookFetchDatabase.MIGRATION_4_5, BookFetchDatabase.MIGRATION_5_6, BookFetchDatabase.MIGRATION_6_7, BookFetchDatabase.MIGRATION_7_8, BookFetchDatabase.MIGRATION_8_9, BookFetchDatabase.MIGRATION_9_10, BookFetchDatabase.MIGRATION_10_11, BookFetchDatabase.MIGRATION_11_12, BookFetchDatabase.MIGRATION_12_13).build()
    }
}

/** Production and isolated regression tests use the same per-job cleanup path. */
internal fun clearDownloadCaches(id: String,epub: EpubPartialCache,audio: AudioChapterCache,serial: SerialEpisodeCache) {
    epub.clear(id)
    audio.clear(id)
    serial.clear(id)
}
