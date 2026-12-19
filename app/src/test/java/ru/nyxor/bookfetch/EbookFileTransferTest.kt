package ru.nyxor.bookfetch

import java.util.UUID
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.EbookFormat

class EbookFileTransferTest {
    @get:Rule val temp = TemporaryFolder()
    private val job = ProviderDownloadRequest(
        id=UUID.randomUUID().toString(), providerId="fixture", bookId="book", title="Fixture",
        bookKind=BookKind.TEXT, exportAuthorized=true, coverUrl=null, bytesDownloaded=0,
        chaptersDone=null, chaptersTotal=null, audioQuality=null, mergeAudio=false,
        audioContainer=null,audioEncoding=null,comicFormat=null,ebookFormat="fb2")
    private val payload = """<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><body><section><p>Fixture</p></section></body></FictionBook>""".toByteArray()
    private val etag = "\"v1\""
    private val mime = "application/x-fictionbook+xml"
    private val split=payload.size/2
    private fun grant(format: EbookFormat = EbookFormat.FB2, account: String = "fixture-account",
        url: String = "https://fixture.invalid/export") =
        EbookExportGrant(job.providerId,job.bookId,format,account,Request.Builder().url(url).build())
    private fun response(request: Request, code: Int, bytes: ByteArray, range: String? = null,
        tag: String = etag, type: String = mime): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .header("ETag",tag).apply { if (range!=null) header("Content-Range",range) }
            .body(bytes.toResponseBody(type.toMediaType())).build()
    private fun interrupted(request: Request): Response =
        response(request,200,payload.copyOfRange(0,split)).newBuilder()
            .body(object : ResponseBody() {
                private val buffer=okio.Buffer().write(payload.copyOfRange(0,split))
                override fun contentType() = mime.toMediaType()
                override fun contentLength() = payload.size.toLong()
                override fun source(): okio.BufferedSource = buffer
            }).build()
    private fun remaining(request: Request, tag: String = etag) =
        response(request,206,payload.copyOfRange(split,payload.size),
            "bytes " + split + "-" + (payload.size-1) + "/" + payload.size,tag=tag)
    private class Fixture(root: java.io.File, respond: (Request) -> Response) {
        val cache = EpubPartialCache(root)
        val requests = mutableListOf<Request>()
        val transfer = EbookFileTransfer(cache,OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            requests.add(request)
            respond(request)
        }.build())
    }

    @Test fun downloadsExactBytesAndReportsProgress() {
        val f=Fixture(temp.newFolder()) { response(it,200,payload) }
        val events=mutableListOf<EpubProgress>()
        val file=runBlocking { f.transfer.fetch(job,grant()) { events.add(it) } }
        assertArrayEquals(payload,file.readBytes())
        assertEquals(1,f.requests.size)
        assertNull(f.requests.single().header("Range"))
        assertEquals("identity",f.requests.single().header("Accept-Encoding"))
        assertEquals(payload.size.toLong(),events.last().bytes)
        assertEquals(payload.size.toLong(),events.last().total)
        EbookValidation.validate(file,EbookFormat.FB2)
    }

    @Test fun interruptedTransferResumesOnlyWithExactStrongValidator() {
        var calls=0
        val f=Fixture(temp.newFolder()) { req ->
            calls++
            if (calls==1) interrupted(req)
            else {
                assertEquals("bytes=$split-",req.header("Range"))
                assertEquals(etag,req.header("If-Range"))
                remaining(req)
            }
        }
        val error=assertThrows(EpubFailure::class.java) {
            runBlocking { f.transfer.fetch(job,grant()) {} }
        }
        assertEquals("network",error.code)
        assertEquals(split.toLong(),f.cache.load(job.id)?.bytes)
        assertArrayEquals(payload,runBlocking { f.transfer.fetch(job,grant()) {} }.readBytes())
        assertEquals(2,calls)
    }

    @Test fun mismatchedRangeRestartsWithoutMixingBytes() {
        var calls=0
        val f=Fixture(temp.newFolder()) { req ->
            calls++
            when(calls) {
                1 -> interrupted(req)
                2 -> remaining(req,tag="\"changed\"")
                else -> { assertNull(req.header("Range")); response(req,200,payload) }
            }
        }
        assertThrows(EpubFailure::class.java) { runBlocking { f.transfer.fetch(job,grant()) {} } }
        assertArrayEquals(payload,runBlocking { f.transfer.fetch(job,grant()) {} }.readBytes())
        assertEquals(3,calls)
    }

    @Test fun changedAccountOrUrlDoesNotReusePartial() {
        for (next in listOf(grant(account="other-account"),grant(url="https://fixture.invalid/other"))) {
            var calls=0
            val f=Fixture(temp.newFolder()) { req ->
                calls++
                assertNull(req.header("Range"))
                if (calls==1) interrupted(req) else response(req,200,payload)
            }
            assertThrows(EpubFailure::class.java) { runBlocking { f.transfer.fetch(job,grant()) {} } }
            assertArrayEquals(payload,runBlocking { f.transfer.fetch(job,next) {} }.readBytes())
            assertEquals(2,calls)
        }
    }

    @Test fun originalPdfResumesAcrossFreshSignedUrlsAndRequiresManifestLength() {
        val pdfJob=job.copy(bookKind=BookKind.COMIC,comicFormat="pdf",ebookFormat="pdf")
        fun pdfGrant(url: String, size: Long = payload.size.toLong()) =
            EbookExportGrant(job.providerId,job.bookId,EbookFormat.PDF,"fixture-account",
                Request.Builder().url(url).build(),EbookFormat.PDF,size,"release-1")
        var calls=0
        val f=Fixture(temp.newFolder()) { req ->
            calls++
            if (calls==1) {
                interrupted(req).newBuilder().body(object : ResponseBody() {
                    private val buffer=okio.Buffer().write(payload.copyOfRange(0,split))
                    override fun contentType() = "application/pdf".toMediaType()
                    override fun contentLength() = payload.size.toLong()
                    override fun source(): okio.BufferedSource = buffer
                }).build()
            } else {
                assertEquals("bytes="+split+"-",req.header("Range"))
                response(req,206,payload.copyOfRange(split,payload.size),
                    "bytes "+split+"-"+(payload.size-1)+"/"+payload.size,type="application/pdf")
            }
        }
        assertEquals("network",assertThrows(EpubFailure::class.java) {
            runBlocking { f.transfer.fetch(pdfJob,pdfGrant("https://fixture.invalid/export?signature=first")) {} }
        }.code)
        assertArrayEquals(payload,runBlocking {
            f.transfer.fetch(pdfJob,pdfGrant("https://fixture.invalid/export?signature=second")) {}
        }.readBytes())
        val bad=Fixture(temp.newFolder()) { response(it,200,payload,type="application/pdf") }
        assertThrows(EpubFailure::class.java) {
            runBlocking { bad.transfer.fetch(pdfJob,pdfGrant("https://fixture.invalid/export",payload.size.toLong()+1)) {} }
        }
    }

    @Test fun refusesMismatchedFormatOrMissingConsentBeforeNetwork() {
        val f=Fixture(temp.newFolder()) { error("Unexpected network request") }
        for ((request,offer) in listOf(job to grant(EbookFormat.EPUB),
            job.copy(exportAuthorized=false) to grant(),
            job to grant(url="http://fixture.invalid/export"))) {
            assertThrows(EpubFailure::class.java) { runBlocking { f.transfer.fetch(request,offer) {} } }
        }
        assertTrue(f.requests.isEmpty())
    }

    @Test fun refusalAndUnexpectedMimeNeverRetryOrPublish() {
        for ((code,type,expected) in listOf(Triple(401,mime,"books_401"),
            Triple(403,mime,"books_403"),Triple(429,mime,"rate"),
            Triple(302,mime,"redirect"),Triple(200,"text/html","ebook_invalid"))) {
            val f=Fixture(temp.newFolder()) { response(it,code,payload,type=type) }
            val failure=assertThrows(EpubFailure::class.java) { runBlocking { f.transfer.fetch(job,grant()) {} } }
            assertEquals(expected,failure.code)
            assertEquals(1,f.requests.size)
            assertFalse(f.cache.file(job.id).exists())
        }
    }

    @Test fun requestTimeoutIsTransient() {
        val timeout=Fixture(temp.newFolder()) { response(it,408,byteArrayOf()) }
        assertEquals("network",assertThrows(EpubFailure::class.java) {
            runBlocking { timeout.transfer.fetch(job,grant()) {} }
        }.code)
    }

    @Test fun localProgressIoFailureIsNotRetriedAsNetwork() {
        val f=Fixture(temp.newFolder()) { response(it,200,payload) }
        val error=assertThrows(EpubFailure::class.java) {
            runBlocking { f.transfer.fetch(job,grant()) { throw java.io.IOException("local write") } }
        }
        assertEquals("epub_prepare",error.code)
        assertEquals(1,f.requests.size)
    }

    @Test fun reconnectRechecksGrantAndUsesOnlyExactValidatedBytes() {
        var calls=0
        val f=Fixture(temp.newFolder()) { req ->
            when (++calls) {
                1 -> interrupted(req)
                2 -> response(req,503,byteArrayOf())
                else -> remaining(req)
            }
        }
        val events=mutableListOf<EpubProgress>()
        val waits=mutableListOf<Long>()
        var grants=0
        val file=runBlocking {
            f.transfer.fetchAuthorized(job,EbookExportResolver { _,_ -> grants++; grant() },
                { events.add(it) },wait={ waits.add(it) })
        }
        assertArrayEquals(payload,file.first.readBytes())
        assertEquals(EbookFormat.FB2,file.second)
        assertEquals(3,grants)
        assertEquals(listOf(5000L,15000L),waits)
        assertEquals(2,events.count { it.stage=="transfer_network_retry" })
        assertEquals(listOf(split.toLong(),split.toLong()),events.filter { it.stage=="transfer_network_retry" }.map { it.bytes })
        assertEquals(3,f.requests.size)
        for(req in f.requests.drop(1)) {
            assertEquals("bytes=$split-",req.header("Range"))
            assertEquals(etag,req.header("If-Range"))
        }
    }

    @Test fun renewedDenialStopsBeforeAnotherContentRequest() {
        val f=Fixture(temp.newFolder()) { interrupted(it) }
        var grants=0
        val e=assertThrows(EpubFailure::class.java) {
            runBlocking {
                f.transfer.fetchAuthorized(job,EbookExportResolver { _,_ ->
                    if (++grants>1) throw EpubFailure("denied")
                    grant()
                },{},wait={})
            }
        }
        assertEquals("denied",e.code)
        assertEquals(2,grants)
        assertEquals(1,f.requests.size)
    }

    @Test fun retriesAreBoundedAndCancellationInterruptsBackoff() {
        val f=Fixture(temp.newFolder()) { response(it,503,byteArrayOf()) }
        val waits=mutableListOf<Long>()
        val resolver=EbookExportResolver { _,_ -> grant() }
        val e=assertThrows(EpubFailure::class.java) {
            runBlocking { f.transfer.fetchAuthorized(job,resolver,{},wait={ waits.add(it) }) }
        }
        assertEquals("network",e.code)
        assertEquals(listOf(5000L,15000L,30000L),waits)
        assertEquals(4,f.requests.size)
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            runBlocking { f.transfer.fetchAuthorized(job,resolver,{},wait={ throw kotlinx.coroutines.CancellationException() }) }
        }
        assertEquals(5,f.requests.size)
    }

    @Test fun permanentResponsesAndStorageErrorsNeverEnterBackoff() {
        for(code in listOf(400,401,403,404,429,501,505)) {
            val f=Fixture(temp.newFolder()) { response(it,code,byteArrayOf()) }
            assertThrows(EpubFailure::class.java) {
                runBlocking { f.transfer.fetchAuthorized(job,EbookExportResolver { _,_ -> grant() },
                    {},wait={ fail("Unexpected retry for $code") }) }
            }
            assertEquals(1,f.requests.size)
        }
        for(code in listOf("protected","storage_full","epub_prepare","publication_uncertain","folder")) {
            val failure=assertThrows(EpubFailure::class.java) {
                runBlocking { retryFileNetwork<Unit>(onRetry={ fail("Unexpected retry") }) { throw EpubFailure(code) } }
            }
            assertEquals(code,failure.code)
        }
    }

    @Test fun brokenSocketRetriesButTlsAndLocalExceptionsStopImmediately() {
        var attempts=0
        val f=Fixture(temp.newFolder()) {
            if (++attempts==1) throw java.net.SocketTimeoutException()
            response(it,200,payload)
        }
        val resolver=EbookExportResolver { _,_ -> grant() }
        val file=runBlocking { f.transfer.fetchAuthorized(job,resolver,{},wait={}).first }
        assertArrayEquals(payload,file.readBytes())
        assertEquals(2,attempts)
        val tls=Fixture(temp.newFolder()) { throw javax.net.ssl.SSLHandshakeException("fixture") }
        assertThrows(EpubFailure::class.java) {
            runBlocking { tls.transfer.fetchAuthorized(job,resolver,{},wait={ fail("TLS retry") }) }
        }
        assertEquals(1,tls.requests.size)
    }
}
