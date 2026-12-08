package ru.nyxor.bookfetch

import android.content.Context
import coil.ImageLoader
import okhttp3.OkHttpClient
import ru.nyxor.bookfetch.provider.BookProvider
import ru.nyxor.bookfetch.provider.ProviderRegistry

/** Host services, not account credentials or mutable queue/Room state. */
data class ProviderServices(
    val context: Context,
    val publicHttp: OkHttpClient,
    val coverLoader: ImageLoader,
    val storage: DownloadStorage,
    val partials: EpubPartialCache,
    val audioCache: AudioChapterCache,
    val serialCache: SerialEpisodeCache,
    val mp3Native: Boolean
)

fun interface ProviderModuleFactory {
    fun create(services: ProviderServices): ProviderModule
}

fun interface ProviderTransfer {
    suspend fun download(job: ProviderDownloadRequest, folder: String?,
        progress: suspend (EpubProgress) -> Unit): SavedEpub
}

/** A source contributes its own catalog, optional account UI and optional transfer handler. */
data class ProviderModule(
    val catalog: BookProvider,
    val account: ProviderAccountUi? = null,
    val transfer: ProviderTransfer? = null
)

class ProviderModuleRegistry(modules: List<ProviderModule>) {
    private val entries = modules.associateBy { it.catalog.id }
    init {
        require(entries.size == modules.size) { "Duplicate module provider ID" }
        require(entries.keys.none { it.isBlank() }) { "Blank module provider ID" }
        require(modules.all { it.account == null || it.account.providerId == it.catalog.id }) {
            "Account belongs to another provider"
        }
    }
    val catalogs = ProviderRegistry(modules.map { it.catalog })
    val accounts = ProviderAccountRegistry(catalogs, modules.mapNotNull { it.account })
    val transferIds: Set<String> = modules.filter { it.transfer != null }.map { it.catalog.id }.toSet()

    suspend fun download(job: ProviderDownloadRequest, folder: String?,
        progress: suspend (EpubProgress) -> Unit): SavedEpub {
        val handler = entries[job.providerId]?.transfer ?: throw EpubFailure("unavailable")
        return handler.download(job, folder, progress)
    }
}
