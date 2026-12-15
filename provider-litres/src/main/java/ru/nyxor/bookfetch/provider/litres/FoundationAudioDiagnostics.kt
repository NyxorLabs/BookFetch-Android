package ru.nyxor.bookfetch.provider.litres

import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.EpubFailure
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException

/** Stable phase codes only: no raw server response, credentials or URLs. */
internal object FoundationAudioDiagnostics {
    const val TRANSFER_TAG = "BookFetchLitresAudio"

    /** Fixed diagnostic categories only. Never include exception.message,
     * causes, stack traces, request URLs, headers, IDs or response bodies. */
    /** EpubFailure is itself an IOException. Preserve explicit denial,
     * rate-limit, validation and storage codes instead of converting them
     * into a generic network failure (which can trigger unwanted retries). */
    fun preserveTransferFailure(error: IOException, fallback: String): EpubFailure =
        if(error is EpubFailure) error else EpubFailure(fallback)

    fun transferIoCategory(error: IOException): String = when(error) {
        is UnknownHostException -> "dns"
        is SSLException -> "tls"
        is SocketTimeoutException -> "timeout"
        is NoRouteToHostException -> "route"
        is ConnectException -> "connect"
        is ProtocolException -> "protocol"
        is EOFException -> "eof"
        is InterruptedIOException -> "interrupted_io"
        else -> "io"
    }

    fun transferHttpMessage(status: Int): String =
        "format=m4b phase=response http=" + (if(status in 100..599) status.toString() else "unknown")

    fun transferIoMessage(error: IOException, headersReceived: Boolean): String =
        "format=m4b phase=" + (if(headersReceived) "body" else "connect") +
            " failure=" + transferIoCategory(error)

    fun transferFailureMessage(code: String, headersReceived: Boolean): String =
        "format=m4b phase=" + (if(headersReceived) "response_or_body" else "connect") +
            " result=" + when(code) {
                "network","auth","rate","unavailable","audio_origin","audio_invalid",
                "audio_cache","storage_full","protected" -> code
                else -> "other"
            }

    enum class ValidationIssue {
        UNEXPECTED_CONTENT_RANGE, INVALID_EXPECTED_LENGTH, CONTENT_ENCODING,
        MISSING_BODY, CONTENT_TYPE, CONTENT_LENGTH, BODY_OVERFLOW, BODY_SHORT
    }

    /** Only allowlisted MIME/encoding labels and numeric byte counts.
     * Unrecognized header values, including parameters, never enter logs. */
    fun responseMetadataMessage(mime: String?, encoding: String?, expected: Long,
        declared: Long?, hasRange: Boolean, offset: Long): String {
        val normalized = mime?.lowercase(Locale.ROOT)
        val type = when(normalized) {
            null -> "missing"
            "audio/m4b","audio/mp4","video/mp4","application/octet-stream",
            "audio/x-m4b","audio/x-m4a","audio/m4a","audio/x-mp4",
            "application/mp4","application/x-m4b","binary/octet-stream",
            "audio/mpeg","application/zip","application/json","text/html","text/plain" -> normalized
            else -> "other"
        }
        val coding = when(encoding?.lowercase(Locale.ROOT)) {
            null -> "missing"
            "identity" -> "identity"
            "gzip" -> "gzip"
            "deflate" -> "deflate"
            "br" -> "br"
            else -> "other"
        }
        return "format=m4b phase=metadata mime=$type mime_case_variant=" +
            (mime != null && mime != normalized) + " encoding=$coding expected_bytes=$expected" +
            " declared_bytes=" + (declared?.toString() ?: "missing") +
            " content_range=$hasRange offset_bytes=$offset"
    }

    fun validationMessage(issue: ValidationIssue): String =
        "format=m4b phase=validation reason=" + issue.name.lowercase(Locale.ROOT)

    fun <T> at(phase: String, action: () -> T): T = try { action() }
    catch (e: CatalogFailure) {
        if (e.code in setOf("unavailable", "invalid")) throw CatalogFailure(phase)
        throw e
    }
}
