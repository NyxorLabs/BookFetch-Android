package ru.nyxor.bookfetch

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.EbookFormat

/** Produced by a provider only after verifying current export permission, edition,
 * selected format, protection status and approved download origin.
 * Never persisted, logged, built from arbitrary user URLs, or inferred from reading access.
 */
class EbookExportGrant(
    val providerId: String,
    val bookId: String,
    val format: EbookFormat,
    val accountBinding: String,
    val request: Request,
    val transferFormat: EbookFormat = format,
    val expectedBytes: Long? = null,
    val releaseId: String? = null
)

fun interface EbookExportResolver {
    suspend fun resolve(job: ProviderDownloadRequest, format: EbookFormat): EbookExportGrant
}

private fun selectedFormat(job: ProviderDownloadRequest): EbookFormat {
    if (!job.exportAuthorized) throw EpubFailure("consent")
    if (job.providerId.isBlank() || job.bookId.isBlank()) throw EpubFailure("unavailable")
    val format = job.ebookFormat?.let { EbookFormat.fromId(it) } ?: throw EpubFailure("unavailable")
    if (format == EbookFormat.PDF) {
        if (job.bookKind != BookKind.COMIC || job.comicFormat != "pdf") throw EpubFailure("unavailable")
    } else if (job.bookKind != BookKind.TEXT) throw EpubFailure("unavailable")
    return format
}

/** Common HTTP byte transfer; the provider owns entitlement and origin policy.
 * No format conversion, alternate URL discovery, or fallback after denial.
 */
class EbookFileTransfer(private val partials: EpubPartialCache,
    client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.MINUTES).build()) {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE).cache(null).build()

    private fun allowedMime(format: EbookFormat, mime: String): Boolean =
        mime == "application/octet-stream" || when(format) {
            EbookFormat.EPUB -> mime in setOf("application/epub+zip", "application/zip", "application/x-zip-compressed")
            EbookFormat.FB2 -> mime in setOf("application/x-fictionbook+xml", "application/fb2+xml",
                "application/x-fb2", "application/xml", "text/xml")
            EbookFormat.FB2_ZIP -> mime in setOf("application/zip", "application/x-zip-compressed")
            EbookFormat.PDF -> mime == "application/pdf"
        }

    private fun binding(job: ProviderDownloadRequest, grant: EbookExportGrant): String {
        // A newly authorized PDF link may rotate its signature. Bind to the
        // validated release and length instead, then require an exact strong ETag.
        val source = if (grant.format == EbookFormat.PDF)
            listOf("original-pdf-v1", requireNotNull(grant.releaseId), requireNotNull(grant.expectedBytes).toString())
            else listOf("original-ebook-v1", grant.request.url.toString())
        val identity = (listOf(source.first(), job.providerId, job.bookId, grant.format.id,
            grant.transferFormat.id) + source.drop(1)).joinToString("") { it.length.toString() + ":" + it }
        return partials.identity(identity,grant.accountBinding)
    }

    private suspend fun <T> execute(call: Call, block: suspend (Response) -> T): T = coroutineScope {
        val watcher = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try { fileTransport { call.execute() }.use { block(it) } }
        finally { watcher.cancel() }
    }

    suspend fun fetchAuthorized(job: ProviderDownloadRequest, resolver: EbookExportResolver,
        progress: suspend (EpubProgress) -> Unit,
        wait: suspend (Long) -> Unit = { delay(it) }): Pair<File,EbookFormat> {
        val format = selectedFormat(job)
        var bytes = job.bytesDownloaded
        return retryFileNetwork(onRetry = {
            val partial = partials.load(job.id)
            bytes = partial?.bytes ?: 0L
            progress(EpubProgress("transfer_network_retry",bytes,partial?.total))
        },wait = wait) {
            progress(EpubProgress("metadata",bytes))
            val grant = resolver.resolve(job,format)
            currentCoroutineContext().ensureActive()
            fetch(job,grant,progress) to grant.transferFormat
        }
    }

    suspend fun fetch(job: ProviderDownloadRequest, grant: EbookExportGrant,
        progress: suspend (EpubProgress) -> Unit): File = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        val format = selectedFormat(job)
        val url = grant.request.url
        if (grant.providerId != job.providerId || grant.bookId != job.bookId || grant.format != format ||
            (grant.transferFormat != format &&
                !(format == EbookFormat.FB2 && grant.transferFormat == EbookFormat.FB2_ZIP)) ||
            grant.accountBinding.isBlank() || grant.request.method != "GET" || grant.request.body != null ||
            !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null ||
            (format == EbookFormat.PDF && (grant.expectedBytes == null || grant.expectedBytes <= 0 ||
                grant.releaseId.isNullOrBlank())))
            throw EpubFailure("unavailable")
        val owner = binding(job,grant)
        try {
            var partial = partials.load(job.id,owner)
            if (partial != null && grant.expectedBytes != null && partial.total != grant.expectedBytes) partial = null
            if (partial == null) partials.clear(job.id)
            repeat(2) {
                ctx.ensureActive()
                val saved = partial
                val request = grant.request.newBuilder()
                    .header("Accept-Encoding","identity")
                    .removeHeader("Range").removeHeader("If-Range").apply {
                        if (saved != null) {
                            header("Range","bytes=" + saved.bytes + "-")
                            header("If-Range",saved.etag)
                        }
                    }.build()
                val finished = execute(http.newCall(request)) { response ->
                    ctx.ensureActive()
                    if (response.request.url != url || response.request.method != "GET")
                        throw EpubFailure("redirect")
                    if (saved != null && response.code == 416) return@execute false
                    val append = saved != null && response.code == 206
                    if (response.code != (if (append) 206 else 200))
                        throw EpubFailure(when(response.code) {
                            401 -> "books_401"
                            403 -> "books_403"
                            404 -> "unavailable"
                            429 -> "rate"
                            in 300..399 -> "redirect"
                            408,500,502,503,504 -> "network"
                            else -> "ebook_invalid"
                        })
                    if (!response.header("Content-Encoding","identity").equals("identity",true))
                        throw EpubFailure("ebook_invalid")
                    val body = response.body ?: throw EpubFailure("ebook_invalid")
                    val type = body.contentType() ?: throw EpubFailure("ebook_invalid")
                    if (!allowedMime(grant.transferFormat,type.type + "/" + type.subtype))
                        throw EpubFailure("ebook_invalid")
                    val length = body.contentLength()
                    if (append && !ResumeProtocol.validRange(requireNotNull(saved),response.header("ETag"),
                            response.header("Content-Range"),length)) return@execute false
                    if (!append && response.header("Content-Range") != null)
                        throw EpubFailure("ebook_invalid")
                    if (!append && grant.expectedBytes != null && length >= 0 && length != grant.expectedBytes)
                        throw EpubFailure("ebook_invalid")
                    val total = if (append) requireNotNull(saved).total else grant.expectedBytes ?: length.takeIf { it >= 0 }
                    if (total != null && total <= 0) throw EpubFailure("ebook_invalid")
                    if (!append) partials.begin(job.id,owner,response.header("ETag"),total)
                    var done = if (append) requireNotNull(saved).bytes else 0L
                    val file = partials.file(job.id)
                    if (file.length() != done) throw EpubFailure("ebook_invalid")
                    TransferBytes.requireSpace(file,total?.minus(done))
                    var last = System.nanoTime()
                    progress(EpubProgress("download",done,total))
                    FileOutputStream(file,append).use { out ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(65536)
                            while (true) {
                                ctx.ensureActive()
                                val n = fileTransport { input.read(buffer) }
                                if (n < 0) break
                                done = TransferBytes.advance(done,n,total,"ebook_invalid")
                                out.write(buffer,0,n)
                                val now = System.nanoTime()
                                if (now-last >= 250_000_000L) {
                                    progress(EpubProgress("download",done,total))
                                    last = now
                                }
                            }
                        }
                    }
                    if (done == 0L) throw EpubFailure("ebook_invalid")
                    if (total != null && done != total) throw EpubFailure("network")
                    progress(EpubProgress("download",done,total))
                    true
                }
                if (finished) return@withContext partials.file(job.id)
                // One clean restart for stale ranges, never for auth or permission refusal.
                partials.clear(job.id)
                partial = null
            }
            throw EpubFailure("ebook_invalid")
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { ctx.ensureActive(); throw e }
        catch (_: IOException) { ctx.ensureActive(); throw EpubFailure("epub_prepare") }
        catch (_: Exception) { ctx.ensureActive(); throw EpubFailure("ebook_invalid") }
    }
}

/** Integrates provider-authorized original bytes with the common queue/storage.
 * The queue remains responsible for cleanup, cancellation and publication recovery.
 * A fresh resolver invocation is required for every execution, including resume.
 */
class OriginalEbookDownloader(
    private val resolver: EbookExportResolver,
    private val storage: DownloadStorage,
    private val transfer: EbookFileTransfer,
    private val retryWait: suspend (Long) -> Unit = { delay(it) }
) : ProviderTransfer {
    override suspend fun download(job: ProviderDownloadRequest, folder: String?,
        progress: suspend (EpubProgress) -> Unit): SavedEpub = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        val format = selectedFormat(job)
        if (!storage.hasAccess(folder)) throw EpubFailure("folder")
        val (file,wireFormat) = transfer.fetchAuthorized(job,resolver,progress,retryWait)
        progress(EpubProgress("validate",file.length(),file.length()))
        val extracted = if (wireFormat == EbookFormat.FB2_ZIP && format == EbookFormat.FB2)
            File(file.parentFile, file.name + ".fb2.part") else null
        try {
            if (extracted != null) {
                progress(EpubProgress("prepare",file.length(),file.length()))
                EbookValidation.extractFb2(file,extracted) { ctx.ensureActive() }
            }
            val output = extracted ?: file
            storage.saveEbook(folder,job.title,output,format,job.id,
                beforePublish = { progress(EpubProgress("save",file.length(),file.length())) }) {
                ctx.ensureActive()
            }
        } finally {
            extracted?.delete()
        }
    }
}
