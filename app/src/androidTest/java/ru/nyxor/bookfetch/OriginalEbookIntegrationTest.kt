package ru.nyxor.bookfetch

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import ru.nyxor.bookfetch.provider.*

/** Real Room, queue, validation and Android storage. Synthetic HTTPS responses
 * from an interceptor only; no external request or real account.
 */
@RunWith(AndroidJUnit4::class)
class OriginalEbookIntegrationTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val xml="""<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><description><title-info><book-title>Fixture</book-title></title-info></description><body><section><p>Проверка</p></section></body></FictionBook>""".toByteArray(Charsets.UTF_8)
    private fun fixture(format: EbookFormat): ByteArray {
        if (format==EbookFormat.FB2) return xml
        val out=ByteArrayOutputStream()
        if (format == EbookFormat.PDF) {
            val document=android.graphics.pdf.PdfDocument()
            try {
                val page=document.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(100,100,1).create())
                page.canvas.drawColor(android.graphics.Color.WHITE)
                document.finishPage(page)
                document.writeTo(out)
            } finally { document.close() }
            return out.toByteArray()
        }
        ZipOutputStream(out).use { zip ->
            fun put(name: String, data: ByteArray, stored: Boolean=false) {
                val entry=ZipEntry(name)
                if (stored) {
                    entry.method=ZipEntry.STORED
                    entry.size=data.size.toLong()
                    entry.compressedSize=entry.size
                    entry.crc=CRC32().apply { update(data) }.value
                }
                zip.putNextEntry(entry); zip.write(data); zip.closeEntry()
            }
            if (format==EbookFormat.FB2_ZIP) put("fixture.fb2",xml)
            else {
                put("mimetype","application/epub+zip".toByteArray(),true)
                put("META-INF/container.xml","""<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
                put("book.opf","""<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">fixture</dc:identifier><dc:title>Fixture</dc:title><dc:language>ru</dc:language></metadata><manifest><item id="text" href="book.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="text"/></spine></package>""".toByteArray())
                put("book.xhtml","""<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Fixture</title></head><body><p>Fixture</p></body></html>""".toByteArray())
            }
        }
        return out.toByteArray()
    }

    private class FixtureCatalog : BookProvider {
        override val id="ebook-fixture"
        override val supportsEbookFormats=true
        override val downloadKinds=setOf(BookKind.TEXT,BookKind.COMIC)
        override val supportsOriginalComicFormats=true
        override suspend fun search(query: String,cursor: String?)=SearchPage(emptyList())
        override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
        override suspend fun ebookFormats(bookId: String)=EbookFormat.entries.toList()
    }

    private fun response(request: Request,code: Int,bytes: ByteArray,format: EbookFormat,
        range: String?=null,total: Long?=null): Response {
        val body=if (total==null) bytes.toResponseBody(format.mediaType.toMediaType())
        else object: ResponseBody() {
            private val buffer=okio.Buffer().write(bytes)
            override fun contentType()=format.mediaType.toMediaType()
            override fun contentLength()=total
            override fun source(): okio.BufferedSource=buffer
        }
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(code).message("fixture").header("ETag","\"fixture-v1\"")
            .apply { if (range!=null) header("Content-Range",range) }.body(body).build()
    }

    private suspend fun scenario(format: EbookFormat,respond: (Request,Int)->Response,
        wireFormat: EbookFormat = format,
        fixturePdfBytes: Long? = null,
        check: suspend (DownloadQueue,DownloadDao,EpubPartialCache,PublicationJournal,BookReference,java.util.concurrent.atomic.AtomicInteger,java.util.concurrent.atomic.AtomicInteger)->Unit) {
        assertTrue(Build.VERSION.SDK_INT>=29)
        val root=File(context.cacheDir,"ebook-qa-"+UUID.randomUUID()).apply { check(mkdir()) }
        val db=Room.inMemoryDatabaseBuilder(context,BookFetchDatabase::class.java).build()
        val catalog=FixtureCatalog()
        val journal=PublicationJournal(File(root,"receipts"))
        val partials=EpubPartialCache(File(root,"partials"))
        val storage=DownloadStorage(context,SettingsRepository(context),journal)
        val requests=java.util.concurrent.atomic.AtomicInteger()
        val grants=java.util.concurrent.atomic.AtomicInteger()
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            respond(chain.request(),requests.incrementAndGet())
        }.build()
        val downloader=OriginalEbookDownloader(EbookExportResolver { job,selected ->
            assertEquals(format,selected)
            grants.incrementAndGet()
            EbookExportGrant(job.providerId,job.bookId,selected,"fixture-account",
                Request.Builder().url("https://fixture.invalid/export").build(),wireFormat,
                if (format==EbookFormat.PDF) fixturePdfBytes else null,
                if (format==EbookFormat.PDF) "fixture-release" else null)
        },storage,EbookFileTransfer(partials,client),retryWait={})
        val modules=ProviderModuleRegistry(listOf(ProviderModule(catalog,transfer=downloader)))
        val dao=db.downloads()
        val queue=DownloadQueue(dao,mapOf(catalog.id to DownloadHandler { job,progress ->
            modules.download(job.toProviderDownloadRequest(),null,progress)
        }),deleteOutput=storage::deleteSavedOutput,clearPartial={partials.clear(it)},
            readPartial={id -> partials.load(id)?.let { it.bytes to it.total } ?: (0L to null)},
            publicationJournal=journal,providers=modules.catalogs)
        val book=BookReference(catalog.id,"fixture","BookFetch ebook QA "+UUID.randomUUID(),kind=if (format==EbookFormat.PDF) BookKind.COMIC else BookKind.TEXT)
        val comicFormat=if (format==EbookFormat.PDF) "pdf" else null
        try {
            assertTrue(queue.enqueue(book,true,ebookFormat=format.id,comicFormat=comicFormat))
            assertFalse(queue.enqueue(book,true,ebookFormat=format.id,comicFormat=comicFormat))
            check(queue,dao,partials,journal,book,requests,grants)
            assertFalse(queue.engineError.value)
        } finally {
            // Only delete the output of this isolated job, never scan/delete user files.
            withContext(NonCancellable) {
                dao.findBook(book.providerId,book.id)?.let { row ->
                    row.outputUri?.let { uri -> runCatching { storage.deleteSavedOutput(uri,row.bytesDownloaded) } }
                }
                db.close()
                root.deleteRecursively()
            }
        }
    }

    private suspend fun completed(dao: DownloadDao,book: BookReference,format: EbookFormat,
        payload: ByteArray,partials: EpubPartialCache,journal: PublicationJournal): DownloadJobEntity {
        val row=requireNotNull(dao.findBook(book.providerId,book.id))
        assertEquals(QueueStates.COMPLETED,row.state)
        assertEquals(format.id,row.ebookFormat)
        assertEquals(payload.size.toLong(),row.bytesDownloaded)
        assertEquals(payload.size.toLong(),row.totalBytes)
        assertFalse(partials.file(row.id).exists())
        assertEquals(PublicationJournal.State.None,journal.read(row.id))
        val member=SavedBookAccess.inspect(context,row).let {
            assertFalse(it.missing); it.files.single()
        }
        assertEquals(book.title+format.extension,member.name)
        assertEquals(format.mediaType,member.mime)
        assertTrue(SavedBookAccess.verify(context,member))
        assertArrayEquals(payload,context.contentResolver.openInputStream(member.uri)!!.use { it.readBytes() })
        val intent=SavedBookAccess.viewIntent(member)
        assertEquals(member.mime,intent.type)
        assertEquals(member.uri,intent.data)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.flags)
        assertEquals(Intent.ACTION_CHOOSER,SavedBookAccess.shareIntent(member).action)
        return row
    }

    @Test fun allOriginalFormatsCompleteQueueAndOpenExactPublishedBytes()=runBlocking {
        withTimeout(60000) {
            for (format in EbookFormat.entries) {
                val payload=fixture(format)
                scenario(format,{request,_ -> response(request,200,payload,format)},
                    fixturePdfBytes=if(format==EbookFormat.PDF) payload.size.toLong() else null) {
                    queue,dao,partials,journal,book,requests,grants ->
                    queue.runUntilIdle()
                    val row=completed(dao,book,format,payload,partials,journal)
                    assertEquals(1,requests.get())
                    assertEquals(1,grants.get())
                    val uri=Uri.parse(requireNotNull(row.outputUri))
                    queue.remove(row.id,deleteFile=true)
                    assertNull(dao.find(row.id))
                    context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                        assertFalse(it.moveToFirst())
                    }
                }
            }
        }
        Unit
    }

    @Test fun zippedFb2CanBePublishedAsExactRawFb2()=runBlocking {
        withTimeout(30000) {
            val archive=fixture(EbookFormat.FB2_ZIP)
            scenario(EbookFormat.FB2,{request,_ ->
                response(request,200,archive,EbookFormat.FB2_ZIP)
            },wireFormat=EbookFormat.FB2_ZIP) { queue,dao,partials,journal,book,requests,grants ->
                queue.runUntilIdle()
                val row=completed(dao,book,EbookFormat.FB2,xml,partials,journal)
                assertFalse(File(partials.file(row.id).parentFile,partials.file(row.id).name+".fb2.part").exists())
                assertEquals(1,requests.get())
                assertEquals(1,grants.get())
            }
        }
        Unit
    }

    @Test fun interruptedOriginalResumesWithFreshGrantAndRetainsSelectedFormat()=runBlocking {
        withTimeout(30000) {
            val format=EbookFormat.FB2
            val payload=fixture(format)
            val split=payload.size/2
            scenario(format,{request,call ->
                if (call==1) response(request,200,payload.copyOfRange(0,split),format,total=payload.size.toLong())
                else if (call in 2..4) {
                    assertEquals("bytes="+split+"-",request.header("Range"))
                    response(request,503,byteArrayOf(),format)
                }
                else {
                    assertEquals("bytes="+split+"-",request.header("Range"))
                    assertEquals("\"fixture-v1\"",request.header("If-Range"))
                    response(request,206,payload.copyOfRange(split,payload.size),format,
                        "bytes "+split+"-"+(payload.size-1)+"/"+payload.size)
                }
            }) { queue,dao,partials,journal,book,requests,grants ->
                queue.runUntilIdle()
                val failed=requireNotNull(dao.findBook(book.providerId,book.id))
                assertEquals(QueueStates.FAILED,failed.state)
                assertEquals("network",failed.errorCode)
                assertEquals(split.toLong(),failed.bytesDownloaded)
                assertEquals(format.id,failed.ebookFormat)
                assertNull(failed.outputUri)
                assertTrue(QueueStates.canResume(failed))
                assertEquals(4,requests.get())
                assertEquals(4,grants.get())
                queue.resume(failed.id)
                queue.runUntilIdle()
                completed(dao,book,format,payload,partials,journal)
                assertEquals(5,requests.get())
                assertEquals(5,grants.get())
            }
            scenario(format,{request,call ->
                if(call==1) response(request,200,payload.copyOfRange(0,split),format,total=payload.size.toLong())
                else {
                    assertEquals("bytes="+split+"-",request.header("Range"))
                    assertEquals("\"fixture-v1\"",request.header("If-Range"))
                    response(request,206,payload.copyOfRange(split,payload.size),format,
                        "bytes "+split+"-"+(payload.size-1)+"/"+payload.size)
                }
            }) { queue,dao,partials,journal,book,requests,grants ->
                queue.runUntilIdle()
                completed(dao,book,format,payload,partials,journal)
                assertEquals(2,requests.get())
                assertEquals(2,grants.get())
            }
        }
        Unit
    }

    @Test fun refusedOrInvalidBookNeverPublishesAndCannotResume()=runBlocking {
        withTimeout(30000) {
            val format=EbookFormat.FB2
            for ((code,expected) in listOf(403 to "books_403",200 to "ebook_invalid")) {
                scenario(format,{request,_ -> response(request,code,"<html/>".toByteArray(),format)}) {
                    queue,dao,partials,journal,book,requests,grants ->
                    queue.runUntilIdle()
                    val row=requireNotNull(dao.findBook(book.providerId,book.id))
                    assertEquals(QueueStates.FAILED,row.state)
                    assertEquals(expected,row.errorCode)
                    assertNull(row.outputUri)
                    assertFalse(partials.file(row.id).exists())
                    assertEquals(PublicationJournal.State.None,journal.read(row.id))
                    assertFalse(QueueStates.canResume(row))
                    assertEquals(1,requests.get())
                    assertEquals(1,grants.get())
                }
            }
        }
        Unit
    }

    @Test fun savedAccessRequiresExactSelectedFormatAndRejectsGenericZip() {
        assertEquals(EbookFormat.FB2.mediaType,SavedBookAccess.mime("book.FB2",false,false,"fb2"))
        assertEquals(EbookFormat.FB2_ZIP.mediaType,SavedBookAccess.mime("book.fb2.zip",false,false,"fb2.zip"))
        assertNull(SavedBookAccess.mime("book.zip",false,false,"fb2.zip"))
        assertNull(SavedBookAccess.mime("book.epub",false,false,"fb2"))
        assertNull(SavedBookAccess.mime("book.fb2",true,false,"fb2"))
        assertNull(SavedBookAccess.mime("book.fb2.zip",false))
        val uri=Uri.parse("content://media/external/downloads/42")
        assertThrows(IllegalArgumentException::class.java) {
            SavedBookAccess.shareIntent(SavedBookMember(uri,"book.zip","application/zip",100))
        }
    }
}
