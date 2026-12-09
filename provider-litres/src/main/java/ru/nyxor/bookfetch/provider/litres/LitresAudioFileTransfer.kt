package ru.nyxor.bookfetch.provider.litres

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import ru.nyxor.bookfetch.AudioChapterCache
import ru.nyxor.bookfetch.EpubFailure
import ru.nyxor.bookfetch.provider.CatalogFailure

/** Provider-local transfer of a fresh, explicitly issued original export URL.
 * Only completed, length-checked and media-validated chapters enter the shared cache.
 * Never forward Foundation credentials or follow redirects. An interrupted chapter
 * restarts from byte zero; completed chapters are reusable by the orchestration layer.
 */
internal class LitresAudioFileTransfer(private val cache: AudioChapterCache) {
    private val http = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun fetch(jobId: String, bookId: String, chapter: FoundationAudioChapter,
        grant: FoundationAudioResult, cacheName: String, identity: String,
        progress: suspend (Long) -> Unit): File = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        if (grant.chapters.singleOrNull { it.id == chapter.id } != chapter)
            throw EpubFailure("audio_invalid")
        val supplied = grant.url ?: throw EpubFailure("unavailable")
        val url = try {
            FoundationAudioExport.link(JSONObject().put("link", supplied.toString()), bookId, chapter)
        } catch (e: CatalogFailure) { throw EpubFailure(e.code) }
        val tmp = cache.temporary(jobId)
        try {
            if (tmp.usableSpace < chapter.bytes) throw EpubFailure("space")
            val call = http.newCall(Request.Builder().url(url)
                .header("Accept", when (chapter.mime) {
                    "application/zip" -> "application/zip, application/x-zip-compressed, application/octet-stream"
                    "audio/m4b" -> "audio/m4b, audio/mp4, application/octet-stream"
                    else -> "audio/mpeg, application/octet-stream"
                })
                .header("Accept-Encoding", "identity")
                .header("User-Agent", "BookFetch-Android/1.0")
                .build())
            coroutineScope {
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { call.cancel() }
                }
                try {
                    call.execute().use { response ->
                        checkResponse(response, chapter.bytes, chapter.mime)
                        val body = response.body ?: throw EpubFailure("audio_invalid")
                        var last = 0L
                        FileOutputStream(tmp).use { output ->
                            body.byteStream().use { input ->
                                copyExact(input, output, chapter.bytes, { ctx.ensureActive() }) { done ->
                                    val now = SystemClock.elapsedRealtime()
                                    if (done == chapter.bytes || now - last >= 250) {
                                        progress(done)
                                        last = now
                                    }
                                }
                            }
                            output.fd.sync()
                        }
                    }
                } catch (_: IOException) {
                    ctx.ensureActive()
                    throw EpubFailure("network")
                } finally { watcher.cancel() }
            }
            ctx.ensureActive()
            if (tmp.length() != chapter.bytes) throw EpubFailure("audio_invalid")
            when (chapter.mime) {
                "application/zip" -> LitresAudioZip.verify(tmp) { ctx.ensureActive() }
                "audio/m4b" -> verifyM4b(tmp) { ctx.ensureActive() }
                else -> verifyMp3(tmp) { ctx.ensureActive() }
            }
            cache.commit(jobId, cacheName, identity, tmp) { ctx.ensureActive() }
        } finally { tmp.delete() }
    }

    internal fun verifyMp3(file: File, check: () -> Unit) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            if (extractor.drmInitData != null) throw EpubFailure("protected")
            if (extractor.trackCount != 1 ||
                extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME) != "audio/mpeg")
                throw EpubFailure("audio_invalid")
            if (extractor.getCasInfo(0) != null) throw EpubFailure("protected")
            extractor.selectTrack(0)
            if (extractor.sampleTrackIndex != 0) throw EpubFailure("audio_invalid")
            do {
                check()
                if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0)
                    throw EpubFailure("protected")
            } while (extractor.advance())
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { throw e }
        catch (_: Exception) { throw EpubFailure("audio_invalid") }
        finally { extractor.release() }
    }

    /** Validate the original AAC sample stream without touching embedded chapter or cover atoms.
     * MediaExtractor inspection is not a full PCM decode. */
    internal fun verifyM4b(file: File, check: () -> Unit) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            if (extractor.drmInitData != null) throw EpubFailure("protected")
            val audio = (0 until extractor.trackCount).filter {
                if (extractor.getCasInfo(it) != null) throw EpubFailure("protected")
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            val track = audio.singleOrNull() ?: throw EpubFailure("audio_invalid")
            val format = extractor.getTrackFormat(track)
            if (format.getString(MediaFormat.KEY_MIME) != "audio/mp4a-latm" ||
                !format.containsKey(MediaFormat.KEY_DURATION) ||
                format.getLong(MediaFormat.KEY_DURATION) <= 0 ||
                !format.containsKey(MediaFormat.KEY_SAMPLE_RATE) ||
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE) <= 0 ||
                !format.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ||
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) <= 0)
                throw EpubFailure("audio_invalid")
            extractor.selectTrack(track)
            if (extractor.sampleTrackIndex != track) throw EpubFailure("audio_invalid")
            do {
                check()
                if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0)
                    throw EpubFailure("protected")
                if (extractor.sampleSize <= 0) throw EpubFailure("audio_invalid")
            } while (extractor.advance())
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { throw e }
        catch (_: Exception) { throw EpubFailure("audio_invalid") }
        finally { extractor.release() }
    }

    companion object {
        internal fun checkResponse(response: Response, expected: Long, sourceMime: String = "audio/mpeg") {
            if (response.code != 200) throw EpubFailure(when (response.code) {
                401, 403 -> "auth"
                404 -> "unavailable"
                429 -> "rate"
                408, in 500..599 -> "network"
                in 300..399 -> "audio_origin"
                else -> "audio_invalid"
            })
            if (expected <= 0 ||
                !response.header("Content-Encoding", "identity").equals("identity", true))
                throw EpubFailure("audio_invalid")
            val body = response.body ?: throw EpubFailure("audio_invalid")
            val mime = body.contentType()?.toString()?.substringBefore(';')
            val permitted = when (sourceMime) {
                "application/zip" -> setOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                "audio/mpeg" -> setOf("audio/mpeg", "application/octet-stream")
                "audio/m4b" -> setOf("audio/m4b", "audio/mp4", "video/mp4", "application/octet-stream")
                else -> emptySet()
            }
            if (mime !in permitted)
                throw EpubFailure("audio_invalid")
            if (body.contentLength() >= 0 && body.contentLength() != expected)
                throw EpubFailure("audio_invalid")
        }

        internal suspend fun copyExact(input: InputStream, output: OutputStream, expected: Long,
            check: () -> Unit, progress: suspend (Long) -> Unit) {
            if (expected <= 0) throw EpubFailure("audio_invalid")
            val buffer = ByteArray(65536)
            var done = 0L
            while (true) {
                check()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                if (count.toLong() > expected - done) throw EpubFailure("audio_invalid")
                output.write(buffer, 0, count)
                done += count
                progress(done)
            }
            if (done != expected) throw EpubFailure("network")
            check()
        }
    }
}
