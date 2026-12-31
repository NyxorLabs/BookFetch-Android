package ru.nyxor.bookfetch

import android.content.Context
import okhttp3.OkHttpClient
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookReference

/** Source-local routing. The application does not choose a Yandex downloader. */
class YandexDownloads(
    context: Context, account: YandexIdAccount, storage: DownloadStorage,
    partials: EpubPartialCache, audioCache: AudioChapterCache, serialCache: SerialEpisodeCache,
    metadataHttp: OkHttpClient, mp3Native: Boolean
) {
    private val epub by lazy { YandexEpubDownloader(context, account, storage, partials) }
    private val audio by lazy { YandexAudioDownloader(context, account::bookToken, storage, audioCache, mp3Native) }
    private val serial by lazy { YandexSerialDownloader(account, storage, serialCache, metadataHttp) }

    suspend fun download(job: ProviderDownloadRequest, folder: String?, progress: suspend (EpubProgress) -> Unit): SavedEpub {
        if (job.providerId != "yandex") throw EpubFailure("unavailable")
        return when(job.bookKind) {
            BookKind.AUDIO -> audio.download(job, folder, progress)
            BookKind.SERIAL -> serial.download(job, folder, progress)
            BookKind.TEXT, BookKind.COMIC -> epub.download(
                job.id, BookReference(job.providerId, job.bookId, job.title, kind = job.bookKind),
                folder, job.exportAuthorized, progress, job.comicFormat
            )
            else -> throw EpubFailure("unavailable")
        }
    }
}
