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

    fun <T> at(phase: String, action: () -> T): T = try { action() }
    catch (e: CatalogFailure) {
        if (e.code in setOf("unavailable", "invalid")) throw CatalogFailure(phase)
        throw e
    }
}
