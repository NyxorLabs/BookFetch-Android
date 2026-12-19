package ru.nyxor.bookfetch

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import okhttp3.Protocol
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import ru.nyxor.bookfetch.provider.BookReference

class YandexEpubDownloader(context: Context, private val account: YandexIdAccount,
    private val storage: DownloadStorage, private val partials: EpubPartialCache) {
    private val app = context.applicationContext
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS).callTimeout(180, TimeUnit.SECONDS).build()

    // Same DNS/public-address and credential rules as the audio media client.
    // The resolved public addresses are the addresses handed to OkHttp.
    private val comicClient = client.newBuilder().proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).filter(AudioExport::publicAddress)
                    .ifEmpty { throw UnknownHostException("Unsupported media origin") }
        }).connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.MINUTES).build()

    // DIAG-005 verified ordinary HTTP/1.1 with the exact source archive host.
    // No automatic redirects, proxy, cookies or changes to TLS verification.
    private val authenticatedComicClient = comicClient.newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1)).build()

    private val explicitComicClient = comicClient.newBuilder()
        .addInterceptor { chain ->
            YandexComicExport.followArchiveRedirects(chain.request()) { chain.proceed(it) }
        }.build()

    private fun request(url: String, token: String, content: Boolean): Request =
        Request.Builder().url(url)
            .header("auth-token", token).header("User-Agent", "BookFetch-Android/1")
            .header("Accept", if (content) "application/epub+zip, application/zip, application/octet-stream" else "application/json")
            .header("Accept-Encoding", "identity").build()

    private fun status(response: Response, expected: Int = 200) {
        if (response.code != expected) throw EpubFailure(when(response.code) {
            401 -> "books_401"
            403 -> "books_403"
            404 -> "unavailable"
            429 -> "rate"
            in 300..399 -> "redirect"
            else -> if (transientFileStatus(response.code)) "network" else "invalid"
        })
        if (!response.header("Content-Encoding", "identity").equals("identity", true))
            throw EpubFailure("invalid")
    }

    suspend fun download(jobId: String, book: BookReference, folder: String?, exportAuthorized: Boolean, progress: suspend (EpubProgress) -> Unit): SavedEpub =
        download(jobId,book,folder,exportAuthorized,progress,null)

    suspend fun download(jobId: String, book: BookReference, folder: String?, exportAuthorized: Boolean, progress: suspend (EpubProgress) -> Unit, comicFormat: String?): SavedEpub =
        withContext(Dispatchers.IO) {
            val ctx = currentCoroutineContext()
            val comic = book.kind == "ComicBook"
            val pdf = comic && ComicFormat.fromStored(comicFormat)==ComicFormat.PDF
            val uid = book.id.removePrefix(book.kind + ":")
            if (book.providerId != "yandex" || book.kind !in setOf("TextBook","ComicBook") ||
                !book.id.startsWith(book.kind + ":") || !uid.matches(Regex("[A-Za-z0-9_-]{1,160}")))
                throw EpubFailure("unavailable")
            if (!exportAuthorized) throw EpubFailure("consent")
            if (!storage.hasAccess(folder)) throw EpubFailure("folder")
            val token = try { account.bookToken() } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null } ?: throw EpubFailure("auth")
            val temp = partials.file(jobId)
            var prepared = temp
            var metadataFile: File? = null
            try {
                var retained = partials.load(jobId)
                val details = retryFileNetwork(onRetry = {
                    retained = partials.load(jobId)
                    progress(EpubProgress("transfer_network_retry",retained?.bytes ?: 0L,retained?.total))
                }) {
                    progress(EpubProgress(if(comic) "comic_resource" else "metadata",retained?.bytes ?: 0L,retained?.total))
                    val base = "https://api.bookmate.yandex.net/api/v5/" + (if(comic) "comicbooks/" else "books/") + uid
                    val resource = fetchMetadata(base,token)
                    val explicitArchive=if(comic) YandexComicExport.directArchive(resource,uid) else null
                    val archive = if(comic) {
                        explicitArchive ?: run {
                            progress(EpubProgress("comic_archive_metadata",retained?.bytes ?: 0L,retained?.total))
                            val metadata=try { fetchMetadata(base+"/metadata.json",token) }
                            catch(e: EpubFailure) {
                                if(e.code=="unavailable") throw EpubFailure("cbz_metadata_missing")
                                if(e.code=="invalid") throw EpubFailure("cbz_metadata_invalid")
                                throw e
                            } catch(_: org.json.JSONException) {
                                throw EpubFailure("cbz_metadata_invalid")
                            }
                            YandexComicExport.archiveUrl(resource,metadata,uid)
                        }
                    } else exportUrl(resource, uid)
                    // Never resume an archive against a different URL/representation.
                    // The cache identity is hashed by EpubPartialCache; no URL/token on disk.
                    val binding = partials.identity(if(comic) "comic:"+uid+":"+archive else uid,token)
                    val details = YandexBookMetadata.epub(resource)
                    progress(EpubProgress(if(comic) "comic_archive_connect" else "metadata",retained?.bytes ?: 0L,retained?.total, coverUrl = YandexCoverPolicy.sourceCover(resource)))
                    ctx.ensureActive()
                    transfer(jobId, archive, token, binding, progress, comic, explicitArchive!=null, exportAuthorized)
                    details
                }
                progress(EpubProgress("validate", temp.length()))
                val result = if(pdf) {
                    ComicPdf.prepare(temp,details,book.title,{ ctx.ensureActive() },{ done,total ->
                        progress(EpubProgress("comic_pdf",temp.length(),chaptersDone=done,chaptersTotal=total))
                    },{ progress(EpubProgress("comic_pdf_verify",temp.length())) })
                } else if(comic) {
                    CbzArchive.validate(temp) { ctx.ensureActive() }
                    progress(EpubProgress("prepare", temp.length()))
                    CbzArchive.prepare(temp,details,"https://books.yandex.ru/comicbooks/$uid",book.title) { ctx.ensureActive() }
                } else {
                    prepared = EpubArchive.normalize(temp) { ctx.ensureActive() }
                    progress(EpubProgress("prepare", temp.length()))
                    EpubMetadata.prepare(prepared, details, "https://books.yandex.ru/books/$uid", book.title) { ctx.ensureActive() }
                }
                metadataFile = result.file
                progress(EpubProgress("save", temp.length()))
                ctx.ensureActive()
                if(pdf) storage.savePdf(folder,result.fileStem,result.file,jobId) { ctx.ensureActive() }
                else if(comic) storage.saveCbz(folder,result.fileStem,result.file,jobId) { ctx.ensureActive() }
                else storage.saveEpub(folder, result.fileStem, result.file, jobId = jobId) { ctx.ensureActive() }
            } catch (e: CancellationException) { throw e }
            catch (e: EpubFailure) { ctx.ensureActive(); throw e }
            catch (_: SecurityException) { ctx.ensureActive(); throw EpubFailure("folder") }
            catch (_: IOException) { ctx.ensureActive(); throw EpubFailure("epub_prepare") }
            catch (_: Exception) { ctx.ensureActive(); throw EpubFailure("invalid") }
            finally {
                metadataFile?.delete()
                if (prepared != temp) prepared.delete()
            }
        }

    private suspend fun fetchMetadata(url: String, token: String): JSONObject {
        val ctx = currentCoroutineContext()
        return executeCancellable(client.newCall(request(url, token, false))) { response ->
                    status(response)
                    val body = response.body ?: throw EpubFailure("invalid")
                    if (body.contentType()?.subtype != "json") throw EpubFailure("invalid")
                    val raw = java.io.ByteArrayOutputStream()
                    body.byteStream().use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            ctx.ensureActive()
                            val n = fileTransport { input.read(buffer) }
                            if (n < 0) break
                            if (raw.size() + n > 1048576) throw EpubFailure("invalid")
                            raw.write(buffer, 0, n)
                        }
                    }
                    JSONObject(raw.toString("UTF-8"))
                }
    }

    // Cancel OkHttp's blocking read as soon as the owning coroutine is cancelled.
    private suspend fun <T> executeCancellable(call: Call, block: suspend (Response) -> T): T = coroutineScope {
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try { fileTransport { call.execute() }.use { block(it) } }
        finally { watcher.cancel() }
    }

    private suspend fun transfer(id: String, url: String, token: String, binding: String,
        progress: suspend (EpubProgress) -> Unit, comic: Boolean = false, explicitComic: Boolean = false,
        exportAuthorized: Boolean = false) {
        val ctx = currentCoroutineContext()
        val authenticatedCdn=comic && YandexComicExport.usesAuthenticatedCdn(url)
        var partial = partials.load(id, binding)
        if (partial == null) partials.clear(id)
        // One clean restart is allowed only for a stale/unsupported range response.
        repeat(2) {
            val saved = partial
            val req = (if(comic) YandexComicExport.archiveRequest(url,token,exportAuthorized) else request(url, token, true)).newBuilder().apply {
                if (saved != null) {
                    header("Range", "bytes=" + saved.bytes + "-")
                    header("If-Range", saved.etag)
                }
            }.build()
            if(comic) progress(EpubProgress("comic_archive_connect",saved?.bytes ?: 0L,saved?.total))
            val transferClient=when {
                authenticatedCdn -> authenticatedComicClient
                explicitComic -> explicitComicClient
                comic -> comicClient
                else -> client
            }
            val finished = executeCancellable(transferClient.newCall(req)) { response ->
                ctx.ensureActive()
                val redirected=explicitComic && response.request.url!=req.url
                val rangeSent=saved!=null && !redirected
                if (rangeSent && response.code == 416) return@executeCancellable false
                val append = rangeSent && response.code == 206
                if(comic) when(response.code) {
                    403 -> throw EpubFailure("cbz_archive_forbidden")
                    404 -> throw EpubFailure("cbz_file_missing")
                    in 300..399 -> throw EpubFailure("cbz_redirect")
                }
                status(response, if (append) 206 else 200)
                val body = response.body ?: throw EpubFailure("invalid")
                val length = body.contentLength()
                if (append && !ResumeProtocol.validRange(requireNotNull(saved), response.header("ETag"),
                        response.header("Content-Range"), length)) return@executeCancellable false
                val total = if (append) requireNotNull(saved).total else length.takeIf { it >= 0 }
                if (total != null && total <= 0) throw EpubFailure("invalid")
                // A redirected partial must not resume against the initial URL.
                // Keep its bytes private; next attempt begins fresh rather than
                // combining ranges from different representations.
                val responseBinding=if(redirected)
                    partials.identity("comic-redirect:"+binding+":"+response.request.url,token) else binding
                if (!append) partials.begin(id, responseBinding, response.header("ETag"), total)
                var done = if (append) requireNotNull(saved).bytes else 0L
                val file = partials.file(id)
                if (file.length() != done) throw EpubFailure("invalid")
                TransferBytes.requireSpace(file,total?.minus(done))
                var last = 0L
                progress(EpubProgress("download", done, total))
                java.io.FileOutputStream(file, append).use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            ctx.ensureActive()
                            val n = fileTransport { input.read(buffer) }
                            if (n < 0) break
                            done = TransferBytes.advance(done,n,total,"invalid")
                            out.write(buffer, 0, n)
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - last >= 250) {
                                progress(EpubProgress("download", done, total))
                                last = now
                            }
                        }
                    }
                }
                if (total != null && done != total) throw EpubFailure("network")
                if (done == 0L) throw EpubFailure("invalid")
                progress(EpubProgress("download", done, total))
                true
            }
            if (finished) return
            partials.clear(id)
            partial = null
        }
        throw EpubFailure("invalid")
    }

    companion object {
        // Same ordinary EPUB contract as server/yandex.py. A user-confirmed
        // export job is required independently of the provider's reading flag.
        // Respect every explicit provider denial and reject protected content.
        fun exportUrl(root: JSONObject, uid: String): String {
            if (!uid.matches(Regex("[A-Za-z0-9_-]{1,160}"))) throw EpubFailure("unavailable")
            val book = root.optJSONObject("book") ?: root
            if (book.opt("can_be_read") != true || book.opt("can_be_downloaded") == false)
                throw EpubFailure("denied")
            if (book.optString("source_type") == "serial" || book.optString("uuid", uid) != uid)
                throw EpubFailure("unavailable")
            if (book.opt("encrypted") == true || book.opt("drm") == true)
                throw EpubFailure("protected")
            val export = book.optJSONObject("export")
            if (export?.opt("allowed") == false) throw EpubFailure("denied")
            if (export?.opt("encrypted") == true || export?.opt("drm") == true)
                throw EpubFailure("protected")
            val fixed = "https://api.bookmate.yandex.net/api/v5/books/$uid/content/v4"
            // Never follow a supplied alternate origin or switch credentials.
            if (export?.has("url") == true && export.opt("url") != fixed)
                throw EpubFailure("unavailable")
            return fixed
        }
    }
}
