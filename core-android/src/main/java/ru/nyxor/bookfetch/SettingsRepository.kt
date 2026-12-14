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

data class AppSettings(val theme: AppTheme = AppTheme.SYSTEM, val folderUri: String? = null, val parallelDownloads: Int = 1,
    val audioProfiles: List<AudioProfile> = emptyList(), val defaultAudioProfile: String = AudioProfiles.DEFAULT,
    val searchSourceIds: Set<String>? = null)
private val Context.settingsStore by preferencesDataStore(name = "bookfetch_settings")

class SettingsRepository(context: Context) {
    private val app = context.applicationContext
    private val store = app.settingsStore
    private val folderLock = Mutex()
    private val themeKey = stringPreferencesKey("theme")
    private val folderKey = stringPreferencesKey("folder_uri")
    private val parallelKey = intPreferencesKey("parallel_downloads")
    private val profilesKey = stringPreferencesKey("audio_profiles_v1")
    private val defaultProfileKey = stringPreferencesKey("audio_default_profile")
    private val searchSourcesKey = stringSetPreferencesKey("search_source_ids_v1")
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    val settings: Flow<AppSettings> = store.data.map {
        AppSettings(AppTheme.fromStored(it[themeKey]), it[folderKey], normalizeParallelism(it[parallelKey] ?: 1),
            AudioProfiles.decode(it[profilesKey]), it[defaultProfileKey] ?: AudioProfiles.DEFAULT,
            it[searchSourcesKey]?.toSet())
    }

    suspend fun setSearchSources(ids: Set<String>) {
        require(ids.isNotEmpty() && ids.all { it.isNotBlank() })
        store.edit { it[searchSourcesKey] = ids.toSet() }
    }

    suspend fun upsertAudioProfile(profile: AudioProfile) {
        store.edit { prefs ->
            val list = AudioProfiles.decode(prefs[profilesKey])
            prefs[profilesKey] = AudioProfiles.encode(AudioProfiles.upsert(list,profile))
        }
    }

    suspend fun deleteAudioProfile(id: String) {
        store.edit { prefs ->
            prefs[profilesKey] = AudioProfiles.encode(AudioProfiles.decode(prefs[profilesKey]).filterNot { it.id == id })
            if (prefs[defaultProfileKey] == id) prefs.remove(defaultProfileKey)
        }
    }

    suspend fun setDefaultAudioProfile(id: String) {
        store.edit { prefs ->
            require(AudioProfiles.find(id,AudioProfiles.decode(prefs[profilesKey])) != null)
            prefs[defaultProfileKey] = id
        }
    }

    suspend fun setParallelDownloads(value: Int) { store.edit { it[parallelKey] = normalizeParallelism(value) } }

    suspend fun setTheme(theme: AppTheme) { store.edit { it[themeKey] = theme.name } }

    fun hasFolderAccess(uri: String): Boolean = app.contentResolver.persistedUriPermissions.any {
        it.uri.toString() == uri && it.isReadPermission && it.isWritePermission
    }

    suspend fun selectFolder(uri: Uri) = withContext(Dispatchers.IO) {
        folderLock.withLock {
            val resolver = app.contentResolver
            val previousFlags = resolver.persistedUriPermissions
                .filter { it.uri == uri }
                .fold(0) { bits, permission ->
                    bits or (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                        (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                }
            resolver.takePersistableUriPermission(uri, flags)
            try {
                store.edit { it[folderKey] = uri.toString() }
            } catch (e: Exception) {
                val newlyGranted = flags and previousFlags.inv()
                if (newlyGranted != 0)
                    runCatching { resolver.releasePersistableUriPermission(uri, newlyGranted) }
                throw e
            }
            // The folder preference controls future exports, not access to
            // existing recorded document URIs. Keep previously selected
            // tree grants so saved files remain openable and removable.
        }
    }

    suspend fun clearFolder() = withContext(Dispatchers.IO) {
        folderLock.withLock {
            // Reset the destination only. Revoking the old tree grant here
            // would make previously published SAF outputs inaccessible.
            store.edit { it.remove(folderKey) }
            Unit
        }
    }
}
