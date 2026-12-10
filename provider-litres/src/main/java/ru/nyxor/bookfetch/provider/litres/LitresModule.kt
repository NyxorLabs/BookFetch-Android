package ru.nyxor.bookfetch.provider.litres

import ru.nyxor.bookfetch.ProviderModule
import ru.nyxor.bookfetch.ProviderTransfer
import ru.nyxor.bookfetch.ProviderDownloadRequest
import ru.nyxor.bookfetch.EpubProgress
import ru.nyxor.bookfetch.SavedEpub
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.ProviderModuleFactory
import ru.nyxor.bookfetch.ProviderServices
import ru.nyxor.bookfetch.OriginalEbookDownloader
import ru.nyxor.bookfetch.EbookFileTransfer
import ru.nyxor.bookfetch.EbookExportResolver
import ru.nyxor.bookfetch.EbookExportGrant
import ru.nyxor.bookfetch.EpubFailure
import ru.nyxor.bookfetch.provider.CatalogFailure
import okhttp3.Request

object LitresModule : ProviderModuleFactory {
    override fun create(services: ProviderServices): ProviderModule {
        // Foundation account and authorized exports remain limited to the
        // explicitly enabled isolated QA build, including the all-provider composition.
        val qa = BuildConfig.DEBUG && BuildConfig.LITRES_AUTH_QA
        if (qa) {
            val account = FoundationAccount(FoundationSessionStore(services.context.applicationContext))
            val downloader = OriginalEbookDownloader(EbookExportResolver { job, format ->
                val result = try { account.ebookExport(job.bookId,format) }
                catch (e: CatalogFailure) { throw EpubFailure(e.code) }
                val url = result.url ?: throw EpubFailure("unavailable")
                val wireFormat = result.transferFormat ?: throw EpubFailure("unavailable")
                // Signed link is issued by the normal export endpoint. Never forward
                // API SID, cookies or password to the content host.
                val request = Request.Builder().url(url)
                    .header("Accept",wireFormat.mediaType + ", application/octet-stream")
                    .header("User-Agent","BookFetch-Android/1.0").build()
                EbookExportGrant("litres",job.bookId,format,
                    "litres-account:" + result.session.accountId,request,wireFormat,result.expectedBytes,result.releaseId)
            },services.storage,EbookFileTransfer(services.partials))
            return ProviderModule(FoundationSearchCatalog(account),
                FoundationAccountUi(account,services.coverLoader),LitresDownloads(downloader,
                    LitresAudioDownloader(account,services.storage,services.audioCache,services.mp3Native)))
        }
        // Combined QA only exercises the existing public catalog. It does not
        // enable the isolated authenticated account or transfer prototype.
        val catalog = if (BuildConfig.DEBUG && BuildConfig.LITRES_SEARCH_QA)
            FoundationSearchCatalog() else LitresCatalog()
        return ProviderModule(catalog,LitresAccountUi(LitresAccount(null,
            LitresSessionStore(services.context.applicationContext)::read,
            { false }, LitresSessionStore(services.context.applicationContext)::clear)))
    }
}


/** Source-local routing; unsupported kinds remain unavailable until implemented. */
internal class LitresDownloads(private val ebook: ProviderTransfer,
    private val audio: ProviderTransfer? = null) : ProviderTransfer {
    override suspend fun download(job: ProviderDownloadRequest, folder: String?,
        progress: suspend (EpubProgress) -> Unit): SavedEpub {
        if (job.providerId != "litres") throw EpubFailure("unavailable")
        if (!job.exportAuthorized) throw EpubFailure("consent")
        return when (job.bookKind) {
            BookKind.TEXT -> ebook.download(job, folder, progress)
            BookKind.COMIC -> if (job.comicFormat == "pdf" && job.ebookFormat == "pdf")
                ebook.download(job,folder,progress) else throw EpubFailure("unavailable")
            BookKind.AUDIO -> audio?.download(job, folder, progress) ?: throw EpubFailure("unavailable")
            else -> throw EpubFailure("unavailable")
        }
    }
}
