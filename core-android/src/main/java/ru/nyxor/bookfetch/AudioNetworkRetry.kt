package ru.nyxor.bookfetch

import java.io.EOFException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Bounded retries of transient transport failures only. Never retry access denial,
 * invalid media, protection, or local storage/cache failures as network failures. */
fun retryableAudioNetwork(error: Exception): Boolean = when (error) {
    is EpubFailure -> error.code == "network"
    is UnknownHostException, is SocketException, is InterruptedIOException, is EOFException -> true
    else -> false
}

suspend fun <T> retryAudioNetwork(
    onRetry: suspend (Int) -> Unit = {},
    wait: suspend (Long) -> Unit = { delay(it) },
    action: suspend () -> T
): T {
    val delays = listOf(5000L, 15000L, 30000L)
    for (attempt in 0..delays.size) {
        currentCoroutineContext().ensureActive()
        try {
            return action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (!retryableAudioNetwork(e) || attempt == delays.size) throw e
            onRetry(attempt + 1)
            wait(delays[attempt])
        }
    }
    error("Unreachable retry state")
}

/** Metadata requests do not touch files. An IOException here is transport
 * failure; keep explicit provider failures and cancellation unchanged. */
suspend fun <T> retryAudioMetadata(
    onRetry: suspend (Int) -> Unit = {},
    wait: suspend (Long) -> Unit = { delay(it) },
    action: suspend () -> T
): T = retryAudioNetwork(onRetry,wait) {
    try { action() }
    catch (e: EpubFailure) { throw e }
    catch (e: java.io.IOException) { currentCoroutineContext().ensureActive(); throw EpubFailure("network") }
}
