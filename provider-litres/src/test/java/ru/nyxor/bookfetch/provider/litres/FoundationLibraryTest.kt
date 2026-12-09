package ru.nyxor.bookfetch.provider.litres

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookKind

class FoundationLibraryTest {
    private fun payload(rows: String, pagination: String = """{"next_page":null}""") =
        JSONObject("""{"data":$rows,"pagination":$pagination}""")
    private fun book(id: Int, type: Int = 0) = """{"id":$id,"title":"Fixture $id","art_type":$type}"""

    @Test fun parsesFoundationMetadataAndPageBasedTypes() {
        val page = FoundationLibraryProtocol.normalize(payload("""[
            {"id":1,"title":"Fixture","art_type":0,"persons":[{"role":"author","full_name":"Author"},{"role":"reader","full_name":"Reader"},{"role":"translator","full_name":"Translator"}],
             "cover_url":"/pub/c/cover/1.jpg","url":"/book/author/fixture-1/"},
            """ + book(2, 1) + "," + book(3, 4) + "]"))
        assertEquals(listOf(BookKind.TEXT, BookKind.AUDIO, BookKind.COMIC), page.books.map { it.kind })
        assertEquals(listOf("Author"), page.books[0].authors)
        assertEquals(listOf("Reader"), page.books[0].narrators)
        assertEquals(listOf("Translator"), page.books[0].translators)
        assertEquals("https://www.litres.ru/book/author/fixture-1/", page.books[0].sourceUrl)
        assertEquals("https://cdn.litres.ru/pub/c/cover/1.jpg", page.books[0].coverUrl)
        assertEquals(false, page.hasNextPage)
    }

    @Test fun classifiesSupportedFormatsAndKeepsOtherTypesUnknown() {
        val types = listOf(0, 1, 4, 24, 22, 23, 25, 26, 99)
        val rows = types.mapIndexed { index, type -> book(index + 1, type) }
        val page = FoundationLibraryProtocol.normalize(payload(rows.joinToString(",", "[", "]")))
        assertEquals(listOf(BookKind.TEXT, BookKind.AUDIO, BookKind.COMIC, BookKind.TEXT,
            BookKind.UNKNOWN, BookKind.UNKNOWN, BookKind.UNKNOWN, BookKind.UNKNOWN, BookKind.UNKNOWN),
            page.books.map { it.kind })
    }

    @Test fun observedRelativeCoverResolvesToPublicCdn() {
        val expected = "https://cdn.litres.ru/pub/c/cover/71066389.jpg"
        assertEquals(expected, FoundationLibraryProtocol.cover("/pub/c/cover/71066389.jpg"))
        assertEquals(expected, FoundationLibraryProtocol.cover(expected))
        for (invalid in listOf("//example.org/pub/c/cover/1.jpg",
            "/pub/c/cover/1.jpg?token=fixture", "/pub/c/cover/1.jpg#fragment",
            "/pub/c/cover/../1.jpg", "/download_book_subscr/1/2/",
            "http://cdn.litres.ru/pub/c/cover/1.jpg")) {
            assertNull(FoundationLibraryProtocol.cover(invalid))
        }
    }

    @Test fun rejectsNonpublicAddresses() {
        val row = """{"id":1,"title":"Fixture","art_type":4,"url":"https://example.org/book/x/y/","cover_url":"https://cdn.litres.ru/pub/c/cover/1.jpg?token=fixture"}"""
        val result = FoundationLibraryProtocol.normalize(payload("[$row]")).books.single()
        assertNull(result.sourceUrl)
        assertNull(result.coverUrl)
        assertEquals(BookKind.COMIC, result.kind)
    }

    @Test fun deduplicatesAcrossCollectionsAndDoesNotClaimIncompletePageIsComplete() {
        val a = FoundationLibraryProtocol.normalize(payload(listOf(book(1), book(1), book(2)).joinToString(",", "[", "]")))
        val b = FoundationLibraryProtocol.normalize(payload(listOf(book(2), book(3)).joinToString(",", "[", "]"), """{"next_page":"opaque"}"""))
        val library = FoundationLibrary(a, b)
        assertEquals(listOf("1", "2", "3"), library.books.map { it.id })
        assertFalse(library.complete)
        assertEquals(true, b.hasNextPage)
        val missing = FoundationLibraryProtocol.normalize(JSONObject("""{"data":[]}"""))
        assertNull(missing.hasNextPage)
        assertFalse(FoundationLibrary(a, missing).complete)
    }

    @Test fun emptyLibraryIsValidAndMalformedIdRejected() {
        val empty = FoundationLibraryProtocol.normalize(payload("[]"))
        assertTrue(FoundationLibrary(empty, empty).complete)
        assertTrue(empty.books.isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            FoundationLibraryProtocol.normalize(payload("""[{"id":"1","title":"Fixture","art_type":0}]"""))
        }
    }

    private class Fixture {
        val requests = mutableListOf<Request>()
        var profileId = 42
        var refusal = false
        val session = FoundationSession("1", "fixture-sid", "fixture-super", 42, emptyList())
        val query = FoundationLibraryQuery.FIRST_PAGE
        val client = LitresFoundationAuth("1") { request ->
            requests.add(request)
            val path = request.url.encodedPath
            val data = when {
                path.endsWith("/users/me") -> """{"data":{"id":$profileId}}"""
                path.endsWith("/in-progress") -> """{"data":[{"id":1,"title":"Fixture","art_type":1}],"pagination":{"next_page":null}}"""
                path.endsWith("/arts") -> """{"data":[],"pagination":{"next_page":null}}"""
                else -> error("Unexpected endpoint")
            }
            val code = if (refusal && path.endsWith("/in-progress")) 403 else 200
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                .message("fixture").header("Request-Session-Id", "rotated-"+requests.size)
                .body("""{"status":200,"error":null,"payload":$data}""".toResponseBody()).build()
        }
    }

    @Test fun libraryUsesVerifiedSessionAndPersistsLatestSidInResult() {
        val f = Fixture()
        val result = f.client.library(f.session, f.query) as FoundationLibraryResult.Loaded
        assertEquals(3, f.requests.size)
        assertTrue(f.requests.all { it.method == "GET" && it.body == null && it.url.host == "api.litres.ru" })
        assertEquals("0", f.requests[1].url.queryParameter("art_groups"))
        assertEquals("10", f.requests[1].url.queryParameter("limit"))
        assertEquals("24", f.requests[2].url.queryParameter("limit"))
        assertEquals("rotated-2", f.requests[2].header("Session-Id"))
        assertEquals("rotated-3", result.session.sid)
        assertTrue(result.library.complete)
    }

    @Test fun refusalAndAccountMismatchStopWithoutRetry() {
        val f = Fixture()
        f.refusal = true
        val refused = f.client.library(f.session, f.query) as FoundationLibraryResult.Refused
        assertEquals(FoundationAuthResult.Rejected(403), refused.reason)
        assertEquals(2, f.requests.size)
        val other = Fixture()
        other.profileId = 43
        val mismatch = other.client.library(other.session, other.query) as FoundationLibraryResult.Refused
        assertEquals(FoundationAuthResult.InvalidResponse, mismatch.reason)
        assertEquals(1, other.requests.size)
    }

    @Test fun accountSerializesLibraryAndSavesRefreshedSession() {
        val f = Fixture()
        var stored: FoundationSession? = f.session
        var saveOk = true
        val account = FoundationAccount(
            { _, _, _ -> error("Password not required") },
            { error("Separate restore not required") },
            { stored?.let { FoundationSessionRead.Available(it) } ?: FoundationSessionRead.Missing },
            { if (saveOk) { stored = it; true } else false },
            { stored = null; true },
            f.client::library
        )
        assertTrue(account.library(f.query) is FoundationLibraryResult.Loaded)
        assertEquals("rotated-3", stored!!.sid)
        saveOk = false
        assertEquals(FoundationLibraryResult.StorageFailure, account.library(f.query))
        assertEquals("rotated-3", stored!!.sid)
        assertEquals(FoundationAccountOutcome.SignedOut, account.signOut())
        val count = f.requests.size
        assertEquals(FoundationLibraryResult.NoSession, account.library(f.query))
        assertEquals(count, f.requests.size)
    }
}
