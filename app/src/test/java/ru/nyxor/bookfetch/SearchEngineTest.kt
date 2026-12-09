package ru.nyxor.bookfetch

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class SearchEngineTest {
    private open class Legacy: BookProvider {
        override val id="fixture"
        val calls=mutableListOf<Pair<String,String?>>()
        override suspend fun search(query: String,cursor: String?): SearchPage {
            calls.add(query to cursor)
            return SearchPage(listOf(BookReference(id,"1","Book",kind=BookKind.TEXT)),
                "opaque",totalItems=100,pageSize=10)
        }
        override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
    }

    private class Modern: Legacy() {
        override val searchCapabilities=SearchCapabilities(
            serverCategories=setOf(SearchType.ALL,SearchType.AUDIO,SearchType.AUTHOR),
            filters=setOf(SearchFilter.SUBSCRIPTION),
            sorts=setOf(SearchSort.RELEVANCE,SearchSort.NEWEST),
            pageSizeRange=1..30)
        val requests=mutableListOf<SearchRequest>()
        var fail: String?=null
        var item=BookReference(id,"1","Audio",kind=BookKind.AUDIO)
        var count: Int?=20
        override suspend fun search(request: SearchRequest): SearchResponse {
            requests.add(request)
            fail?.let { throw CatalogFailure(it) }
            return SearchResponse(listOf(item),"opaque",count,
                categoryCounts=mapOf(SearchType.AUDIO to 20,SearchType.AUTHOR to 0),
                availableFilters=setOf(SearchFilter.SUBSCRIPTION),pageSize=10)
        }
    }

    @Test fun legacyAdapterPreservesQueryCursorAndKnownMetadata()=runBlocking {
        val source=Legacy()
        val response=SearchEngine.execute(source,SearchRequest("  title  ",cursor="opaque"))
        assertEquals(listOf("title" to "opaque"),source.calls)
        assertEquals("1",response.items.single().id)
        assertEquals(100,response.totalCount)
        assertEquals(10,response.pageSize)
        assertNull(response.categoryCounts)
        assertNull(response.availableFilters)
    }

    @Test fun existingScreenKeepsLegacySearchEvenForMigratedProvider() = runBlocking {
        val source = Modern()
        val result = SearchEngine.executeLegacy(source, SearchRequest(" fixture ", cursor = "opaque"))
        assertEquals(listOf("fixture" to "opaque"), source.calls)
        assertTrue(source.requests.isEmpty())
        assertEquals(BookKind.TEXT, result.items.single().kind)
        assertThrows(CatalogFailure::class.java) {
            runBlocking { SearchEngine.executeLegacy(source, SearchRequest("fixture", SearchType.AUDIO)) }
        }
        assertEquals(1, source.calls.size)
        Unit
    }

    @Test fun unsupportedOptionsNeverReachLegacyTransport() {
        val source=Legacy()
        for (request in listOf(SearchRequest("fixture",category=SearchType.AUDIO),
            SearchRequest("fixture",filters=setOf(SearchFilter.SUBSCRIPTION)),
            SearchRequest("fixture",sort=SearchSort.NEWEST),SearchRequest("fixture",pageSize=10))) {
            val failure=assertThrows(CatalogFailure::class.java) {
                runBlocking { SearchEngine.execute(source,request) }
            }
            assertEquals("unavailable",failure.code)
        }
        assertTrue(source.calls.isEmpty())
        assertThrows(CatalogFailure::class.java) {
            runBlocking { source.search(SearchRequest("fixture",category=SearchType.AUTHOR)) }
        }
        assertTrue(source.calls.isEmpty())
    }

    @Test fun modernProviderReceivesAllNormalizedOptionsWithoutLegacyFallback()=runBlocking {
        val source=Modern()
        val request=SearchRequest(" fixture ",SearchType.AUDIO,setOf(SearchFilter.SUBSCRIPTION),
            SearchSort.NEWEST,"opaque",10)
        val response=SearchEngine.execute(source,request)
        assertEquals(listOf(request.copy(query="fixture")),source.requests)
        assertEquals(0,response.categoryCounts?.get(SearchType.AUTHOR))
        assertEquals(20,response.totalCount)
        assertTrue(source.calls.isEmpty())
    }

    @Test fun providerFailureAndInvalidResponsesNeverTriggerFallback() {
        val source=Modern()
        val request=SearchRequest("fixture",category=SearchType.AUDIO)
        source.fail="rate"
        assertEquals("rate",assertThrows(CatalogFailure::class.java) {
            runBlocking { SearchEngine.execute(source,request) }
        }.code)
        source.fail=null
        source.item=source.item.copy(providerId="foreign")
        assertThrows(CatalogFailure::class.java) { runBlocking { SearchEngine.execute(source,request) } }
        source.item=source.item.copy(providerId=source.id,kind=BookKind.TEXT)
        assertThrows(CatalogFailure::class.java) { runBlocking { SearchEngine.execute(source,request) } }
        source.item=source.item.copy(kind=BookKind.AUDIO)
        source.count=-1
        assertThrows(CatalogFailure::class.java) { runBlocking { SearchEngine.execute(source,request) } }
        assertTrue(source.calls.isEmpty())
        assertEquals(4,source.requests.size)
    }
}
