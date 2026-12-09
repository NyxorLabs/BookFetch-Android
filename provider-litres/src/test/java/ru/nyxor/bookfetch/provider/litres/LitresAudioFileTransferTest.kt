package ru.nyxor.bookfetch.provider.litres

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.EpubFailure

class LitresAudioFileTransferTest {
    private fun response(code: Int = 200, mime: String = "audio/mpeg",
        encoding: String = "identity"): Response =
        Response.Builder().request(Request.Builder().url("https://example.invalid/").build())
            .protocol(Protocol.HTTP_1_1).code(code).message("Synthetic")
            .header("Content-Encoding", encoding)
            .body(byteArrayOf(1,2,3).toResponseBody(mime.toMediaType())).build()

    @Test fun validatesResponseBeforeWriting() {
        response().use { LitresAudioFileTransfer.checkResponse(it, 3) }
        for (r in listOf(response(403), response(206), response(302),
            response(mime = "text/html"), response(encoding = "gzip"))) {
            r.use {
                assertThrows(EpubFailure::class.java) {
                    LitresAudioFileTransfer.checkResponse(it, 3)
                }
            }
        }
        response().use {
            assertThrows(EpubFailure::class.java) { LitresAudioFileTransfer.checkResponse(it, 4) }
        }
    }

    @Test fun zipMimeIsAcceptedOnlyForZipSource() {
        response(mime="application/zip").use { LitresAudioFileTransfer.checkResponse(it,3,"application/zip") }
        response(mime="application/x-zip-compressed").use { LitresAudioFileTransfer.checkResponse(it,3,"application/zip") }
        response(mime="application/zip").use {
            assertThrows(EpubFailure::class.java) { LitresAudioFileTransfer.checkResponse(it,3) }
        }
        response(mime="audio/mpeg").use {
            assertThrows(EpubFailure::class.java) { LitresAudioFileTransfer.checkResponse(it,3,"application/zip") }
        }
    }

    @Test fun m4bMimeIsAcceptedOnlyForM4bSource() {
        response(mime="audio/m4b").use { LitresAudioFileTransfer.checkResponse(it,3,"audio/m4b") }
        response(mime="audio/mp4").use { LitresAudioFileTransfer.checkResponse(it,3,"audio/m4b") }
        response(mime="audio/m4b").use {
            assertThrows(EpubFailure::class.java) { LitresAudioFileTransfer.checkResponse(it,3) }
        }
        response(mime="audio/mpeg").use {
            assertThrows(EpubFailure::class.java) { LitresAudioFileTransfer.checkResponse(it,3,"audio/m4b") }
        }
    }

    @Test fun copiesExactBytesAndReportsProgress() = runBlocking {
        val data = ByteArray(150000) { (it % 127).toByte() }
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Long>()
        LitresAudioFileTransfer.copyExact(ByteArrayInputStream(data), output, data.size.toLong(),
            {}) { progress.add(it) }
        assertArrayEquals(data, output.toByteArray())
        assertEquals(data.size.toLong(), progress.last())
        assertTrue(progress.zipWithNext().all { (a,b) -> a < b })
    }

    @Test fun rejectsShortOrOversizedBody() {
        for (size in listOf(2L, 4L)) {
            assertThrows(EpubFailure::class.java) {
                runBlocking {
                    LitresAudioFileTransfer.copyExact(ByteArrayInputStream(byteArrayOf(1,2,3)),
                        ByteArrayOutputStream(), size, {}) {}
                }
            }
        }
    }
}
