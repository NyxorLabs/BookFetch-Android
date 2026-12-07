package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.SearchPage
import ru.nyxor.bookfetch.provider.BookProvider
import ru.nyxor.bookfetch.provider.ProviderRegistry
import ru.nyxor.bookfetch.provider.Acquisition
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.validateBooks

class ProviderSearchStateTest {
    private fun book(id: String)=BookReference("yandex","TextBook:"+id,id,kind="TextBook")

    @Test fun separateProvidersRetainIndependentResultsAndCursors() {
        val sessions=ProviderSearchSessions()
        val a=sessions.forProvider("a")
        val b=sessions.forProvider("b")
        a.results=requireNotNull(a.results.begin("first",false))
            .complete(SearchPage(listOf(BookReference("a","42","A")),"a-next"))
        b.results=requireNotNull(b.results.begin("second",false)).fail("network")
        assertSame(a,sessions.forProvider("a"))
        assertNotSame(a,b)
        assertEquals("a-next",a.results.cursor)
        assertEquals("first",a.results.activeQuery)
        assertEquals("second",b.results.activeQuery)
        assertEquals(SearchStatus.ERROR,b.results.status)
        assertEquals(SearchStatus.SUCCESS,a.results.status)
    }

    @Test(expected = CatalogFailure::class)
    fun providerCannotReturnAnotherSourcesBooks() {
        val a=object : BookProvider {
            override val id="a"
            override suspend fun search(query: String,cursor: String?)=SearchPage(emptyList())
            override suspend fun acquisitions(bookId: String)=emptyList<Acquisition>()
        }
        a.validateBooks(listOf(BookReference("b","42","Foreign")))
    }

    @Test fun resultIdentityIncludesSource() {
        val first=BookReference("a","42","A")
        val second=BookReference("b","42","B")
        val loaded=requireNotNull(SearchResults().begin("query",false))
            .complete(SearchPage(listOf(first,second,first)))
        assertEquals(listOf(first,second),loaded.books)
    }

    @Test fun registryOffersOnlySearchableProviders() {
        fun source(key: String, searchable: Boolean) = object : BookProvider {
            override val id=key
            override val supportsSearch=searchable
            override suspend fun search(query: String,cursor: String?)=SearchPage(emptyList())
            override suspend fun acquisitions(bookId: String)=emptyList<Acquisition>()
        }
        val a=source("a",true)
        val b=source("b",false)
        assertEquals(listOf(a),ProviderRegistry(listOf(a,b)).searchable())
        assertTrue(ProviderRegistry().searchable().isEmpty())
        assertFalse(a.offersDownload(BookReference("a","42","A",kind="AudioBook")))
    }

    @Test fun editedInputNeverChangesResultContextOrPagination() {
        val old=requireNotNull(SearchResults().begin("1984",false))
            .complete(SearchPage(listOf(book("one")),"next"))
        assertNull(old.begin("new query",true))
        assertEquals("1984",old.activeQuery)
        assertEquals("next",old.cursor)
        val next=requireNotNull(old.begin("1984",true))
        val combined=next.complete(SearchPage(listOf(book("one"),book("two")),"next"))
        assertEquals(listOf(book("one"),book("two")),combined.books)
        assertNull(combined.cursor)
        val fresh=requireNotNull(old.begin("new query",false))
        assertEquals("new query",fresh.activeQuery)
        assertTrue(fresh.books.isEmpty())
        assertNull(fresh.cursor)
    }
    @Test fun cancellationAndFailureAreNotEmptySuccessfulResults() {
        val loading=requireNotNull(SearchResults().begin("book",false))
        assertNull(loading.begin("another",false))
        assertNull(SearchResults().begin("   ",false))
        assertFalse(loading.isEmptySuccess)
        val cancelled=loading.cancel()
        assertFalse(cancelled.isEmptySuccess)
        assertEquals("book",cancelled.activeQuery)
        assertNotNull(cancelled.begin("book",false))
        assertFalse(loading.fail("network").isEmptySuccess)
        assertTrue(loading.complete(SearchPage(emptyList())).isEmptySuccess)
    }
    @Test fun cancelledNextPagePreservesResultsAndCursor() {
        val old=requireNotNull(SearchResults().begin("book",false))
            .complete(SearchPage(listOf(book("one")),"next"))
        val cancelled=requireNotNull(old.begin("book",true)).cancel()
        assertEquals(old.books,cancelled.books)
        assertEquals("next",cancelled.cursor)
        assertNotNull(cancelled.begin("book",true))
        assertFalse(cancelled.isEmptySuccess)
    }
    @Test fun boundedResultsPreventUnboundedPagination() {
        val loaded=requireNotNull(SearchResults().begin("book",false))
            .complete(SearchPage((1..501).map { book(it.toString()) },"next"))
        assertEquals(500,loaded.books.size)
        assertNull(loaded.cursor)
    }
}
