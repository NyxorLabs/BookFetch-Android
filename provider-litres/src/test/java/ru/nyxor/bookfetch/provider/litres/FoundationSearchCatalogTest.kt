package ru.nyxor.bookfetch.provider.litres

import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.CatalogFailure

class FoundationSearchCatalogTest {
    private fun result(next: String = "10") = """{
        "data":[
          {"type":"text_book","instance":{"id":1,"title":"Fixture","art_type":0,
            "persons":[{"role":"author","full_name":"Author"}],"cover_url":"/pub/c/cover/1.jpg",
            "url":"/book/a/fixture-1/"}},
          {"type":"audiobook","instance":{"id":2,"title":"Fixture","art_type":1,
            "persons":[{"role":"reader","full_name":"Reader"}]}},
          {"type":"text_book","instance":{"id":3,"title":"Fixture PDF","art_type":4,
            "symbols_count":154,"labels":{"is_new":false}}},
          {"type":"text_book","instance":{"id":1,"title":"Duplicate","art_type":0}}
        ],"extra":{"pagination":{"next_offset":$next},"counters":{"all":2040}}
    }"""

    @Test fun accountLibraryMapsExistingSessionAndPartialCollections()=runBlocking {
        var requests=0
        val session=FoundationSession(LITRES_FOUNDATION_APP_ID,"fixture","super",42,emptyList())
        var stored: FoundationSession?=session
        val item=ru.nyxor.bookfetch.provider.BookReference("litres","1","Fixture",kind=BookKind.TEXT)
        val audio=item.copy(id="2",kind=BookKind.AUDIO)
        val account=FoundationAccount(
            { _,_,_ -> error("Unexpected login") },{ error("Unexpected restore") },
            { stored?.let { FoundationSessionRead.Available(it) } ?: FoundationSessionRead.Missing },
            { stored=it;true },{stored=null;true},
            libraryRequest={ actual,query ->
                requests++
                assertEquals(session,actual)
                assertEquals(24,query.libraryLimit)
                assertEquals(10,query.inProgressLimit)
                FoundationLibraryResult.Loaded(actual,FoundationLibrary(
                    FoundationLibraryPage(listOf(item),false),
                    FoundationLibraryPage(listOf(item,audio),true)))
            })
        val catalog=FoundationSearchCatalog(account)
        assertTrue(catalog.supportsAccountLibrary)
        val snapshot=catalog.accountLibrary()
        assertEquals(listOf("1","2"),snapshot.books.map { it.id })
        assertEquals(listOf("1"),snapshot.inProgress.map { it.id })
        assertFalse(snapshot.complete)
        assertEquals(1,requests)
        stored=null
        try {catalog.accountLibrary();fail("Expected auth failure")}
        catch(e: CatalogFailure) {assertEquals("auth",e.code)}
        assertEquals(1,requests)
        assertFalse(FoundationSearchCatalog { _,_ -> error("Unexpected search") }.supportsAccountLibrary)
    }

    @Test fun normalizesVerifiedSchemaAndPdfCategory() {
        val page = FoundationSearchProtocol.normalize(JSONObject(result()), 0)
        assertEquals(listOf("1", "2", "3"), page.books.map { it.id })
        assertEquals(listOf(BookKind.TEXT, BookKind.AUDIO, BookKind.COMIC), page.books.map { it.kind })
        assertEquals(listOf("Author"), page.books[0].authors)
        assertEquals(listOf("Reader"), page.books[1].narrators)
        assertEquals("https://cdn.litres.ru/pub/c/cover/1.jpg", page.books[0].coverUrl)
        assertEquals("10", page.nextCursor)
        assertEquals(2040, page.totalItems)
        // Four raw fixture rows cannot establish a ten-entry page size.
        assertNull(page.pageSize)
        assertNull(FoundationSearchProtocol.normalize(JSONObject(result("null")), 10).nextCursor)
    }

    @Test fun publicSourceMustMatchEditionAndNeverEnableDownloads() {
        val catalog = FoundationSearchCatalog { _, _ -> error("Unexpected request") }
        val book = FoundationSearchProtocol.normalize(JSONObject(result()), 0).books.first()
        assertEquals("https://www.litres.ru/book/a/fixture-1/", catalog.publicSourceUrl(book))
        assertNull(catalog.publicSourceUrl(book.copy(id = "2")))
        assertNull(catalog.publicSourceUrl(book.copy(providerId = "yandex")))
        assertNull(catalog.publicSourceUrl(book.copy(sourceUrl = "https://evil.invalid/book/a/fixture-1/")))
        assertNull(catalog.publicSourceUrl(book.copy(sourceUrl = "https://www.litres.ru/download_book_subscr/1/2/")))
        assertTrue(BookKind.COMIC in catalog.searchKinds)
        assertFalse(catalog.offersDownload(book))
    }

    @Test fun qaCatalogOffersTextAudioAndOriginalPdf() {
        val account = FoundationAccount(
            { _, _, _ -> error("Unexpected login") },
            { _ -> error("Unexpected restore") },
            { FoundationSessionRead.Missing }, { false }, { true })
        val catalog = FoundationSearchCatalog(account)
        val books = FoundationSearchProtocol.normalize(JSONObject(result()),0).books
        assertTrue(catalog.offersDownload(books[0]))
        assertTrue(catalog.offersDownload(books[1]))
        assertTrue(catalog.offersDownload(books[2]))
        assertTrue(catalog.supportsOriginalComicFormats)
        assertFalse(catalog.offersDownload(books[1].copy(id="invalid")))
        assertFalse(catalog.offersDownload(books[1].copy(providerId="yandex")))
        assertFalse(catalog.supportsAudioQualitySelection)
    }

    @Test fun derivesPageSizeFromRawRowsAndServerOffset() {
        val rows = org.json.JSONArray()
        repeat(10) { i ->
            rows.put(JSONObject().put("type","text_book").put("instance",
                JSONObject().put("id",i+1).put("title","Fixture").put("art_type",0)))
        }
        val extra = JSONObject().put("pagination",JSONObject().put("next_offset",10))
            .put("counters",JSONObject().put("all",2040))
        val page = FoundationSearchProtocol.normalize(JSONObject().put("data",rows).put("extra",extra),0)
        assertEquals(10,page.pageSize)
        assertEquals(2040,page.totalItems)
        extra.remove("counters")
        assertNull(FoundationSearchProtocol.normalize(JSONObject().put("data",rows).put("extra",extra),0).totalItems)
    }

    @Test fun rejectsRepeatedOrInvalidOffset() {
        assertThrows(IllegalArgumentException::class.java) {
            FoundationSearchProtocol.normalize(JSONObject(result()), 10)
        }
        assertThrows(IllegalArgumentException::class.java) {
            FoundationSearchProtocol.normalize(JSONObject(result("-1")), 0)
        }
    }

    @Test fun emptyResponseIsValid() {
        val page = FoundationSearchProtocol.normalize(
            JSONObject("""{"data":[],"extra":{"pagination":{"next_offset":null}}}"""), 0)
        assertTrue(page.books.isEmpty())
        assertNull(page.nextCursor)
    }

    private class Fixture {
        val requests = mutableListOf<Request>()
        var refusal = 200
        val client = LitresFoundationAuth("1") { request ->
            requests.add(request)
            val path = request.url.encodedPath
            val builder = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .message("fixture").code(if (path.endsWith("/search")) refusal else 200)
            val body = when {
                path == "/" -> {
                    builder.header("Set-Cookie", "supersid=fixture-super; Path=/; Secure")
                    "<html></html>"
                }
                path.endsWith("/auth/socials") -> {
                    builder.header("Request-Session-Id", "guest")
                    "{}"
                }
                path.endsWith("/search") -> {
                    builder.header("Request-Session-Id", "rotated-" + requests.size)
                    val offset = request.url.queryParameter("offset")
                    """{"status":200,"error":null,"payload":{"data":[],"extra":{"pagination":{"next_offset":""" +
                        (if (offset == null) "10" else "null") + "}}}}"
                }
                else -> error("Unexpected endpoint")
            }
            builder.body(body.toResponseBody()).build()
        }
    }

    @Test fun firstSearchCreatesGuestAndNextPageReusesIt() {
        val f = Fixture()
        val catalog = FoundationSearchCatalog(f.client::search)
        val first = runBlocking { catalog.search("Пушкин") }
        val next = runBlocking { catalog.search("Пушкин", first.nextCursor) }
        assertEquals("10", first.nextCursor)
        assertNull(next.nextCursor)
        assertEquals(4, f.requests.size)
        assertTrue(f.requests.all { it.method == "GET" && it.body == null })
        val search = f.requests[2]
        assertEquals("2", search.header("accept-version"))
        assertEquals("1", search.header("app-id"))
        assertEquals("guest", search.header("Session-Id"))
        assertEquals("fixture-super", search.header("supersid"))
        assertEquals("Пушкин", search.url.queryParameter("q"))
        assertEquals(listOf("text_book", "audiobook"), search.url.queryParameterValues("types"))
        assertNull(search.url.queryParameter("offset"))
        assertEquals("10", f.requests[3].url.queryParameter("offset"))
        assertEquals("rotated-3", f.requests[3].header("Session-Id"))
    }

    @Test fun refusesWithoutRetryOrHtmlFallback() {
        val f = Fixture()
        f.refusal = 429
        val e = assertThrows(CatalogFailure::class.java) { f.client.search("fixture", 0) }
        assertEquals("rate", e.code)
        assertEquals(3, f.requests.size)
    }

    @Test fun invalidInputAndCursorNeverUseTransport() {
        val catalog = FoundationSearchCatalog { _, _ -> error("Unexpected request") }
        for (cursor in listOf("-1", "0", "99999999999", "https://example.org")) {
            assertThrows(CatalogFailure::class.java) {
                runBlocking { catalog.search("fixture", cursor) }; Unit
            }
        }
        assertThrows(CatalogFailure::class.java) {
            runBlocking { catalog.search("a") }; Unit
        }
    }
}
