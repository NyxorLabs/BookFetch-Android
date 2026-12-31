package ru.nyxor.bookfetch

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import ru.nyxor.bookfetch.provider.BookKind

@Entity(tableName = "catalogs")
data class CatalogEntity(
    @PrimaryKey val id: String,
    val name: String,
    val endpoint: String,
    val providerType: String,
    val enabled: Boolean = true
)

@Entity(tableName = "download_jobs")
data class DownloadJobEntity(
    @PrimaryKey val id: String,
    val providerId: String,
    val bookId: String,
    val title: String,
    val state: String = "QUEUED",
    val bytesDownloaded: Long = 0,
    val totalBytes: Long? = null,
    val createdAt: Long,
    val stage: String? = null,
    val errorCode: String? = null,
    val outputUri: String? = null,
    @ColumnInfo(defaultValue = "0") val exportAuthorized: Boolean = false,
    val coverUrl: String? = null,
    val chaptersDone: Int? = null,
    val chaptersTotal: Int? = null,
    val chapterBytes: Long? = null,
    val chapterTotalBytes: Long? = null,
    val currentChapter: Int? = null,
    val audioQuality: String? = null,
    @ColumnInfo(defaultValue = "0") val mergeAudio: Boolean = false,
    val audioContainer: String? = null,
    val audioEncoding: String? = null,
    val transcodeChapterPermille: Int? = null,
    val transcodeStartedAtMs: Long? = null,
    val transcodeAudioMs: Long? = null,
    val transcodeReusedChapters: Int? = null,
    val comicFormat: String? = null,
    @ColumnInfo(defaultValue = "'unknown'") val bookKind: String = legacyBookKind(providerId, bookId),
    val ebookFormat: String? = null,
    val exportSnapshot: String? = null,
    val audioSnapshot: String? = null
)

/** Rows predating v16 resolve against their own columns, never current settings. */
internal fun DownloadJobEntity.audioOutput(): AudioSelection? {
    if (!isAudio) return null
    return audioSnapshot?.let { AudioSelection.fromJson(org.json.JSONObject(it)) }
        ?: AudioSelection.fromLegacyJob(mergeAudio, audioContainer, audioEncoding)
}

/** One projection for enqueue and retry. AAC bitrate lives only in the typed snapshot. */
internal data class AudioJobFields(val merge: Boolean, val container: String?, val encoding: String?)

internal fun AudioSelection.jobFields(provider: String, variant: String?): AudioJobFields? {
    if (splitNero && (provider != "yandex" || AudioQuality.entries.none { it.stored == variant }))
        return null
    if (splitId3 && !AudioProfiles.isLitresMp3(provider, variant)) return null
    if (m4aChapterBitrate != null) {
        if (target !in AudioProfiles.m4aChapterTargets || (!splitId3 && !splitNero && !AudioProfiles.allowsM4aChapters(provider, variant)))
            return null
        return AudioJobFields(false, "m4a", null)
    }
    val mode = supportedMode ?: mp3ToAacBookMode?.takeIf {
        AudioProfiles.allowsAacBook(provider, variant, it)
    } ?: return null
    return AudioJobFields(mode.merge, mode.container, encoding.stored.takeIf { mode.transcodes })
}

internal val DownloadJobEntity.isM4aChapters: Boolean get() =
    isAudio && !mergeAudio && audioContainer == "m4a"

internal fun DownloadJobEntity.toProviderDownloadRequest(): ProviderDownloadRequest {
    val output = audioOutput()
    val fields = if (audioSnapshot == null) null else
        output?.jobFields(providerId, audioQuality) ?: throw EpubFailure("audio_transcode")
    return ProviderDownloadRequest(
        id = id, providerId = providerId, bookId = bookId, title = title, bookKind = bookKind,
        exportAuthorized = exportAuthorized, coverUrl = coverUrl, bytesDownloaded = bytesDownloaded,
        chaptersDone = chaptersDone, chaptersTotal = chaptersTotal, audioQuality = audioQuality,
        mergeAudio = fields?.merge ?: mergeAudio,
        audioContainer = if (fields == null) audioContainer else fields.container,
        audioEncoding = if (fields == null) audioEncoding else fields.encoding,
        comicFormat = comicFormat, ebookFormat = ebookFormat, audioOutput = output
    )
}

// Compatibility for legacy callers/fixtures constructing pre-v13 Yandex records.
 // Persisted records are backfilled once by MIGRATION_12_13; normal enqueue always supplies the kind.
internal fun legacyBookKind(providerId: String, bookId: String): String =
    if (providerId == "yandex") bookId.substringBefore(':', "").takeIf {
        BookKind.downloadable(it)
    } ?: BookKind.UNKNOWN else BookKind.UNKNOWN

internal val DownloadJobEntity.isAudio: Boolean get() = bookKind == BookKind.AUDIO
internal val DownloadJobEntity.isOriginalAudioZip: Boolean get() =
    isAudio && AudioProfiles.allowsZipToM4b(providerId, audioQuality) && audioContainer != "m4b"
internal val DownloadJobEntity.isSerial: Boolean get() = bookKind == BookKind.SERIAL
internal val DownloadJobEntity.isComic: Boolean get() = bookKind == BookKind.COMIC

@Dao
interface CatalogDao {
    @Query("SELECT * FROM catalogs ORDER BY name") fun observeAll(): Flow<List<CatalogEntity>>
    @Query("SELECT COUNT(*) FROM catalogs") fun observeCount(): Flow<Int>
    @Upsert suspend fun upsert(catalog: CatalogEntity)
    @Delete suspend fun delete(catalog: CatalogEntity)
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM download_jobs ORDER BY createdAt DESC") fun observeAll(): Flow<List<DownloadJobEntity>>
    @Query("SELECT COUNT(*) FROM download_jobs") fun observeCount(): Flow<Int>
    @Query("SELECT * FROM download_jobs WHERE id = :id LIMIT 1") suspend fun find(id: String): DownloadJobEntity?
    @Query("SELECT * FROM download_jobs WHERE providerId = :providerId AND bookId = :bookId ORDER BY createdAt DESC LIMIT 1")
    suspend fun findBook(providerId: String, bookId: String): DownloadJobEntity?
    @Query("SELECT * FROM download_jobs WHERE state = 'QUEUED' ORDER BY createdAt ASC, id ASC LIMIT 1")
    suspend fun nextQueued(): DownloadJobEntity?
    @Query("UPDATE download_jobs SET state = CASE WHEN state = 'CANCELLING' THEN 'CANCELED' WHEN state = 'PAUSING' THEN 'PAUSED' ELSE 'INTERRUPTED' END, stage = NULL, errorCode = NULL, chaptersDone = NULL, chaptersTotal = NULL, chapterBytes = NULL, chapterTotalBytes = NULL, currentChapter = NULL, transcodeChapterPermille = NULL, transcodeStartedAtMs = NULL, transcodeAudioMs = NULL, transcodeReusedChapters = NULL WHERE state IN ('RUNNING', 'CANCELLING', 'PAUSING')")
    suspend fun recoverInterrupted()
    @Upsert suspend fun upsert(job: DownloadJobEntity)
    @Delete suspend fun delete(job: DownloadJobEntity)
}

@Database(entities = [CatalogEntity::class, DownloadJobEntity::class], version = 16, exportSchema = true)
abstract class BookFetchDatabase : RoomDatabase() {
    abstract fun catalogs(): CatalogDao
    abstract fun downloads(): DownloadDao

    companion object {
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN audioSnapshot TEXT")
            }
        }
        val MIGRATION_14_15 = object : Migration(14,15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN exportSnapshot TEXT")
            }
        }
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Legacy records retain their original provider-specific default (EPUB).
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN ebookFormat TEXT")
            }
        }
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN bookKind TEXT NOT NULL DEFAULT 'unknown'")
                // Only legacy Yandex records used type-prefixed identifiers.
                db.execSQL("""UPDATE download_jobs SET bookKind = CASE
                    WHEN substr(bookId,1,9) = 'TextBook:' THEN 'TextBook'
                    WHEN substr(bookId,1,10) = 'AudioBook:' THEN 'AudioBook'
                    WHEN substr(bookId,1,11) = 'TextSerial:' THEN 'TextSerial'
                    WHEN substr(bookId,1,10) = 'ComicBook:' THEN 'ComicBook'
                    ELSE 'unknown' END WHERE providerId = 'yandex'""")
            }
        }
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN comicFormat TEXT")
            }
        }
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN transcodeReusedChapters INTEGER")
            }
        }
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN transcodeChapterPermille INTEGER")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN transcodeStartedAtMs INTEGER")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN transcodeAudioMs INTEGER")
            }
        }
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN audioEncoding TEXT")
            }
        }
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN audioContainer TEXT")
            }
        }
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN mergeAudio INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN audioQuality TEXT")
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN currentChapter INTEGER")
            }
        }
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN coverUrl TEXT")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN chaptersDone INTEGER")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN chaptersTotal INTEGER")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN chapterBytes INTEGER")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN chapterTotalBytes INTEGER")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN exportAuthorized INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN stage TEXT")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN errorCode TEXT")
                db.execSQL("ALTER TABLE download_jobs ADD COLUMN outputUri TEXT")
            }
        }
    }
}
