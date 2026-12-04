package ru.nyxor.bookfetch

import androidx.room.*
import kotlinx.coroutines.flow.Flow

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
    val createdAt: Long
)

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
    @Upsert suspend fun upsert(job: DownloadJobEntity)
    @Delete suspend fun delete(job: DownloadJobEntity)
}

@Database(entities = [CatalogEntity::class, DownloadJobEntity::class], version = 1, exportSchema = true)
abstract class BookFetchDatabase : RoomDatabase() {
    abstract fun catalogs(): CatalogDao
    abstract fun downloads(): DownloadDao
}
