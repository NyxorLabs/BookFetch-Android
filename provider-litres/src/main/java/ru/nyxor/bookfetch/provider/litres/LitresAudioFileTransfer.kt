package ru.nyxor.bookfetch.provider.litres

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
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
import ru.nyxor.bookfetch.PartialTransfer
import ru.nyxor.bookfetch.ResumeProtocol
import ru.nyxor.bookfetch.TransferBytes
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.litres.FoundationAudioDiagnostics.ValidationIssue

/** Provider-local transfer of a fresh, explicitly issued original export URL.
 * Only completed, length-checked and media-validated chapters enter the shared cache.
 * Never forward Foundation credentials or follow redirects. Resume only an exact
 * range with the same strong ETag and original manifest size; otherwise restart.
 * A full original M4B may be larger than its catalog size (e.g. container
 * metadata). In that case accept only the exact HTTP length, from byte zero,
 * and commit only after the same media validation. Never append that variant.
 */
internal class LitresAudioFileTransfer(
    private val cache: AudioChapterCache,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    suspend fun fetch(jobId: String, bookId: String, chapter: FoundationAudioChapter,
        grant: FoundationAudioResult, cacheName: String, identity: String,
        progress: suspend (Long, Long) -> Unit): File = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        if (grant.chapters.singleOrNull { it.id == chapter.id } != chapter)
            throw EpubFailure("audio_invalid")
        val supplied = grant.url ?: throw EpubFailure("unavailable")
        val url = try {
            FoundationAudioExport.link(JSONObject().put("link", supplied.toString()), bookId, chapter)
        } catch (e: CatalogFailure) { throw EpubFailure(e.code) }
        var saved = cache.loadPartial(jobId,cacheName,identity)
        if (saved != null && saved.total != chapter.bytes) {
            cache.discardPartial(jobId)
            saved = null
        }
        try {
            // At most one clean fallback for a stale/unsupported range. The
            // original authorized URL is not modified and explicit denials stop.
            repeat(2) {
                ctx.ensureActive()
                val part = saved
                val request = Request.Builder().url(url)
                    .header("Accept", when (chapter.mime) {
                        "application/zip" -> "application/zip, application/x-zip-compressed, application/octet-stream"
                        "audio/m4b" -> "audio/m4b, audio/mp4, application/octet-stream"
                        else -> "audio/mpeg, application/octet-stream"
                    })
                    .header("Accept-Encoding", "identity")
                    .header("User-Agent", "BookFetch-Android/1.0")
                    .apply {
                        if (part != null) {
                            header("Range","bytes=" + part.bytes + "-")
                            header("If-Range",part.etag)
                        }
                    }.build()
                val call = http.newCall(request)
                var transferLength = chapter.bytes
                val finished = coroutineScope {
                    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                        try { awaitCancellation() } finally { call.cancel() }
                    }
                    var headersReceived = false
                    try {
                        call.execute().use { response ->
                            ctx.ensureActive()
                            headersReceived = true
                            val diagnostic: (ValidationIssue) -> Unit = { issue ->
                                if (chapter.mime == "audio/m4b")
                                    Log.w(FoundationAudioDiagnostics.TRANSFER_TAG,
                                        FoundationAudioDiagnostics.validationMessage(issue))
                            }
                            if(chapter.mime == "audio/m4b") {
                                Log.i(FoundationAudioDiagnostics.TRANSFER_TAG,
                                    FoundationAudioDiagnostics.transferHttpMessage(response.code))
                                Log.i(FoundationAudioDiagnostics.TRANSFER_TAG,
                                    FoundationAudioDiagnostics.responseMetadataMessage(
                                        response.body?.contentType()?.toString()?.substringBefore(';'),
                                        response.header("Content-Encoding"), chapter.bytes,
                                        response.body?.contentLength(),
                                        response.header("Content-Range") != null, part?.bytes ?: 0L))
                            }
                            val plan = responsePlan(response,chapter.bytes,chapter.mime,part,diagnostic)
                            if (plan.disposition == ResponseDisposition.RESTART) return@use false
                            transferLength = plan.total
                            val adjusted = transferLength != chapter.bytes
                            if (adjusted) Log.i(FoundationAudioDiagnostics.TRANSFER_TAG,
                                "format=m4b phase=length_adjustment manifest_bytes=${chapter.bytes} transfer_bytes=$transferLength")
                            val append = plan.disposition == ResponseDisposition.APPEND
                            val offset = if (append) requireNotNull(part).bytes else 0L
                            val file = if (append) cache.partialFile(jobId)
                                else cache.beginPartial(jobId,cacheName,identity,
                                    if (adjusted) null else response.header("ETag"),transferLength)
                            if (file.length() != offset) throw EpubFailure("audio_cache")
                            TransferBytes.requireSpace(file,transferLength-offset)
                            val body = response.body ?: throw EpubFailure("audio_invalid")
                            var last = 0L
                            progress(offset,transferLength)
                            try {
                                FileOutputStream(file,append).use { output ->
                                    try {
                                        body.byteStream().use { input ->
                                            copyExact(input,output,transferLength-offset,{ ctx.ensureActive() },diagnostic) { done ->
                                                val absolute = offset+done
                                                val now = SystemClock.elapsedRealtime()
                                                if (absolute == transferLength || now-last >= 250) {
                                                    progress(absolute,transferLength)
                                                    last = now
                                                }
                                            }
                                        }
                                    } finally { output.fd.sync() }
                                }
                            } catch (e: IOException) {
                                throw FoundationAudioDiagnostics.preserveTransferFailure(e,"audio_cache")
                            }
                            true
                        }
                    } catch (e: IOException) {
                        ctx.ensureActive()
                        if(chapter.mime == "audio/m4b")
                            Log.w(FoundationAudioDiagnostics.TRANSFER_TAG,
                                if(e is EpubFailure)
                                    FoundationAudioDiagnostics.transferFailureMessage(e.code,headersReceived)
                                else FoundationAudioDiagnostics.transferIoMessage(e,headersReceived))
                        throw FoundationAudioDiagnostics.preserveTransferFailure(e,"network")
                    } finally { watcher.cancel() }
                }
                if (!finished) {
                    cache.discardPartial(jobId)
                    saved = null
                } else {
                    val file = cache.partialFile(jobId)
                    ctx.ensureActive()
                    if (file.length() != transferLength || !acceptsVerifiedLength(chapter,transferLength))
                        throw EpubFailure("audio_invalid")
                    when (chapter.mime) {
                        "application/zip" -> LitresAudioZip.verify(file) { ctx.ensureActive() }
                        "audio/m4b" -> verifyM4b(file) { ctx.ensureActive() }
                        else -> verifyMp3(file) { ctx.ensureActive() }
                    }
                    val verified = cache.commit(jobId,cacheName,identity,file) { ctx.ensureActive() }
                    cache.discardPartial(jobId)
                    return@withContext verified
                }
            }
            throw EpubFailure("audio_invalid")
        } catch (e: CancellationException) {
            // Only a prefix with an exact stored validator is reusable later.
            throw e
        } catch (e: EpubFailure) {
            if (e.code !in setOf("network","rate","storage_full")) cache.discardPartial(jobId)
            throw e
        }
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

    internal enum class ResponseDisposition { FULL, APPEND, RESTART }

    internal data class ResponsePlan(val disposition: ResponseDisposition, val total: Long)

    companion object {
        // Only a verified/cache-hashed original M4B can exceed its manifest
        // size. Smaller files are not treated as a compatibility case.
        internal fun acceptsVerifiedLength(chapter: FoundationAudioChapter, actual: Long): Boolean =
            chapter.bytes > 0 && (actual == chapter.bytes ||
                (chapter.mime == "audio/m4b" && actual > chapter.bytes))

        internal fun responsePlan(response: Response, expected: Long, sourceMime: String,
            part: PartialTransfer?, onInvalid: (ValidationIssue) -> Unit = {}): ResponsePlan {
            val body = response.body
            val declared = body?.contentLength() ?: -1L
            val mime = body?.contentType()?.toString()?.substringBefore(';')
            // Only a complete, explicitly issued M4B response with a known
            // larger length qualifies. The existing status, type, encoding
            // and Content-Range checks still run. A 200 after Range replaces
            // the prefix; a 206 must still match the original manifest/ETag.
            val total = if (expected > 0 && response.code == 200 &&
                sourceMime == "audio/m4b" && mime in setOf("audio/m4b","audio/mp4") &&
                declared > expected) declared else expected
            val disposition = responseDisposition(response,total,sourceMime,part,onInvalid)
            return ResponsePlan(disposition,total)
        }

        internal fun responseDisposition(response: Response, expected: Long, sourceMime: String,
            part: PartialTransfer?, onInvalid: (ValidationIssue) -> Unit = {}): ResponseDisposition {
            if (part != null && response.code == 416) return ResponseDisposition.RESTART
            if (part != null && response.code == 206) {
                if (part.total != expected || !ResumeProtocol.validRange(part,response.header("ETag"),
                        response.header("Content-Range"),response.body?.contentLength() ?: -2L))
                    return ResponseDisposition.RESTART
                validateBody(response,expected-part.bytes,sourceMime,onInvalid)
                return ResponseDisposition.APPEND
            }
            checkResponse(response,expected,sourceMime,onInvalid)
            return ResponseDisposition.FULL
        }

        internal fun checkResponse(response: Response, expected: Long, sourceMime: String = "audio/mpeg",
            onInvalid: (ValidationIssue) -> Unit = {}) {
            if (response.code != 200) throw EpubFailure(when (response.code) {
                401, 403 -> "auth"
                404 -> "unavailable"
                429 -> "rate"
                408, in 500..599 -> "network"
                in 300..399 -> "audio_origin"
                else -> "audio_invalid"
            })
            if (response.header("Content-Range") != null)
                invalid(ValidationIssue.UNEXPECTED_CONTENT_RANGE,onInvalid)
            validateBody(response,expected,sourceMime,onInvalid)
        }

        private fun invalid(issue: ValidationIssue, onInvalid: (ValidationIssue) -> Unit): Nothing {
            onInvalid(issue)
            throw EpubFailure("audio_invalid")
        }

        private fun validateBody(response: Response, expected: Long, sourceMime: String,
            onInvalid: (ValidationIssue) -> Unit) {
            if (expected <= 0) invalid(ValidationIssue.INVALID_EXPECTED_LENGTH,onInvalid)
            if (!response.header("Content-Encoding", "identity").equals("identity", true))
                invalid(ValidationIssue.CONTENT_ENCODING,onInvalid)
            val body = response.body ?: invalid(ValidationIssue.MISSING_BODY,onInvalid)
            val mime = body.contentType()?.toString()?.substringBefore(';')
            val permitted = when (sourceMime) {
                "application/zip" -> setOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                "audio/mpeg" -> setOf("audio/mpeg", "application/octet-stream")
                "audio/m4b" -> setOf("audio/m4b", "audio/mp4", "video/mp4", "application/octet-stream")
                else -> emptySet()
            }
            if (mime !in permitted)
                invalid(ValidationIssue.CONTENT_TYPE,onInvalid)
            if (body.contentLength() >= 0 && body.contentLength() != expected)
                invalid(ValidationIssue.CONTENT_LENGTH,onInvalid)
        }

        internal suspend fun copyExact(input: InputStream, output: OutputStream, expected: Long,
            check: () -> Unit, onInvalid: (ValidationIssue) -> Unit = {},
            progress: suspend (Long) -> Unit) {
            if (expected <= 0) invalid(ValidationIssue.INVALID_EXPECTED_LENGTH,onInvalid)
            val buffer = ByteArray(65536)
            var done = 0L
            while (true) {
                check()
                val count = try { input.read(buffer) }
                catch (_: IOException) { check(); throw EpubFailure("network") }
                if (count < 0) break
                if (count == 0) continue
                if (count.toLong() > expected - done) invalid(ValidationIssue.BODY_OVERFLOW,onInvalid)
                output.write(buffer, 0, count)
                done += count
                progress(done)
            }
            if (done != expected) {
                onInvalid(ValidationIssue.BODY_SHORT)
                throw EpubFailure("network")
            }
            check()
        }
    }
}
