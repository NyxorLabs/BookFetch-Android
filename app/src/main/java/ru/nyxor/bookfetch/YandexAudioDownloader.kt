package ru.nyxor.bookfetch

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONObject

/** Authorized original chapter files; no stream reconstruction or decryption. */
internal class YandexAudioDownloader(context: Context, private val account: YandexIdAccount,
    private val storage: DownloadStorage, private val cache: AudioChapterCache) {
    private val app = context.applicationContext
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).filter(AudioExport::publicAddress)
                    .ifEmpty { throw UnknownHostException("Unsupported media origin") }
        })
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.MINUTES).build()

    private fun request(url: HttpUrl, token: String, json: Boolean): Request = Request.Builder().url(url)
        .header("Accept-Encoding", "identity")
        .header("Accept", if (json) "application/json" else "audio/*, application/octet-stream")
        .apply { if (url.host == AudioExport.API_HOST) header("auth-token", token) }.build()

    private suspend fun <T> execute(request: Request, accepted: Set<Int> = setOf(200), block: suspend (Response) -> T): T = coroutineScope {
        val call = client.newCall(request)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { response ->
                if (response.code !in accepted) throw EpubFailure(when (response.code) {
                    401 -> "books_401"
                    403 -> "books_403"
                    404 -> "unavailable"
                    429 -> "rate"
                    in 300..399 -> "audio_origin"
                    else -> "network"
                })
                if (response.code != 416 && !response.header("Content-Encoding","identity").equals("identity", true))
                    throw EpubFailure("audio_invalid")
                block(response)
            }
        } finally { watcher.cancel() }
    }

    private suspend fun metadata(path: String, token: String, limit: Int): JSONObject {
        val url = HttpUrl.Builder().scheme("https").host(AudioExport.API_HOST)
            .encodedPath("/api/v5/" + path).build()
        return execute(request(url, token, true)) { response ->
            val body = response.body ?: throw EpubFailure("audio_invalid")
            if (body.contentType()?.subtype != "json") throw EpubFailure("audio_invalid")
            val out = java.io.ByteArrayOutputStream()
            val ctx = currentCoroutineContext()
            body.byteStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    ctx.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (out.size() + n > limit) throw EpubFailure("audio_limit")
                    out.write(buffer,0,n)
                }
            }
            JSONObject(out.toString("UTF-8"))
        }
    }

    private fun validateAudio(file: File, extension: String, check: () -> Unit) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            if (extractor.drmInitData != null) throw EpubFailure("protected")
            if (extractor.trackCount !in 1..8) throw EpubFailure("audio_invalid")
            var audio = false
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) throw EpubFailure("audio_invalid")
                if (!mime.startsWith("audio/")) continue
                if (extension == "mp3" && mime != "audio/mpeg") throw EpubFailure("audio_invalid")
                if (extension == "m4a" && mime !in setOf("audio/mp4a-latm","audio/alac")) throw EpubFailure("audio_invalid")
                if (extractor.getCasInfo(i) != null) throw EpubFailure("protected")
                extractor.selectTrack(i)
                audio = true
            }
            if (!audio || extractor.sampleTrackIndex < 0) throw EpubFailure("audio_invalid")
            var samples = 0
            do {
                check()
                if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0)
                    throw EpubFailure("protected")
                if (++samples > 10000000) throw EpubFailure("audio_limit")
            } while (extractor.advance())
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { throw e }
        catch (_: Exception) { throw EpubFailure("audio_invalid") }
        finally { extractor.release() }
    }

    private suspend fun transferChapter(id: String, chapter: AudioChapter, name: String, key: String,
        token: String, received: Long, index: Int, count: Int,
        progress: suspend (EpubProgress) -> Unit): File {
        val ctx = currentCoroutineContext()
        val limit = minOf(AudioExport.MAX_CHAPTER_BYTES, AudioExport.MAX_SOURCE_BYTES - received)
        if (limit <= 0) throw EpubFailure("audio_limit")
        var saved = cache.loadPartial(id,name,key)
        if (saved != null && saved.total > limit) {
            cache.discardPartial(id)
            saved = null
        }
        // Only one clean fallback is allowed for an invalid/stale byte range.
        // Provider denials (401/403 etc.) are not retried as full downloads.
        repeat(2) {
            val part = saved
            val req = request(chapter.url, token, false).newBuilder().apply {
                if (part != null) {
                    header("Range", "bytes=" + part.bytes + "-")
                    header("If-Range", part.etag)
                }
            }.build()
            val accepted = if (part == null) setOf(200) else setOf(200,206,416)
            val finished = execute(req, accepted) { response ->
                ctx.ensureActive()
                if (response.code == 416) return@execute false
                val body = response.body ?: throw EpubFailure("audio_invalid")
                val append = part != null && response.code == 206
                val length = body.contentLength()
                if (append && !ResumeProtocol.validRange(requireNotNull(part),response.header("ETag"),
                        response.header("Content-Range"),length)) return@execute false
                val mime = body.contentType()?.toString()?.substringBefore(';').orEmpty()
                if (!(mime.startsWith("audio/") || mime == "application/octet-stream" || mime == "video/mp4"))
                    throw EpubFailure("audio_invalid")
                val total = if (append) requireNotNull(part).total else length.takeIf { it >= 0 }
                if (total != null && total !in 1..limit) throw EpubFailure("audio_limit")
                val file = if (append) cache.partialFile(id)
                    else cache.beginPartial(id,name,key,response.header("ETag"),total)
                var done = if (append) requireNotNull(part).bytes else 0L
                if (file.length() != done) throw EpubFailure("audio_cache")
                var last = 0L
                progress(EpubProgress("download", received+done, chaptersDone = index, chaptersTotal = count,
                    chapterBytes = done, chapterTotalBytes = total))
                java.io.FileOutputStream(file,append).use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            ctx.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            done += n
                            if (done > limit || (total != null && done > total)) throw EpubFailure("audio_limit")
                            out.write(buffer,0,n)
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - last >= 250) {
                                progress(EpubProgress("download", received+done, chaptersDone = index, chaptersTotal = count,
                                    chapterBytes = done, chapterTotalBytes = total))
                                last = now
                            }
                        }
                    }
                    out.fd.sync()
                }
                if (done == 0L || (total != null && done != total)) throw EpubFailure("audio_invalid")
                progress(EpubProgress("download", received+done, chaptersDone = index, chaptersTotal = count,
                    chapterBytes = done, chapterTotalBytes = total))
                true
            }
            if (finished) return cache.partialFile(id)
            cache.discardPartial(id)
            saved = null
        }
        throw EpubFailure("audio_invalid")
    }

    suspend fun download(job: DownloadJobEntity, folder: String?, progress: suspend (EpubProgress) -> Unit): SavedEpub =
        withContext(Dispatchers.IO) {
            val ctx = currentCoroutineContext()
            val uid = job.bookId.removePrefix("AudioBook:")
            if (!job.exportAuthorized) throw EpubFailure("consent")
            if (job.providerId != "yandex" || !job.bookId.startsWith("AudioBook:") ||
                !uid.matches(Regex("[A-Za-z0-9_-]{1,160}"))) throw EpubFailure("unavailable")
            if (!storage.hasAccess(folder)) throw EpubFailure("folder")
            val token = account.bookToken() ?: throw EpubFailure("auth")
            val staged = mutableListOf<File>()
            try {
                progress(EpubProgress("metadata"))
                val root = metadata("audiobooks/$uid", token, 1048576)
                val book = AudioExport.book(root, uid)
                val playlist = if (book.optJSONObject("export")?.opt("allowed") == true) null
                    else metadata("audiobooks/$uid/playlists.json", token, 16 * 1048576)
                val chapters = AudioExport.chapters(book, playlist)
                val owner = cache.prepare(job.id, uid, token, chapters.size)
                progress(EpubProgress("download", chaptersDone = 0, chaptersTotal = chapters.size,
                    coverUrl = DownloadPresentation.sourceCover(root)))
                val details = EpubMetadata.fromYandex(JSONObject(root.toString()).put("book", book))
                val path = AudioOutput.path(details, job.title, app.getString(R.string.audio_unknown_author), app.getString(R.string.audio_unknown_title))
                var received = 0L
                for ((index, chapter) in chapters.withIndex()) {
                        ctx.ensureActive()
                        val name = AudioOutput.chapterName(index + 1, chapters.size, chapter.extension)
                        val key = cache.identity(owner, chapter, name)
                        val hit = cache.load(job.id, name, key) { ctx.ensureActive() }
                        if (hit != null) {
                            if (received + hit.length() > AudioExport.MAX_SOURCE_BYTES) throw EpubFailure("audio_limit")
                            staged.add(hit)
                            received += hit.length()
                            progress(EpubProgress("download", received, chaptersDone = index+1, chaptersTotal = chapters.size))
                            continue
                        }
                        val tmp = transferChapter(job.id, chapter, name, key, token,
                            received, index, chapters.size, progress)
                        try {
                            validateAudio(tmp, chapter.extension) { ctx.ensureActive() }
                            val saved = cache.commit(job.id, name, key, tmp) { ctx.ensureActive() }
                            cache.discardPartial(job.id)
                            staged.add(saved)
                            received += saved.length()
                            progress(EpubProgress("download", received, chaptersDone = index+1, chaptersTotal = chapters.size))
                        } catch (e: CancellationException) { throw e }
                        catch (e: EpubFailure) {
                            cache.discardPartial(job.id)
                            throw e
                        }
                }
                progress(EpubProgress("save", received, chaptersDone = chapters.size, chaptersTotal = chapters.size))
                ctx.ensureActive()
                storage.saveAudioFolder(folder, path, staged) { ctx.ensureActive() }
            } catch (e: CancellationException) { throw e }
            catch (e: EpubFailure) { ctx.ensureActive(); throw e }
            catch (_: IOException) { ctx.ensureActive(); throw EpubFailure("network") }
            catch (_: Exception) { ctx.ensureActive(); throw EpubFailure("audio_invalid") }
        }
}
