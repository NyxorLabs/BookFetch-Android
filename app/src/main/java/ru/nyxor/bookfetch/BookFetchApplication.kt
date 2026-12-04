package ru.nyxor.bookfetch

import android.app.Application
import androidx.room.Room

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
    val epubDownloader by lazy { YandexEpubDownloader(this, yandexVault, settings) }
    val database by lazy {
        Room.databaseBuilder(this, BookFetchDatabase::class.java, "bookfetch.db").build()
    }
}
