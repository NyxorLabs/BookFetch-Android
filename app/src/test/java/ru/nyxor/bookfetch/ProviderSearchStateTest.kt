package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.SearchPage
import ru.nyxor.bookfetch.provider.BookProvider
import ru.nyxor.bookfetch.provider.ProviderRegistry
import ru.nyxor.bookfetch.provider.Acquisition
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.validateBooks

class ProviderSearchStateTest {
    private fun book(id: String)=BookReference("yandex","TextBook:"+id,id,kind="TextBook")

    @Test fun categoryCountsAndPaginationUseOnlyUniqueLoadedResults() {
        val known=listOf(BookKind.TEXT,BookKind.SERIAL,BookKind.AUDIO,BookKind.COMIC,BookKind.SERIES)
        val rows=(known+BookKind.UNKNOWN).map { BookReference("a",it,it,kind=it) }
        val state=ProviderSearchState()
        state.category=SearchCategory.AUDIO
        val first=requireNotNull(state.results.begin("first",false))
            .complete(SearchPage(listOf(rows[0],rows[1],rows[0]),"next"))
        assertTrue(first.noCategoryMatches(state.category))
        assertEquals(0,first.count(state.category))
        assertEquals("next",first.cursor)
        state.results=requireNotNull(first.begin("first",true)).complete(SearchPage(rows,"last"))
        val results=state.results
        assertEquals(6,results.count(SearchCategory.ALL))
        assertEquals(2,results.count(SearchCategory.TEXT_ALL))
        for ((category,kind) in listOf(SearchCategory.TEXT to BookKind.TEXT,
            SearchCategory.SERIAL to BookKind.SERIAL,SearchCategory.AUDIO to BookKind.AUDIO,
            SearchCategory.COMIC to BookKind.COMIC,SearchCategory.SERIES to BookKind.SERIES)) {
            assertEquals(1,results.count(category))
            assertEquals(kind,results.visible(category).single().kind)
        }
        assertTrue(results.visible(SearchCategory.ALL).any { it.kind==BookKind.UNKNOWN })
        assertEquals("last",results.cursor)
        assertEquals(SearchCategory.entries.toList(),SearchCategory.options(known.toSet()))
        assertEquals(listOf(SearchCategory.ALL,SearchCategory.TEXT),SearchCategory.options(setOf(BookKind.TEXT)))
        assertEquals(listOf(SearchCategory.ALL),SearchCategory.options(emptySet()))
        assertEquals(SearchCategory.ALL,state.effectiveCategory(setOf(BookKind.TEXT)))
        assertEquals(SearchCategory.AUDIO,state.effectiveCategory(known.toSet()))
        state.results=requireNotNull(results.begin("new query",false))
        assertTrue(state.results.books.isEmpty())
        assertNull(state.results.cursor)
        assertEquals(SearchCategory.AUDIO,state.category)
    }

    @Test fun separateProvidersRetainIndependentResultsAndCursors() {
        val sessions=ProviderSearchSessions()
        val a=sessions.forProvider("a")
        val b=sessions.forProvider("b")
        a.category=SearchCategory.SERIES
        b.category=SearchCategory.AUDIO
        a.results=requireNotNull(a.results.begin("first",false))
            .complete(SearchPage(listOf(BookReference("a","42","A")),"a-next"))
        b.results=requireNotNull(b.results.begin("second",false)).fail("network")
        assertSame(a,sessions.forProvider("a"))
        assertNotSame(a,b)
        assertEquals(SearchCategory.SERIES,sessions.forProvider("a").category)
        assertEquals(SearchCategory.AUDIO,sessions.forProvider("b").category)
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
    @Test fun pageProgressTracksSuccessfulPagesNotUniqueRows() {
        val first=requireNotNull(SearchResults().begin("query",false))
            .complete(SearchPage((1..10).map { book(it.toString()) },"10",2040,10))
        assertEquals(1,first.loadedPages)
        assertEquals(2040,first.totalItems)
        assertEquals(204,first.totalPages)
        val pending=requireNotNull(first.begin("query",true))
        assertEquals(1,pending.cancel().loadedPages)
        assertEquals(1,pending.fail("network").loadedPages)
        val second=pending.complete(SearchPage((10..19).map { book(it.toString()) },"20",2040,10))
        assertEquals(19,second.books.size)
        assertEquals(2,second.loadedPages)
        assertEquals(204,second.totalPages)
        val fresh=requireNotNull(second.begin("new query",false))
        assertEquals(0,fresh.loadedPages)
        assertNull(fresh.totalItems)
        assertNull(fresh.totalPages)
    }

    @Test fun totalsRemainUnknownWhenNotSuppliedAndSinglePageWorks() {
        val old=requireNotNull(SearchResults().begin("query",false))
            .complete(SearchPage(listOf(book("one"))))
        assertNull(old.totalItems)
        assertNull(old.totalPages)
        val one=requireNotNull(SearchResults().begin("query",false))
            .complete(SearchPage(listOf(book("one")),totalItems=1))
        assertEquals(1,one.totalPages)
        val partial=requireNotNull(SearchResults().begin("query",false))
            .complete(SearchPage(listOf(book("one")),"next",100,1))
        val different=requireNotNull(partial.begin("query",true))
            .complete(SearchPage(listOf(book("two"),book("three")),"later",100,2))
        assertNull(different.totalPages)
    }

    @Test fun explicitServerPaginationCanContinueBeyondLegacyLimit() {
        val first=requireNotNull(SearchResults().begin("query",false,limit=null))
            .complete(SearchPage((1..500).map { book(it.toString()) },"500",2040,500))
        assertEquals(500,first.books.size)
        assertEquals("500",first.cursor)
        val second=requireNotNull(first.begin("query",true))
            .complete(SearchPage((501..510).map { book(it.toString()) },"510",2040,10))
        assertEquals(510,second.books.size)
        assertEquals("510",second.cursor)
        val repeated=requireNotNull(second.begin("query",true))
            .complete(SearchPage(emptyList(),"500"))
        assertNull(repeated.cursor)
        assertEquals(510,repeated.books.size)
    }

    @Test fun searchOptionsAndOpaqueCursorBelongToOneQuery() {
        val request=ru.nyxor.bookfetch.provider.SearchRequest("  fixture  ",
            category=ru.nyxor.bookfetch.provider.SearchType.AUDIO,
            filters=setOf(ru.nyxor.bookfetch.provider.SearchFilter.SUBSCRIPTION))
        val first=requireNotNull(SearchResults().begin(request,false))
        assertEquals(request.copy(query="fixture"),first.pendingRequest())
        val loaded=first.complete(ru.nyxor.bookfetch.provider.SearchResponse(
            listOf(BookReference("a","42","Audio",kind=BookKind.AUDIO)),
            nextCursor="opaque-page-token",totalCount=20,
            categoryCounts=mapOf(ru.nyxor.bookfetch.provider.SearchType.AUDIO to 20),
            availableFilters=setOf(ru.nyxor.bookfetch.provider.SearchFilter.SUBSCRIPTION)))
        assertNull(loaded.begin(request.copy(filters=emptySet()),true))
        assertNull(loaded.begin(request.copy(category=ru.nyxor.bookfetch.provider.SearchType.ALL),true))
        assertNull(loaded.begin(request.copy(query="different"),true))
        assertNull(loaded.begin(request.copy(pageSize=20),true))
        val pending=requireNotNull(loaded.begin(request,true))
        assertEquals(request.copy(query="fixture",cursor="opaque-page-token"),pending.pendingRequest())
        val next=pending.complete(ru.nyxor.bookfetch.provider.SearchResponse(emptyList(),nextCursor="next"))
        assertEquals(loaded.categoryCounts,next.categoryCounts)
        assertEquals(loaded.availableFilters,next.availableFilters)
        assertNull(requireNotNull(next.begin(request.copy(filters=emptySet()),false)).categoryCounts)
    }

    @Test fun boundedResultsPreventUnboundedPagination() {
        val loaded=requireNotNull(SearchResults().begin("book",false))
            .complete(SearchPage((1..501).map { book(it.toString()) },"next"))
        assertEquals(500,loaded.books.size)
        assertNull(loaded.cursor)
    }
}
