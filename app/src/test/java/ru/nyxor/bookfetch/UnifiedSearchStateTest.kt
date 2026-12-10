package ru.nyxor.bookfetch

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class UnifiedSearchStateTest {
    private class Fixture(override val id: String,
        override val searchCapabilities: SearchCapabilities=SearchCapabilities(),
        val kind: String=BookKind.TEXT,
        val counts: Map<SearchType,Int>?=null): BookProvider {
        val requests=java.util.Collections.synchronizedList(mutableListOf<SearchRequest>())
        override suspend fun search(query: String,cursor: String?): SearchPage=error("Unexpected legacy search")
        override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
        override suspend fun search(request: SearchRequest): SearchResponse {
            requests.add(request)
            return SearchResponse(listOf(BookReference(id,if(request.cursor==null) "same" else "next","Book",kind=kind)),
                if(request.cursor==null) "next-"+id else null,totalCount=2,categoryCounts=counts)
        }
    }

    @Test fun savedSelectionUsesOnlyInstalledSourcesAndNeverBecomesEmpty() {
        val a=Fixture("a")
        val b=Fixture("b")
        assertEquals(setOf("a","b"),effectiveSearchSources(null,listOf(a,b)))
        assertEquals(setOf("b"),effectiveSearchSources(setOf("b","removed"),listOf(a,b)))
        assertEquals(setOf("a","b"),effectiveSearchSources(setOf("removed"),listOf(a,b)))
        assertTrue(effectiveSearchSources(null,emptyList()).isEmpty())
    }

    @Test fun filterGroupsReplaceOnlyConflictingValues() {
        val caps=listOf(SearchCapabilities(mutuallyExclusiveFilters=listOf(
            setOf(SearchFilter.FORMAT_TEXT,SearchFilter.FORMAT_AUDIO),
            setOf(SearchFilter.LANGUAGE_RU,SearchFilter.LANGUAGE_EN))))
        val selected=setOf(SearchFilter.FORMAT_TEXT,SearchFilter.LANGUAGE_RU,SearchFilter.HIGH_RATED)
        val changed=toggleUnifiedFilter(selected,SearchFilter.FORMAT_AUDIO,caps)
        assertEquals(setOf(SearchFilter.FORMAT_AUDIO,SearchFilter.LANGUAGE_RU,SearchFilter.HIGH_RATED),changed)
        assertEquals(setOf(SearchFilter.FORMAT_AUDIO,SearchFilter.HIGH_RATED),
            toggleUnifiedFilter(changed,SearchFilter.LANGUAGE_RU,caps))
    }

    @Test fun unifiedIdentityCannotCollideAcrossProviders() {
        assertNotEquals(unifiedBookKey(BookReference("a","same","Book")),
            unifiedBookKey(BookReference("b","same","Book")))
        assertNotEquals(unifiedBookKey(BookReference("a","b:1","Book")),
            unifiedBookKey(BookReference("a:b","1","Book")))
    }

    @Test fun searchOptionsAreFrozenAndPagingUsesOnlyRequestedSource()=runBlocking {
        withTimeout(5000) {
            val a=Fixture("a")
            val b=Fixture("b")
            val registry=ProviderRegistry(listOf(a,b))
            val session=UnifiedSearchSession()
            val ids=setOf("a","b")
            session.start(registry,ids," fixture ",this)
            while(session.busy) yield()
            assertEquals(2,session.snapshot!!.books.size)
            assertFalse(session.changed("fixture",ids))
            session.category=SearchType.AUDIO
            assertTrue(session.changed("fixture",ids))
            session.more(registry,ids,"fixture",setOf("a"),false,this)
            assertEquals(1,a.requests.size)
            session.category=SearchType.ALL
            session.more(registry,ids,"fixture",setOf("a"),false,this)
            while(session.busy) yield()
            assertEquals(listOf(null,"next-a"),a.requests.map { it.cursor })
            assertEquals(1,b.requests.size)
            assertEquals(3,session.snapshot!!.books.size)
            assertTrue(session.changed("fixture",setOf("a")))
            session.clear()
            assertNull(session.snapshot)
        }
        Unit
    }

    @Test fun refiningUsesSubmittedQueryAndNewFirstPage()=runBlocking {
        withTimeout(5000) {
            val a=Fixture("a",SearchCapabilities(filters=setOf(SearchFilter.HIGH_RATED)))
            val b=Fixture("b")
            val registry=ProviderRegistry(listOf(a,b))
            val session=UnifiedSearchSession()
            val ids=setOf("a","b")
            session.start(registry,ids,"first",this)
            while(session.busy) yield()
            assertTrue(session.canRefine(registry,setOf(SearchFilter.HIGH_RATED)))
            session.category=SearchType.AUDIO
            assertTrue(session.refine(registry,setOf(SearchFilter.HIGH_RATED),this))
            while(session.busy) yield()
            assertEquals(SearchRequest("first",filters=setOf(SearchFilter.HIGH_RATED)),a.requests.last())
            assertEquals(1,b.requests.size)
            assertEquals("unavailable",session.snapshot!!.sources.getValue("b").results.error)
            assertEquals(setOf(SearchFilter.HIGH_RATED),session.filters)
            assertTrue(session.changed("edited",ids))
            session.category=SearchType.ALL
            assertFalse(session.changed("first",ids))
            session.more(registry,ids,"first",setOf("a"),false,this)
            while(session.busy) yield()
            assertEquals("next-a",a.requests.last().cursor)
            assertEquals(setOf(SearchFilter.HIGH_RATED),a.requests.last().filters)
            assertTrue(session.refine(registry,emptySet(),this))
            while(session.busy) yield()
            assertEquals(SearchRequest("first"),a.requests.last())
            assertEquals(2,b.requests.size)
            session.start(registry,ids,"second",this)
            while(session.busy) yield()
            assertEquals(SearchRequest("second"),a.requests.last())
            assertTrue(session.filters.isEmpty())
        }
        Unit
    }

    @Test fun categoryCountsAreScopedToOneUnfilteredServerQuery()=runBlocking {
        withTimeout(5000) {
            val counts=mapOf(SearchType.ALL to 200,SearchType.AUDIO to 68)
            val a=Fixture("a",SearchCapabilities(filters=setOf(SearchFilter.HIGH_RATED)),counts=counts)
            val b=Fixture("b")
            val registry=ProviderRegistry(listOf(a,b))
            val session=UnifiedSearchSession()
            session.start(registry,setOf("a"),"fixture",this)
            while(session.busy) yield()
            assertEquals(counts,unifiedCategoryCounts(session.snapshot,"fixture",setOf("a")))
            assertTrue(unifiedCategoryCounts(session.snapshot,"other",setOf("a")).isEmpty())
            assertTrue(unifiedCategoryCounts(session.snapshot,"fixture",setOf("a","b")).isEmpty())
            assertTrue(session.refine(registry,setOf(SearchFilter.HIGH_RATED),this))
            while(session.busy) yield()
            assertTrue(unifiedCategoryCounts(session.snapshot,"fixture",setOf("a")).isEmpty())
        }
        Unit
    }

    @Test fun unsupportedSourceIsReportedWithoutBroaderFallback()=runBlocking {
        withTimeout(5000) {
            val a=Fixture("a")
            val b=Fixture("b",SearchCapabilities(serverCategories=setOf(SearchType.ALL,SearchType.AUDIO)),BookKind.AUDIO)
            val session=UnifiedSearchSession()
            session.category=SearchType.AUDIO
            session.start(ProviderRegistry(listOf(a,b)),setOf("a","b"),"fixture",this)
            while(session.busy) yield()
            assertTrue(a.requests.isEmpty())
            assertEquals("unavailable",session.snapshot!!.sources.getValue("a").results.error)
            assertEquals(listOf("b"),session.snapshot!!.books.map { it.providerId })
        }
        Unit
    }
}
