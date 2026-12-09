package ru.nyxor.bookfetch.provider.litres

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.CatalogFailure

class LitresPublicCatalogTest {
    private val html = """
        <a href="/book/a/name-299072/"><img alt="Fixture title"></a>
        <a href="/book/a/name-299072/">Duplicate</a>
        <a href="/audiobook/a/name-33579126/">Audio title</a>
        <a href="https://evil.invalid/book/a/name-3/">Bad</a>
    """.trimIndent()
    private fun book() = LitresPublicProtocol.searchPage(html).books.first()

    @Test fun searchPreservesEditionsAndRejectsForeignLinks() {
        val page = LitresPublicProtocol.searchPage(html)
        assertEquals(listOf("299072", "33579126"), page.books.map { it.id })
        assertEquals(listOf(BookKind.TEXT, BookKind.AUDIO), page.books.map { it.kind })
        assertEquals("Fixture title", page.books.first().title)
        assertNull(page.nextCursor)
    }

    @Test fun detailsMatchEditionAndExtractMetadata() {
        val result = LitresPublicProtocol.enrich(book(), """
            <script type="application/ld+json">{"@type":"Book","url":"/book/a/name-299072/",
             "name":"New title","author":[{"name":"Author"}],"readBy":{"name":"Reader"},
             "translator":"Translator","image":"/pub/c/cover/299072.jpg"}</script>
        """.trimIndent())
        assertEquals("New title", result.title)
        assertEquals(listOf("Author"), result.authors)
        assertEquals(listOf("Reader"), result.narrators)
        assertEquals(listOf("Translator"), result.translators)
        assertEquals("https://cdn.litres.ru/pub/c/cover/299072.jpg", result.coverUrl)
    }

    @Test fun unrelatedStructuredDataIsNotUsed() {
        val result = LitresPublicProtocol.enrich(book(), """
            <script type="application/ld+json">{"@type":"Book","url":"/book/a/name-3/",
             "name":"Fixture title","author":"Wrong","genre":"Манга"}</script>
        """.trimIndent())
        assertEquals(emptyList<String>(), result.authors)
        assertEquals(BookKind.TEXT, result.kind)
    }

    @Test fun genreSectionRecognizesComicButNotNavigation() {
        val comic = """<h4>Жанры и теги</h4><a href="/genre/rumanga-1/">Руманга и рукомиксы</a><h2>Other</h2>"""
        assertEquals(BookKind.COMIC, LitresPublicProtocol.enrich(book(), comic).kind)
        assertEquals(BookKind.COMIC, LitresPublicProtocol.enrich(book().copy(kind = BookKind.UNKNOWN), comic).kind)
        val other = """<nav><a href="/genre/manga-1/">Манга</a></nav><h4>Жанры и теги</h4><a href="/genre/other-2/">История</a><h2>Related</h2><a href="/genre/comics-3/">Комиксы</a> PDF"""
        assertEquals(BookKind.TEXT, LitresPublicProtocol.enrich(book(), other).kind)
        assertEquals(BookKind.AUDIO, LitresPublicProtocol.enrich(
            LitresPublicProtocol.searchPage(html).books[1], comic).kind)
    }

    @Test fun structuredGenreAndWrongCanonical() {
        val metadata = """<script type="application/ld+json">{"@type":"Book","url":"/book/a/name-299072/","genre":["Манга"]}</script>"""
        assertEquals(BookKind.COMIC, LitresPublicProtocol.enrich(book(), metadata).kind)
        assertEquals(BookKind.TEXT, LitresPublicProtocol.enrich(book(),
            """<link rel="canonical" href="/book/a/other-3/">""" + metadata).kind)
    }

    @Test fun libraryEnrichmentPreservesCollectionsAndExistingMetadata() {
        val unknown = book().copy(kind = BookKind.UNKNOWN, authors = listOf("Library author"))
        val audio = LitresPublicProtocol.searchPage(html).books[1]
        val library = FoundationLibrary(
            FoundationLibraryPage(listOf(unknown, audio), false),
            FoundationLibraryPage(listOf(unknown), true))
        var calls = 0
        val catalog = LitresPublicCatalog(LitresPublicHtmlTransport {
            calls++
            """<h4>Жанры и теги</h4><a href="/genre/manga-1/">Манга</a>"""
        }, {})
        val result = runBlocking { catalog.enrichUnknown(library) }
        assertEquals(1, calls)
        assertFalse(result.incomplete)
        assertEquals(BookKind.COMIC, result.library.inProgress.books.first().kind)
        assertEquals(BookKind.COMIC, result.library.library.books.single().kind)
        assertEquals(listOf("Library author"), result.library.books.first().authors)
        assertEquals(audio, result.library.inProgress.books[1])
        assertEquals(true, result.library.library.hasNextPage)
        assertFalse(result.library.complete)
    }

    @Test fun failedLibraryEnrichmentRetainsBooksAndStopsRequests() {
        val first = book().copy(kind = BookKind.UNKNOWN)
        val second = first.copy(id = "3", sourceUrl = "https://www.litres.ru/book/a/other-3/")
        val library = FoundationLibrary(FoundationLibraryPage(listOf(first, second), false),
            FoundationLibraryPage(emptyList(), false))
        var calls = 0
        val catalog = LitresPublicCatalog(LitresPublicHtmlTransport {
            calls++
            throw CatalogFailure("rate")
        }, {})
        val result = runBlocking { catalog.enrichUnknown(library) }
        assertEquals(1, calls)
        assertTrue(result.incomplete)
        assertEquals(library.books, result.library.books)
    }

    @Test fun invalidUrlsAndCursorAreRejected() {
        for (url in listOf("https://evil.invalid/book/a/x-1/", "https://www.litres.ru@evil.invalid/book/a/x-1/",
            "http://www.litres.ru/book/a/x-1/")) assertNull(LitresPublicProtocol.publicUrl(url))
        val catalog = LitresPublicCatalog(LitresPublicHtmlTransport { error("Unexpected request") })
        assertNull(catalog.publicSourceUrl(book().copy(id = "3")))
        assertThrows(CatalogFailure::class.java) { runBlocking { catalog.search("fixture", "1") }; Unit }
    }

    @Test fun sequentialTransportEncodesQueryAndStopsOnFailure() {
        val requests = mutableListOf<HttpUrl>()
        var paced = 0
        val catalog = LitresPublicCatalog(LitresPublicHtmlTransport { url ->
            requests.add(url)
            if (requests.size == 1) html else "<html></html>"
        }, { paced++ })
        val result = runBlocking { catalog.search("книга & автор") }
        assertEquals(2, result.books.size)
        assertEquals("книга & автор", requests[0].queryParameter("q"))
        assertEquals(3, requests.size)
        assertEquals(2, paced)
        assertFalse(catalog.offersDownload(result.books.first()))
        var failures = 0
        val refused = LitresPublicCatalog(LitresPublicHtmlTransport {
            failures++
            if (failures == 1) html else throw CatalogFailure("rate")
        }, {})
        assertThrows(CatalogFailure::class.java) { runBlocking { refused.search("fixture") }; Unit }
        assertEquals(2, failures)
    }
}
