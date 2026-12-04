package ru.nyxor.bookfetch

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class AppTheme {
    SYSTEM, LIGHT, DARK;
    companion object {
        fun fromStored(value: String?): AppTheme = entries.firstOrNull { it.name == value } ?: SYSTEM
    }
}

data class AppSettings(val theme: AppTheme = AppTheme.SYSTEM, val folderUri: String? = null, val parallelDownloads: Int = 1)
private val Context.settingsStore by preferencesDataStore(name = "bookfetch_settings")

class SettingsRepository(context: Context) {
    private val app = context.applicationContext
    private val store = app.settingsStore
    private val folderLock = Mutex()
    private val themeKey = stringPreferencesKey("theme")
    private val folderKey = stringPreferencesKey("folder_uri")
    private val parallelKey = intPreferencesKey("parallel_downloads")
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    val settings: Flow<AppSettings> = store.data.map {
        AppSettings(AppTheme.fromStored(it[themeKey]), it[folderKey], normalizeParallelism(it[parallelKey] ?: 1))
    }

    suspend fun setParallelDownloads(value: Int) { store.edit { it[parallelKey] = normalizeParallelism(value) } }

    suspend fun setTheme(theme: AppTheme) { store.edit { it[themeKey] = theme.name } }

    fun hasFolderAccess(uri: String): Boolean = app.contentResolver.persistedUriPermissions.any {
        it.uri.toString() == uri && it.isReadPermission && it.isWritePermission
    }

    suspend fun selectFolder(uri: Uri) = withContext(Dispatchers.IO) {
        folderLock.withLock {
            val resolver = app.contentResolver
            val hadAccess = hasFolderAccess(uri.toString())
            resolver.takePersistableUriPermission(uri, flags)
            var previous: String? = null
            try {
                store.edit {
                    previous = it[folderKey]
                    it[folderKey] = uri.toString()
                }
            } catch (e: Exception) {
                if (!hadAccess) runCatching { resolver.releasePersistableUriPermission(uri, flags) }
                throw e
            }
            previous?.takeIf { it != uri.toString() }?.let {
                runCatching { resolver.releasePersistableUriPermission(Uri.parse(it), flags) }
            }
        }
    }

    suspend fun clearFolder() = withContext(Dispatchers.IO) {
        folderLock.withLock {
            var previous: String? = null
            store.edit { previous = it[folderKey]; it.remove(folderKey) }
            previous?.let { runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(it), flags) } }
            Unit
        }
    }
}
