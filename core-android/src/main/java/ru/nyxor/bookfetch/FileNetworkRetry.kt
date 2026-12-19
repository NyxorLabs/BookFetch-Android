package ru.nyxor.bookfetch

import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

fun transientFileStatus(code: Int) = code in setOf(408,500,502,503,504)

// Wrap only the connection and response reads. File operations, progress
// persistence, validation and publication must stay outside this boundary.
inline fun <T> fileTransport(block: () -> T): T = try {
    block()
} catch (e: EpubFailure) {
    throw e
} catch (_: SSLException) {
    throw EpubFailure("unavailable")
} catch (_: IOException) {
    throw EpubFailure("network")
}

suspend fun <T> retryFileNetwork(
    onRetry: suspend () -> Unit,
    wait: suspend (Long) -> Unit = { delay(it) },
    attempt: suspend () -> T
): T {
    val backoff = longArrayOf(5000,15000,30000)
    var retries = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            return attempt()
        } catch (e: EpubFailure) {
            currentCoroutineContext().ensureActive()
            if (e.code != "network" || retries == backoff.size) throw e
            onRetry()
            wait(backoff[retries++])
        }
    }
}
