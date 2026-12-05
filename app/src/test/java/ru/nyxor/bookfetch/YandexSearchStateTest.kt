package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.SearchPage

class YandexSearchStateTest {
    private fun book(id: String)=BookReference("yandex","TextBook:"+id,id,kind="TextBook")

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
