package ru.nyxor.bookfetch

import android.app.Application
import androidx.room.Room

class BookFetchApplication : Application() {
    val yandexVault by lazy { YandexTokenVault(this) }
    val settings by lazy { SettingsRepository(this) }
    val database by lazy {
        Room.databaseBuilder(this, BookFetchDatabase::class.java, "bookfetch.db").build()
    }
}
