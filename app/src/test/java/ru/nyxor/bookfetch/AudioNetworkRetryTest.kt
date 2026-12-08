package ru.nyxor.bookfetch

import java.net.SocketTimeoutException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AudioNetworkRetryTest {
    @Test fun recoversTransientFailureWithoutRestartingBook() = runBlocking {
        var attempts = 0
        val waits = mutableListOf<Long>()
        val retries = mutableListOf<Int>()
        val result = retryAudioNetwork(onRetry = { retries.add(it) }, wait = { waits.add(it) }) {
            if (++attempts < 3) throw SocketTimeoutException()
            "chapter"
        }
        assertEquals("chapter",result)
        assertEquals(listOf(1,2),retries)
        assertEquals(listOf(5000L,15000L),waits)
    }

    @Test fun metadataTransportFailuresRetryWithoutRepeatingCompletedRequests() = runBlocking {
        var attempts=0
        val waits=mutableListOf<Long>()
        val result=retryAudioMetadata(wait={waits.add(it)}) {
            if(++attempts<3) throw IOException("synthetic transport")
            "metadata"
        }
        assertEquals("metadata",result)
        assertEquals(3,attempts)
        assertEquals(listOf(5000L,15000L),waits)
        for(code in listOf("books_401","books_403","protected","audio_limit","rate")) {
            var count=0
            try {
                retryAudioMetadata(wait={}) { count++; throw EpubFailure(code) }
                fail("Expected provider failure")
            } catch(e:EpubFailure) { assertEquals(code,e.code) }
            assertEquals(1,count)
        }
    }

    @Test fun stopsAfterBoundedRetries() = runBlocking {
        var attempts = 0
        try {
            retryAudioNetwork(wait = {}) { attempts++; throw EpubFailure("network") }
            fail("Expected network error")
        } catch (e: EpubFailure) {
            assertEquals("network",e.code)
        }
        assertEquals(4,attempts)
    }

    @Test fun accessDenialAndCancellationAreNotRetried() = runBlocking {
        for (error in listOf(EpubFailure("books_403"),EpubFailure("protected"),
            EpubFailure("audio_cache"),IOException("disk"),CancellationException())) {
            var attempts = 0
            try {
                retryAudioNetwork(wait = {}) { attempts++; throw error }
                fail("Expected original failure")
            } catch (e: Exception) {
                assertSame(error,e)
            }
            assertEquals(1,attempts)
        }
    }
}
