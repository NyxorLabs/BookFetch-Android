package ru.nyxor.bookfetch

import android.app.Application
import androidx.room.Room

class BookFetchApplication : Application() {
    val settings by lazy { SettingsRepository(this) }
    val database by lazy {
        Room.databaseBuilder(this, BookFetchDatabase::class.java, "bookfetch.db").build()
    }
}
