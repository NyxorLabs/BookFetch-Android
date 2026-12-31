package ru.nyxor.bookfetch

import android.content.Context
import ru.nyxor.bookfetch.core.android.R
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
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
internal class YandexAudioDownloader(context: Context, private val bookToken: suspend () -> String?,
    private val storage: DownloadStorage, private val cache: AudioChapterCache, private val mp3Native: Boolean,
    private val client: OkHttpClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).filter(AudioExport::publicAddress)
                    .ifEmpty { throw UnknownHostException("Unsupported media origin") }
        })
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.MINUTES).build()
) {
    private val app = context.applicationContext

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
            val result = try { call.execute() }
            catch (e: IOException) { currentCoroutineContext().ensureActive(); throw EpubFailure("network") }
            result.use { response ->
                if (response.code !in accepted) throw EpubFailure(when (response.code) {
                    401 -> "books_401"
                    403 -> "books_403"
                    404 -> "unavailable"
                    429 -> "rate"
                    in 300..399 -> "audio_origin"
                    in 500..599, 408 -> "network"
                    else -> "audio_invalid"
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

    private suspend fun transferChapter(id: String, chapter: AudioChapter, name: String, key: String, legacy: String,
        token: String, received: Long, completed: Int, index: Int, count: Int,
        progress: suspend (EpubProgress) -> Unit): File {
        val ctx = currentCoroutineContext()
        // Only the representable cumulative byte count bounds a chapter.
        val limit = Long.MAX_VALUE-received
        if (limit <= 0) throw EpubFailure("audio_invalid")
        var saved = cache.loadPartial(id,name,key,legacy)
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
            progress(EpubProgress("audio_connect", TransferBytes.add(received,part?.bytes ?: 0L), chaptersDone = completed,
                chaptersTotal = count, currentChapter = index + 1, chapterBytes = part?.bytes,
                chapterTotalBytes = part?.total))
            Log.d("BookFetchAudio", "Connecting chapter " + (index + 1) + "/" + count)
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
                if (total != null && total !in 1..limit) throw EpubFailure("audio_invalid")
                val file = if (append) cache.partialFile(id)
                    else cache.beginPartial(id,name,key,response.header("ETag"),total)
                var done = if (append) requireNotNull(part).bytes else 0L
                if (file.length() != done) throw EpubFailure("audio_cache")
                TransferBytes.requireSpace(file,total?.minus(done))
                var last = 0L
                progress(EpubProgress("download", TransferBytes.add(received,done), chaptersDone = completed, chaptersTotal = count, currentChapter = index + 1,
                    chapterBytes = done, chapterTotalBytes = total))
                java.io.FileOutputStream(file,append).use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            ctx.ensureActive()
                            val n = try { input.read(buffer) }
                            catch (e: IOException) { ctx.ensureActive(); throw EpubFailure("network") }
                            if (n < 0) break
                            done = TransferBytes.advance(done,n,total ?: limit,"audio_invalid")
                            out.write(buffer,0,n)
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - last >= 250) {
                                progress(EpubProgress("download", TransferBytes.add(received,done), chaptersDone = completed, chaptersTotal = count, currentChapter = index + 1,
                                    chapterBytes = done, chapterTotalBytes = total))
                                last = now
                            }
                        }
                    }
                    out.fd.sync()
                }
                if (done == 0L) throw EpubFailure("audio_invalid")
                if (total != null && done != total) throw EpubFailure("network")
                progress(EpubProgress("download", TransferBytes.add(received,done), chaptersDone = completed, chaptersTotal = count, currentChapter = index + 1,
                    chapterBytes = done, chapterTotalBytes = total))
                true
            }
            if (finished) return cache.partialFile(id)
            cache.discardPartial(id)
            saved = null
        }
        throw EpubFailure("audio_invalid")
    }

    /** Optional artwork from the original catalog. Never forward credentials. */
    private suspend fun sourceArtwork(root: JSONObject, job: ProviderDownloadRequest): File? {
        val ctx = currentCoroutineContext()
        val target = File(cache.partialFile(job.id).parentFile, "cover.jpg")
        if (target.exists() && !target.delete()) return null
        var keep = false
        try {
            val url = YandexCoverPolicy.sourceCover(root)
                ?: YandexCoverPolicy.cover(job.providerId,job.coverUrl) ?: return null
            val req = Request.Builder().url(url).header("Accept-Encoding","identity")
                .header("Accept","image/jpeg,image/png,image/webp").build()
            val bytes = execute(req) { response ->
                val body = response.body ?: throw EpubFailure("audio_invalid")
                if (body.contentType()?.toString()?.substringBefore(';') !in
                    setOf("image/jpeg","image/png","image/webp","application/octet-stream"))
                    throw EpubFailure("audio_invalid")
                if (body.contentLength() > AudioCover.MAX_BYTES) throw EpubFailure("audio_limit")
                val out = java.io.ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buffer = ByteArray(16384)
                    while (true) {
                        ctx.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (out.size().toLong() + n > AudioCover.MAX_BYTES) throw EpubFailure("audio_limit")
                        out.write(buffer,0,n)
                    }
                }
                out.toByteArray()
            }
            keep = AudioCover.jpeg(bytes,target) { ctx.ensureActive() }
            return if (keep) target else null
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { ctx.ensureActive(); return null }
        finally { if (!keep) target.delete() }
    }

    suspend fun download(job: ProviderDownloadRequest, folder: String?, progress: suspend (EpubProgress) -> Unit): SavedEpub =
        withContext(Dispatchers.IO) {
            val ctx = currentCoroutineContext()
            val uid = job.bookId.removePrefix("AudioBook:")
            if (!job.exportAuthorized) throw EpubFailure("consent")
            if (job.providerId != "yandex" || !job.bookId.startsWith("AudioBook:") ||
                !uid.matches(Regex("[A-Za-z0-9_-]{1,160}"))) throw EpubFailure("unavailable")
            if (!storage.hasAccess(folder)) throw EpubFailure("folder")
            val token = bookToken() ?: throw EpubFailure("auth")
            val staged = mutableListOf<File>()
            try {
                progress(EpubProgress("metadata", job.bytesDownloaded, chaptersDone = job.chaptersDone,
                    chaptersTotal = job.chaptersTotal))
                suspend fun fetch(path: String, limit: Int): JSONObject =
                    retryAudioMetadata(onRetry = { retry ->
                        progress(EpubProgress("metadata_network_retry",job.bytesDownloaded,
                            chaptersDone=job.chaptersDone,chaptersTotal=job.chaptersTotal))
                        Log.i("BookFetchAudio","Transient metadata network failure; retry $retry")
                    }) {
                        progress(EpubProgress("metadata",job.bytesDownloaded,
                            chaptersDone=job.chaptersDone,chaptersTotal=job.chaptersTotal))
                        metadata(path,token,limit)
                    }
                val root = fetch("audiobooks/$uid",1048576)
                val book = AudioExport.book(root, uid)
                val playlist = if (book.optJSONObject("export")?.opt("allowed") == true) null
                    else fetch("audiobooks/$uid/playlists.json",16 * 1048576)
                val chapters = AudioExport.chapters(book, playlist, AudioQuality.fromStored(job.audioQuality))
                val nero = job.audioOutput?.takeIf { it.splitNero }
                if (nero != null && chapters.singleOrNull()?.extension != "m4a")
                    throw EpubFailure("audio_nero_source")
                val owner = cache.prepare(job.id, YandexAudioCacheIdentity.owner(uid, token), chapters.size)
                progress(EpubProgress("audio_cache_check", job.bytesDownloaded, chaptersDone = job.chaptersDone,
                    chaptersTotal = chapters.size, coverUrl = YandexCoverPolicy.sourceCover(root)))
                val details = YandexBookMetadata.epub(JSONObject(root.toString()).put("book", book))
                val path = AudioOutput.path(details, job.title, app.getString(R.string.audio_unknown_author), app.getString(R.string.audio_unknown_title))
                val verified = arrayOfNulls<File>(chapters.size)
                var received = 0L
                var completed = 0
                val names = chapters.mapIndexed { i, chapter -> AudioOutput.chapterName(i+1,chapters.size,chapter.extension) }
                val keys = chapters.mapIndexed { i, chapter -> YandexAudioCacheIdentity.identity(owner,chapter,names[i]) }
                val legacy = chapters.mapIndexed { i, chapter -> YandexAudioCacheIdentity.legacyIdentity(owner,chapter,names[i]) }
                // Validate all cached files before reporting network progress, as
                // the server does. This also handles holes in the cached chapters.
                for (i in chapters.indices) {
                    ctx.ensureActive()
                    val hit = cache.load(job.id,names[i],keys[i],legacy[i]) { ctx.ensureActive() } ?: continue
                    verified[i] = hit
                    received = TransferBytes.add(received,hit.length())
                    completed++
                }
                progress(EpubProgress("download", received, chaptersDone = completed, chaptersTotal = chapters.size))
                // If there is a resumable partial, process it first so an earlier
                // missing/corrupt chapter cannot accidentally discard its bytes.
                val missing = chapters.indices.filter { verified[it] == null }
                val ordered = missing.sortedBy { i ->
                    if (cache.hasMatchingPartial(job.id,names[i],keys[i],legacy[i])) 0 else 1
                }
                for (index in ordered) {
                    ctx.ensureActive()
                    val chapter = chapters[index]
                    val tmp = retryAudioNetwork(onRetry = { retry ->
                        val part = cache.loadPartial(job.id,names[index],keys[index],legacy[index])
                        progress(EpubProgress("audio_network_retry", TransferBytes.add(received,part?.bytes ?: 0L),
                            chaptersDone = completed, chaptersTotal = chapters.size, currentChapter = index + 1,
                            chapterBytes = part?.bytes, chapterTotalBytes = part?.total))
                        Log.i("BookFetchAudio", "Transient network failure; retry " + retry + " for chapter " + (index + 1))
                    }) {
                        transferChapter(job.id,chapter,names[index],keys[index],legacy[index],token,
                            received,completed,index,chapters.size,progress)
                    }
                    try {
                        val chapterSize = tmp.length()
                        progress(EpubProgress("audio_verify", TransferBytes.add(received,chapterSize),
                            chaptersDone = completed, chaptersTotal = chapters.size, currentChapter = index + 1,
                            chapterBytes = chapterSize, chapterTotalBytes = chapterSize))
                        Log.d("BookFetchAudio", "Checking chapter " + (index + 1))
                        validateAudio(tmp,chapter.extension) { ctx.ensureActive() }
                        val saved = cache.commit(job.id,names[index],keys[index],tmp) { ctx.ensureActive() }
                        Log.d("BookFetchAudio", "Committed chapter " + (index + 1))
                        cache.discardPartial(job.id)
                        verified[index] = saved
                        received = TransferBytes.add(received,saved.length())
                        completed++
                        progress(EpubProgress("download",received,chaptersDone = completed,chaptersTotal = chapters.size))
                    } catch (e: CancellationException) { throw e }
                    catch (e: EpubFailure) {
                        cache.discardPartial(job.id)
                        throw e
                    }
                }
                staged.addAll(verified.map { requireNotNull(it) })
                progress(EpubProgress("audio_cover", received, chaptersDone = chapters.size, chaptersTotal = chapters.size))
                val cover = sourceArtwork(root,job)
                progress(EpubProgress("audio_metadata", received, chaptersDone = chapters.size, chaptersTotal = chapters.size))
                ctx.ensureActive()
                val tags = AudioMetadata.write(YandexBookMetadata.audio(root,uid,job.title),File(cache.partialFile(job.id).parentFile,"metadata.json"))
                ctx.ensureActive()
                val tagData = JSONObject(tags.readText())
                // The only new artwork is the already normalized provider cover.
                val artwork = cover?.takeIf { it.length() in 4..AudioTags.MAX_ARTWORK.toLong() }
                    ?.readBytes()?.takeIf(AudioTags::supportsArtwork)
                if (nero != null) {
                    val directory = File(cache.partialFile(job.id).parentFile, "merged")
                    try {
                        val fields = AudioTags.fields(tagData, job.title, 1, 1).copy(artwork = artwork)
                        val result = AudioProfileProcessor(cache, mp3Native).splitNeroChapters(
                            staged.single(), nero, directory, fields, progress
                        ) { file, check -> validateAudio(file, "mp3", check) }
                        progress(EpubProgress("audio_metadata", received, chaptersDone = result.files.size,
                            chaptersTotal = result.files.size, currentChapter = result.files.size))
                        if (nero.m4aChapterBitrate != null) result.files.forEach { file ->
                            validateAudio(file, "m4a") { ctx.ensureActive() }
                        }
                        progress(EpubProgress("save", received, chaptersDone = result.files.size,
                            chaptersTotal = result.files.size))
                        ctx.ensureActive()
                        return@withContext storage.saveAudioFolder(folder, path, result.files, cover, tags,
                            jobId = job.id, chapterTitles = result.chapterTitles) { ctx.ensureActive() }
                    } finally { directory.deleteRecursively() }
                }
                val taggedDir = File(cache.partialFile(job.id).parentFile,"tagged")
                if (!taggedDir.mkdir()) throw EpubFailure("audio_metadata")
                val mergeDir = File(taggedDir.parentFile,"merged")
                try {
                    val outputMode = AudioSaveMode.fromStored(job.mergeAudio,job.audioContainer)
                    var mergeFailed = false
                    var merged = false
                    var mergeProof: AudioMerge.Proof? = null
                    var sources: List<File> = staged
                    if (outputMode.transcodes) {
                        val encoding = Mp3Encoding.fromStored(job.audioEncoding) ?: throw EpubFailure("audio_transcode")
                        if (!mp3Native) throw EpubFailure("audio_transcode")
                        val groups = if (outputMode.merge) listOf(staged.toList()) else staged.map { listOf(it) }
                        val groupKeys = if (outputMode.merge) listOf(keys) else keys.map { listOf(it) }
                        val outputLimit = Long.MAX_VALUE
                        val units = staged.size * 1000L
                        val outputNames = groups.indices.map { AudioOutput.chapterName(it+1,groups.size,"mp3") }
                        val started = android.os.SystemClock.elapsedRealtime()
                        progress(EpubProgress("audio_transcode",received,chaptersDone=chapters.size,
                            chaptersTotal=chapters.size,chapterBytes=0,chapterTotalBytes=units,transcodeStartedAtMs=started))
                        // Validate all candidates first so holes in the cache do not
                        // reset overall progress or force later good chapters to repeat.
                        val checkpointKeys = groups.mapIndexed { i, group ->
                            cache.transcodeIdentity(job.id,owner,outputMode,encoding,chapters.size,i,group,groupKeys[i]) { ctx.ensureActive() }
                        }
                        val ready = arrayOfNulls<File>(groups.size)
                        var encodedBytes = 0L
                        var reused = 0
                        for (i in groups.indices) {
                            ctx.ensureActive()
                            val hit = cache.loadTranscoded(job.id,outputNames[i],checkpointKeys[i],outputLimit) { ctx.ensureActive() } ?: continue
                            ready[i] = hit
                            encodedBytes = TransferBytes.add(encodedBytes,hit.length())
                            reused += groups[i].size
                            Log.i("BookFetchAudio","Reused MP3 checkpoint " + (i+1) + "/" + groups.size)
                        }
                        var processed = reused * 1000L
                        val encodeStarted = android.os.SystemClock.elapsedRealtime()
                        suspend fun report(chapter: Int?, part: Int?, decodedMs: Long?, done: Long) {
                            progress(EpubProgress("audio_transcode",received,chaptersDone=chapters.size,
                                chaptersTotal=chapters.size,chapterBytes=done,chapterTotalBytes=units,
                                currentChapter=chapter,transcodeChapterPermille=part,transcodeStartedAtMs=encodeStarted,
                                transcodeAudioMs=decodedMs,transcodeReusedChapters=reused))
                        }
                        report(null,null,null,processed)
                        for (i in groups.indices) {
                            if (ready[i] != null) continue
                            ctx.ensureActive()
                            val group = groups[i]
                            val limit = Long.MAX_VALUE-encodedBytes
                            if (limit <= 0) throw EpubFailure("audio_transcode_limit")
                            val temp = cache.transcodeTemporary(job.id,outputNames[i])
                            var decodedMs = 0L
                            try {
                                Mp3Transcoder.convert(group,temp,encoding,limit,
                                    progress = { part ->
                                        decodedMs = part.decodedMs
                                        // Do not count the last chapter as finished until
                                        // validation and durable checkpoint commit succeed.
                                        val done = part.unitsDone.coerceAtMost(group.size*1000L-1)
                                        val chapter = if (outputMode.merge) part.chapterIndex+1 else i+1
                                        report(chapter,if (part.unitsDone == group.size*1000L) 999 else part.permille,
                                            part.decodedMs,processed+done)
                                    }) { ctx.ensureActive() }
                                validateAudio(temp,"mp3") { ctx.ensureActive() }
                                val target = cache.commitTranscoded(job.id,outputNames[i],checkpointKeys[i],temp,limit) { ctx.ensureActive() }
                                ready[i] = target
                                processed += group.size * 1000L
                                encodedBytes = TransferBytes.add(encodedBytes,target.length())
                                report(if (outputMode.merge) chapters.size else i+1,1000,decodedMs,processed)
                            } finally { temp.delete() }
                        }
                        if (reused == chapters.size) report(chapters.size,1000,null,units)
                        sources = ready.map { requireNotNull(it) }
                        merged = outputMode.merge
                    } else if (job.mergeAudio) {
                        progress(EpubProgress("audio_merge", received, chaptersDone = chapters.size, chaptersTotal = chapters.size,
                            chapterBytes = 0, chapterTotalBytes = chapters.size.toLong()))
                        if (!mergeDir.mkdir()) throw EpubFailure("audio_metadata")
                        val combined = File(mergeDir,"01.m4a")
                        mergeProof = AudioMerge.combine(staged,combined, progress = { stage, done, total ->
                            progress(EpubProgress(stage, received, chaptersDone = chapters.size, chaptersTotal = chapters.size,
                                chapterBytes = done, chapterTotalBytes = total))
                        }) { ctx.ensureActive() }
                        merged = mergeProof != null
                        if (merged) sources = listOf(combined) else mergeFailed = true
                    }
                    val chapterTableRequested = merged && outputMode == AudioSaveMode.M4B
                    val embeddedChapters = if (chapterTableRequested) {
                        val proof = requireNotNull(mergeProof)
                        AudioTags.chapterMarkers(proof.chapterStartsUs,chapters.map { it.title },
                            AudioMerge.timeUs(proof.samples,proof.rate))
                    } else emptyList()
                    var outputBytes = TransferBytes.sum(sources.map { it.length() })
                    val skipped = linkedMapOf<String, Pair<Int, Int>>()
                    val outputs = sources.mapIndexed { i, source ->
                        ctx.ensureActive()
                        val target = File(taggedDir,source.name)
                        progress(EpubProgress("audio_metadata", received, chaptersDone = chapters.size,
                            chaptersTotal = chapters.size, currentChapter = i+1))
                        val fields = AudioTags.fields(tagData,if (merged) tagData.optString("book_title").ifBlank { job.title } else chapters[i].title,i+1,sources.size)
                            .copy(audiobookContainer = chapterTableRequested,
                                chapters = embeddedChapters.orEmpty())
                        fun record(reason: String) {
                            val old = skipped[reason]
                            skipped[reason] = ((old?.first ?: 0) + 1) to (old?.second ?: i+1)
                            Log.w("BookFetchAudio", "Tagging warning chapter " + (i+1) + "/" + chapters.size + " (" + source.extension + "): " + reason)
                        }
                        suspend fun attempt(jpeg: ByteArray?): String? {
                            var reason = "structure"
                            val written = try {
                                AudioTags.write(source,target,fields.copy(artwork = jpeg),
                                    onUnsupported = { reason = it }) { ctx.ensureActive() }
                            } catch (e: CancellationException) { throw e }
                            catch (_: IOException) { throw EpubFailure("audio_metadata") }
                            val next = runCatching { TransferBytes.add(outputBytes-source.length(),target.length()) }.getOrNull()
                            return when {
                                !written -> reason
                                target.length() <= 0 -> "validation"
                                next == null -> "book_limit"
                                else -> try {
                                    val proof = mergeProof
                                    // Fast path checks the tagged file's actual encoded sample
                                    // bytes, count, layout and timestamps against the merge proof.
                                    if (merged && proof != null && proof.fast) {
                                        if (!AudioMerge.verifyTagged(target,proof) { ctx.ensureActive() })
                                            throw EpubFailure("audio_invalid")
                                    } else validateAudio(target,source.extension) { ctx.ensureActive() }
                                    null
                                } catch (e: CancellationException) { throw e }
                                catch (e: EpubFailure) {
                                    if (e.code == "protected") "validation_protected" else "validation"
                                }
                            }
                        }
                        var failure = attempt(artwork)
                        var coverSkipped = cover != null && artwork == null
                        if (failure != null && artwork != null) {
                            // If cover insertion fails, keep the textual tags and
                            // duration repair whenever the coverless output validates.
                            if (target.exists() && !target.delete()) throw EpubFailure("audio_metadata")
                            failure = attempt(null)
                            coverSkipped = true
                        }
                        if (failure == null) {
                            // Do not discard a valid tagged file solely because Android's
                            // metadata reader cannot see the tags. Surface that distinction.
                            val textWarning = if (merged) MergedTagReadback.warning(target,fields) { ctx.ensureActive() } else null
                            if (chapterTableRequested && embeddedChapters == null) record("merged_chapters_limit")
                            else if (textWarning != null) record(textWarning)
                            else if (coverSkipped) record("cover_skipped")
                            outputBytes = TransferBytes.add(outputBytes-source.length(),target.length())
                            target
                        } else {
                            target.delete()
                            record(failure)
                            if (outputMode.transcodes) validateAudio(source,"mp3") { ctx.ensureActive() }
                            source
                        }
                    }
                    ctx.ensureActive()
                    progress(EpubProgress("save", received, chaptersDone = chapters.size, chaptersTotal = chapters.size))
                    val warning = if (skipped.isEmpty()) null else AudioTagDiagnostics.encode(sources.size,skipped)
                    // Rename only the verified ordinary MP4 output, within its
                    // private staging directory. Never rename an original chapter
                    // or label a separate-chapter fallback as an M4B.
                    val published = if (merged && outputMode == AudioSaveMode.M4B)
                        listOf(AudioOutput.asM4b(outputs.single())) else outputs
                    storage.saveAudioFolder(folder, path, published, cover, tags, merged = merged,
                        jobId = job.id, warning = if (mergeFailed) "audio_merge_skipped|" + warning.orEmpty() else warning,
                        chapterTitles=if(merged) emptyList() else chapters.map { it.title }) { ctx.ensureActive() }
                } finally { taggedDir.deleteRecursively(); mergeDir.deleteRecursively() }
            } catch (e: CancellationException) { throw e }
            catch (e: EpubFailure) { ctx.ensureActive(); throw e }
            catch (_: IOException) { ctx.ensureActive(); throw EpubFailure("network") }
            catch (_: Exception) { ctx.ensureActive(); throw EpubFailure("audio_invalid") }
        }
}
