package ru.nyxor.bookfetch

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.flow.first
import ru.nyxor.bookfetch.provider.BookReference

class BookFetchApplication : Application() {
    val publicHttp by lazy { okhttp3.OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build() }
    val providers by lazy { ru.nyxor.bookfetch.provider.ProviderRegistry(
        listOf(ru.nyxor.bookfetch.provider.YandexCatalogProvider(publicHttp))) }
    val coverLoader by lazy { coil.ImageLoader.Builder(this).okHttpClient(publicHttp).build() }
    val yandexId by lazy { YandexIdAccount(this, publicHttp) }
    val yandexVault by lazy { YandexTokenVault(this) }
    val settings by lazy { SettingsRepository(this) }
    val downloadStorage by lazy { DownloadStorage(this, settings) }
    val epubDownloader by lazy { YandexEpubDownloader(this, yandexId, downloadStorage) }
    val downloadQueue by lazy {
        DownloadQueue(database.downloads(), mapOf("yandex" to DownloadHandler { job, progress ->
            val book = BookReference(job.providerId, job.bookId, job.title, kind = "TextBook")
            epubDownloader.download(book, settings.settings.first().folderUri, job.exportAuthorized, progress)
        }), deleteOutput = downloadStorage::deleteSavedOutput)
    }
    val database by lazy {
        Room.databaseBuilder(this, BookFetchDatabase::class.java, "bookfetch.db")
            .addMigrations(BookFetchDatabase.MIGRATION_1_2, BookFetchDatabase.MIGRATION_2_3).build()
    }
}
