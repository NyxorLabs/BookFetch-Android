package ru.nyxor.bookfetch.provider.litres

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.CatalogFailure
import kotlinx.coroutines.runBlocking

class LitresNativeCatalogTest {
    private fun fixture(rows: JSONArray, pages: Int = 1): JSONObject =
        JSONObject().put("success", true).put("search_arts",
            JSONObject().put("success", true).put("pages", pages).put("arts", rows))

    @Test fun requestUsesDocumentedSearchAndRequiresApiAuthorization() {
        val fields = mapOf("app" to "fixture", "time" to "fixture", "sha" to "fixture", "sid" to "fixture")
        val request = LitresCatalogProtocol.request("  Test title  ", 20, fields)
        val call = request.getJSONArray("requests").getJSONObject(0)
        assertEquals("r_search_arts", call.getString("func"))
        assertEquals("Test title", call.getJSONObject("param").getString("q"))
        assertEquals(20, call.getJSONObject("param").getJSONArray("limit").getInt(0))
        assertEquals("auth", assertThrows(CatalogFailure::class.java) {
            LitresCatalogProtocol.request("Test", 0, fields - "sid")
        }.code)
    }

    @Test fun normalizesTextAudioAndDoesNotAssumePdfIsComic() {
        val rows = JSONArray("""[
          {"id":"1234","title":"Fixture text","type":"0","available":"1","cover_w":"200",
           "persons":[{"type":"0","full_name":"Author"},{"type":"1","full_name":"Translator"}]},
          {"id":"1235","title":"Fixture audio","type":1,"persons":[{"type":6,"full_name":"Reader"}]},
          {"id":"1236","title":"Fixture PDF","type":4},
          {"id":"bad","title":"Invalid id","type":0}
        ]""")
        val page = LitresCatalogProtocol.normalize(fixture(rows), 0)
        assertEquals(listOf(BookKind.TEXT, BookKind.AUDIO, BookKind.UNKNOWN), page.books.map { it.kind })
        assertEquals(listOf("Author"), page.books.first().authors)
        assertEquals(listOf("Translator"), page.books.first().translators)
        assertEquals(listOf("Reader"), page.books[1].narrators)
        assertEquals("https://cv3.litres.ru/pub/c/cover_200/1234.jpg", page.books.first().coverUrl)
        assertNull(page.nextCursor)
    }

    @Test fun paginationAndProviderContractUseInjectedTransport() = runBlocking {
        var calls = 0
        val catalog = LitresCatalog(LitresNativeSearchTransport { query, offset, limit ->
            calls++
            assertEquals("Fixture", query)
            assertEquals(0, offset)
            assertEquals(20, limit)
            fixture(JSONArray().apply { for (i in 1..20) put(JSONObject()
                .put("id", i.toString()).put("title", "Fixture $i").put("type", 0)) }, 2)
        })
        assertTrue(catalog.supportsSearch)
        val result = catalog.search("Fixture", null)
        assertEquals(20, result.books.size)
        assertEquals("20", result.nextCursor)
        assertEquals(1, calls)
        assertFalse(catalog.offersDownload(result.books.first()))
        Unit
    }

    @Test fun refusalsAndInvalidResponsesAreNotEmptySearchResults() {
        val denied = JSONObject("""{"success":false,"error_code":101043}""")
        assertEquals("auth", assertThrows(CatalogFailure::class.java) {
            LitresCatalogProtocol.normalize(denied, 0)
        }.code)
        assertEquals("invalid", assertThrows(CatalogFailure::class.java) {
            LitresCatalogProtocol.normalize(JSONObject("""{"success":true}"""), 0)
        }.code)
    }

    @Test fun publicCoverPolicyRejectsUnrelatedUrlsAndCredentials() {
        val catalog = LitresCatalog()
        val valid = "https://cv3.litres.ru/pub/c/cover_200/1234.jpg"
        assertEquals(valid, catalog.publicCoverUrl(valid))
        assertNull(catalog.publicCoverUrl("$valid?sid=fixture"))
        assertNull(catalog.publicCoverUrl("https://cv3.litres.ru.evil.invalid/pub/c/cover_200/1234.jpg"))
        assertNull(catalog.publicCoverUrl("https://cv3.litres.ru@evil.invalid/pub/c/cover_200/1234.jpg"))
    }
}
