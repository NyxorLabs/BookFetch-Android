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
import ru.nyxor.bookfetch.PartialTransfer
import ru.nyxor.bookfetch.AudioChapterCache
import java.util.UUID
import java.nio.file.Files
import ru.nyxor.bookfetch.provider.litres.FoundationAudioDiagnostics.ValidationIssue

class LitresAudioFileTransferTest {
    private fun response(code: Int = 200, mime: String = "audio/mpeg",
        encoding: String = "identity"): Response =
        Response.Builder().request(Request.Builder().url("https://example.invalid/").build())
            .protocol(Protocol.HTTP_1_1).code(code).message("Synthetic")
            .header("Content-Encoding", encoding)
            .body(byteArrayOf(1,2,3).toResponseBody(mime.toMediaType())).build()

    @Test fun exactRangeAndStrongValidatorRequiredToAppend() {
        val partial = PartialTransfer(2,5,"\"v1\"")
        fun range(etag: String = "\"v1\"", header: String = "bytes 2-4/5", mime: String = "audio/mpeg"): Response =
            response(206,mime).newBuilder().header("ETag",etag).header("Content-Range",header).build()
        range().use {
            assertEquals(LitresAudioFileTransfer.ResponseDisposition.APPEND,
                LitresAudioFileTransfer.responseDisposition(it,5,"audio/mpeg",partial))
        }
        for (r in listOf(range("\"v2\""),range("W/\"v1\""),range(header="bytes 1-3/5"),
            range(header="bytes 2-4/6"),range(header="bytes 2-3/5"),response(416))) {
            r.use { assertEquals(LitresAudioFileTransfer.ResponseDisposition.RESTART,
                LitresAudioFileTransfer.responseDisposition(it,5,"audio/mpeg",partial)) }
        }
        range(mime="text/html").use {
            assertThrows(EpubFailure::class.java) {
                LitresAudioFileTransfer.responseDisposition(it,5,"audio/mpeg",partial)
            }
        }
        range().use {
            assertThrows(EpubFailure::class.java) {
                LitresAudioFileTransfer.responseDisposition(it,5,"audio/mpeg",null)
            }
        }
        response().use {
            assertEquals(LitresAudioFileTransfer.ResponseDisposition.FULL,
                LitresAudioFileTransfer.responseDisposition(it,3,"audio/mpeg",PartialTransfer(1,3,"\"v1\"")))
        }
        for (code in listOf(401,403,429,302)) response(code).use {
            assertThrows(EpubFailure::class.java) {
                LitresAudioFileTransfer.responseDisposition(it,5,"audio/mpeg",partial)
            }
        }
    }

    @Test fun partialCacheSupportsEveryLitresFormatAndRejectsChangedIdentity() {
        val dir = Files.createTempDirectory("litres-resume").toFile()
        try {
            val cache = AudioChapterCache(dir)
            val id = UUID.randomUUID().toString()
            val owner = "a".repeat(64)
            val key = "b".repeat(64)
            cache.prepare(id,owner,1)
            for (name in listOf("01.mp3","01.m4b","01.zip")) {
                cache.beginPartial(id,name,key,"\"v1\"",5).writeBytes(byteArrayOf(1,2))
                assertEquals(PartialTransfer(2,5,"\"v1\""),cache.loadPartial(id,name,key))
                assertEquals(2L,cache.snapshot(id)?.bytes)
                assertNull(cache.loadPartial(id,name,"c".repeat(64)))
                assertFalse(cache.partialFile(id).exists())
                cache.beginPartial(id,name,key,"W/\"v1\"",5).writeBytes(byteArrayOf(1,2))
                assertNull(cache.loadPartial(id,name,key))
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun fullM4bCanUseLargerDeclaredLengthButNeverAppendOldPrefix() {
        val expected = 35586723L
        val declared = 36273328L
        val chapter = FoundationAudioChapter("20",1,"01.m4b",expected,"audio/m4b")
        // A tiny synthetic stream exercises the same arithmetic without book bytes.
        response(mime="audio/m4b").use {
            val plan=LitresAudioFileTransfer.responsePlan(it,2,"audio/m4b",null)
            assertEquals(LitresAudioFileTransfer.ResponseDisposition.FULL,plan.disposition)
            assertEquals(3L,plan.total)
            val prefix=PartialTransfer(1,2,"\"v1\"")
            val replacement=LitresAudioFileTransfer.responsePlan(it,2,"audio/m4b",prefix)
            assertEquals(LitresAudioFileTransfer.ResponseDisposition.FULL,replacement.disposition)
            assertEquals(3L,replacement.total)
        }
        assertTrue(LitresAudioFileTransfer.acceptsVerifiedLength(chapter,declared))
        assertTrue(LitresAudioFileTransfer.acceptsVerifiedLength(chapter,expected))
        assertFalse(LitresAudioFileTransfer.acceptsVerifiedLength(chapter,expected-1))
        assertFalse(LitresAudioFileTransfer.acceptsVerifiedLength(chapter.copy(mime="audio/mpeg"),declared))
        assertFalse(LitresAudioFileTransfer.acceptsVerifiedLength(chapter.copy(mime="application/zip"),declared))
    }

    @Test fun sizeCompatibilityRejectsOtherFormatsDenialsAndInvalidFullResponses() {
        for ((r,mime) in listOf(
            response(mime="audio/mpeg") to "audio/mpeg",
            response(mime="application/zip") to "application/zip",
            response(mime="text/html") to "audio/m4b",
            response(mime="application/octet-stream") to "audio/m4b",
            response(mime="audio/m4b",encoding="gzip") to "audio/m4b",
            response(403,"audio/m4b") to "audio/m4b",
            response(302,"audio/m4b") to "audio/m4b",
            response(mime="audio/m4b").newBuilder().header("Content-Range","bytes 0-2/3").build() to "audio/m4b"
        )) r.use {
            assertThrows(EpubFailure::class.java) {
                LitresAudioFileTransfer.responsePlan(it,2,mime,null)
            }
        }
        response(mime="audio/m4b").use {
            assertThrows(EpubFailure::class.java) {
                LitresAudioFileTransfer.responsePlan(it,4,"audio/m4b",null)
            }
        }
        response(206,"audio/m4b").newBuilder().header("ETag","\"v1\"")
            .header("Content-Range","bytes 1-3/4").build().use {
                val plan=LitresAudioFileTransfer.responsePlan(it,2,"audio/m4b",PartialTransfer(1,2,"\"v1\""))
                assertEquals(LitresAudioFileTransfer.ResponseDisposition.RESTART,plan.disposition)
                assertEquals(2L,plan.total)
            }
    }

    @Test fun adjustedLengthRequiresExactBodyAndCanNotResumeUnvalidatedPrefix() = runBlocking {
        val dir=Files.createTempDirectory("litres-m4b-size").toFile()
        try {
            val cache=AudioChapterCache(dir)
            val id=UUID.randomUUID().toString()
            val owner="a".repeat(64)
            val key="b".repeat(64)
            cache.prepare(id,owner,1)
            val file=cache.beginPartial(id,"01.m4b",key,null,3)
            file.writeBytes(byteArrayOf(1))
            assertNull(cache.loadPartial(id,"01.m4b",key))
            assertFalse(file.exists())
            val output=ByteArrayOutputStream()
            LitresAudioFileTransfer.copyExact(ByteArrayInputStream(byteArrayOf(1,2,3)),output,3,{}) {}
            assertEquals(3,output.size())
            for (size in listOf(2,4)) {
                val error=assertThrows(EpubFailure::class.java) {
                    runBlocking {
                        LitresAudioFileTransfer.copyExact(ByteArrayInputStream(ByteArray(size)),
                            ByteArrayOutputStream(),3,{}) {}
                    }
                }
                assertEquals(if(size==2) "network" else "audio_invalid",error.code)
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun reportsExactM4bValidationReasonWithoutRelaxingChecks() {
        val cases = listOf(
            Triple(response(mime="audio/mp4"),4L,ValidationIssue.CONTENT_LENGTH),
            Triple(response(mime="text/html"),3L,ValidationIssue.CONTENT_TYPE),
            Triple(response(mime="audio/mp4",encoding="gzip"),3L,ValidationIssue.CONTENT_ENCODING),
            Triple(response(mime="audio/mp4"),0L,ValidationIssue.INVALID_EXPECTED_LENGTH),
            Triple(response(mime="audio/mp4").newBuilder().header("Content-Range","bytes 0-2/3").build(),
                3L,ValidationIssue.UNEXPECTED_CONTENT_RANGE)
        )
        for((r,expected,reason) in cases) r.use {
            val issues=mutableListOf<ValidationIssue>()
            val error=assertThrows(EpubFailure::class.java) {
                LitresAudioFileTransfer.checkResponse(it,expected,"audio/m4b") { issue -> issues.add(issue) }
            }
            assertEquals("audio_invalid",error.code)
            assertEquals(listOf(reason),issues)
        }
        val issues=mutableListOf<ValidationIssue>()
        response(mime="audio/mp4").use {
            LitresAudioFileTransfer.checkResponse(it,3,"audio/m4b") { issue -> issues.add(issue) }
        }
        assertTrue(issues.isEmpty())
    }

    @Test fun reportsBodyLengthFailuresWithoutChangingErrorCodes() {
        for((size,reason,code) in listOf(
            Triple(2L,ValidationIssue.BODY_OVERFLOW,"audio_invalid"),
            Triple(4L,ValidationIssue.BODY_SHORT,"network"))) {
            val issues=mutableListOf<ValidationIssue>()
            val error=assertThrows(EpubFailure::class.java) {
                runBlocking {
                    LitresAudioFileTransfer.copyExact(ByteArrayInputStream(byteArrayOf(1,2,3)),
                        ByteArrayOutputStream(),size,{}, { issue -> issues.add(issue) }) {}
                }
            }
            assertEquals(code,error.code)
            assertEquals(listOf(reason),issues)
        }
    }

    @Test fun m4bMetadataDiagnosticsContainNoUnrecognizedHeaderText() {
        val secret="https://example.invalid/?token=synthetic-secret"
        assertEquals("format=m4b phase=metadata mime=other mime_case_variant=false encoding=other expected_bytes=100 declared_bytes=101 content_range=true offset_bytes=0",
            FoundationAudioDiagnostics.responseMetadataMessage(secret,secret,100,101,true,0))
        assertEquals("format=m4b phase=metadata mime=audio/mp4 mime_case_variant=true encoding=missing expected_bytes=100 declared_bytes=-1 content_range=false offset_bytes=0",
            FoundationAudioDiagnostics.responseMetadataMessage("Audio/MP4",null,100,-1,false,0))
        assertEquals("format=m4b phase=validation reason=content_length",
            FoundationAudioDiagnostics.validationMessage(ValidationIssue.CONTENT_LENGTH))
    }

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
