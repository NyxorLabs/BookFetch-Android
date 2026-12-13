package ru.nyxor.bookfetch

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class MultiSearchEngineTest {
    private class Fixture(
        override val id: String,
        override val supportsSearch: Boolean = true,
        override val maxLoadedSearchResults: Int? = null,
        override val searchCapabilities: SearchCapabilities = SearchCapabilities(),
        private val response: suspend (SearchRequest) -> SearchResponse
    ): BookProvider {
        val requests = java.util.Collections.synchronizedList(mutableListOf<SearchRequest>())
        override suspend fun search(query: String,cursor: String?): SearchPage =
            error("Unexpected legacy entry")
        override suspend fun acquisitions(bookId: String): List<Acquisition> =
            error("Unexpected acquisition")
        override suspend fun search(request: SearchRequest): SearchResponse {
            requests.add(request)
            return response(request)
        }
    }

    private fun page(id: String, cursor: String? = null, total: Int? = 1,
        bookId: String = "same", kind: String = BookKind.TEXT) =
        SearchResponse(listOf(BookReference(id,bookId,"Fixture book",kind=kind)),
            nextCursor=cursor,totalCount=total)

    private suspend fun MultiSearchBatch.finish(): MultiSearchState =
        updates().toList().fold(state) { current,update -> current.apply(update) }

    @Test fun fastSourceArrivesBeforeSlowAndBothEditionsSurvive() = runBlocking {
        withTimeout(5000) {
            val slowStarted=CompletableDeferred<Unit>()
            val release=CompletableDeferred<Unit>()
            val a=Fixture("a") { slowStarted.complete(Unit);release.await();page("a") }
            val b=Fixture("b") { page("b") }
            val registry=ProviderRegistry(listOf(a,b))
            val batch=MultiSearchEngine.start(registry,setOf("a","b"),SearchRequest(" fixture "))
            val updates=Channel<SourceSearchUpdate>(Channel.UNLIMITED)
            val collecting=launch { batch.updates().collect { updates.send(it) } }
            try {
                slowStarted.await()
                val first=updates.receive()
                assertEquals("b",first.providerId)
                val partial=batch.state.apply(first)
                assertEquals(listOf("b"),partial.books.map { it.providerId })
                assertTrue(partial.isLoading)
                assertNull(partial.totalCount)
                release.complete(Unit)
                val done=partial.apply(updates.receive())
                collecting.join()
                assertFalse(done.isLoading)
                assertEquals(listOf("a","b"),done.books.map { it.providerId })
                assertEquals(listOf("same","same"),done.books.map { it.id })
                assertEquals(2L,done.totalCount)
                assertEquals(listOf("b"),done.visible("b").map { it.providerId })
                assertEquals(listOf(SearchRequest("fixture")),a.requests)
            } finally { collecting.cancel();release.complete(Unit) }
        }
        Unit
    }

    @Test fun combinedResultsRankExactTitlesAndAlternateEquivalentMatches() = runBlocking {
        val a = Fixture("a") {
            SearchResponse(listOf(
                BookReference("a","weak","Unrelated",authors=listOf("Other")),
                BookReference("a","exact1","Ёлка!"),
                BookReference("a","exact2","Елка"),
                BookReference("a","credit","Winter stories",authors=listOf("Елка")),
                BookReference("a","phrase","Большая ёлка")
            ))
        }
        val b = Fixture("b") {
            SearchResponse(listOf(
                BookReference("b","exact1","ЕЛКА"),
                BookReference("b","exact2","Елка"),
                BookReference("b","phrase","Новая ёлка"),
                BookReference("b","weak","Other title")
            ))
        }
        val registry = ProviderRegistry(listOf(a,b))
        val done = MultiSearchEngine.start(registry,setOf("b","a"),SearchRequest("ёлка")).finish()
        assertEquals(listOf("a:exact1","b:exact1","a:exact2","b:exact2",
            "a:credit","a:phrase","b:phrase","a:weak","b:weak"),
            done.books.map { it.providerId+":"+it.id })
        assertEquals(listOf("weak","exact1","exact2","credit","phrase"),done.visible("a").map { it.id })
        assertEquals(9,done.books.size)
        val single = MultiSearchEngine.start(registry,setOf("a"),SearchRequest("ёлка")).finish()
        assertEquals(single.visible("a"),single.books)
    }

    @Test fun combinedResultsRecognizeReversedAuthorAndNarratorNames() = runBlocking {
        val a = Fixture("a") {
            SearchResponse(listOf(
                BookReference("a","weak","Пётр"),
                BookReference("a","author","Book",authors=listOf("Пётр Иванов")),
                BookReference("a","narrator","Audio",narrators=listOf("Петр Иванов"))
            ))
        }
        val b = Fixture("b") {
            SearchResponse(listOf(
                BookReference("b","person","Иванов Петр",kind=BookKind.PERSON),
                BookReference("b","title","Иванов Пётр: биография")
            ))
        }
        val done = MultiSearchEngine.start(ProviderRegistry(listOf(a,b)),setOf("a","b"),
            SearchRequest("Иванов Пётр")).finish()
        assertEquals(listOf("person","author","narrator","title","weak"),done.books.map { it.id })
    }

    @Test fun combinedPaginationRetainsEveryEditionAndSourceCursor() = runBlocking {
        val a = Fixture("a") { request ->
            if(request.cursor==null) SearchResponse(listOf(BookReference("a","a1","Related")),nextCursor="a-next")
            else SearchResponse(listOf(BookReference("a","same","Exact")))
        }
        val b = Fixture("b") { request ->
            if(request.cursor==null) SearchResponse(listOf(BookReference("b","same","Exact")),nextCursor="b-next")
            else SearchResponse(listOf(BookReference("b","b2","Exact")))
        }
        val registry = ProviderRegistry(listOf(a,b))
        val first = MultiSearchEngine.start(registry,setOf("a","b"),SearchRequest("Exact")).finish()
        assertEquals(listOf("b:same","a:a1"),first.books.map { it.providerId+":"+it.id })
        val next = MultiSearchEngine.more(registry,first,setOf("a")).finish()
        assertEquals(listOf("a:same","b:same","a:a1"),next.books.map { it.providerId+":"+it.id })
        assertEquals("b-next",next.sources.getValue("b").results.cursor)
        assertEquals(1,b.requests.size)
        val done = MultiSearchEngine.more(registry,next,setOf("b")).finish()
        assertEquals(listOf("a:same","b:same","b:b2","a:a1"),done.books.map { it.providerId+":"+it.id })
        assertEquals(listOf(null,"a-next"),a.requests.map { it.cursor })
        assertEquals(listOf(null,"b-next"),b.requests.map { it.cursor })
    }

    @Test fun errorsAndRetryAreIndependentAndTotalsRemainUnknown() = runBlocking {
        var fail=true
        val a=Fixture("a") {
            if (fail) throw CatalogFailure("network")
            page("a",total=null)
        }
        val b=Fixture("b") { page("b") }
        val unused=Fixture("unused") { error("Unselected source") }
        val registry=ProviderRegistry(listOf(a,b,unused))
        val first=MultiSearchEngine.start(registry,setOf("a","b"),SearchRequest("fixture")).finish()
        assertEquals("network",first.sources.getValue("a").results.error)
        assertEquals(SearchStatus.SUCCESS,first.sources.getValue("b").results.status)
        assertEquals(listOf("b"),first.books.map { it.providerId })
        assertNull(first.totalCount)
        fail=false
        val retry=MultiSearchEngine.retry(registry,first)
        assertEquals(setOf("a"),retry.providerIds)
        val done=retry.finish()
        assertEquals(2,done.books.size)
        assertEquals(2,a.requests.size)
        assertEquals(1,b.requests.size)
        assertTrue(unused.requests.isEmpty())
        assertNull(done.totalCount)
        assertFalse(done.isLoading)
    }

    @Test fun paginationAndFailedAppendKeepSeparateCursorsAndPreviousResults()=runBlocking {
        var failAppend=true
        val a=Fixture("a") { req ->
            when(req.cursor) {
                null -> page("a","a-next",2)
                "a-next" -> {
                    if(failAppend) throw CatalogFailure("rate")
                    page("a",total=2,bookId="second")
                }
                else -> error("Wrong cursor")
            }
        }
        val b=Fixture("b") { req ->
            when(req.cursor) {
                null -> page("b","b-next",2)
                "b-next" -> page("b",total=2,bookId="second")
                else -> error("Wrong cursor")
            }
        }
        val registry=ProviderRegistry(listOf(a,b))
        val first=MultiSearchEngine.start(registry,setOf("a","b"),SearchRequest("fixture")).finish()
        val failed=MultiSearchEngine.more(registry,first,setOf("a")).finish()
        assertEquals("rate",failed.sources.getValue("a").results.error)
        assertEquals("a-next",failed.sources.getValue("a").results.cursor)
        assertEquals(1,failed.visible("a").size)
        assertEquals("b-next",failed.sources.getValue("b").results.cursor)
        assertEquals(1,b.requests.size)
        failAppend=false
        val recovered=MultiSearchEngine.retry(registry,failed,setOf("a")).finish()
        assertEquals(listOf(null,"a-next","a-next"),a.requests.map { it.cursor })
        assertEquals(2,recovered.visible("a").size)
        val done=MultiSearchEngine.more(registry,recovered).finish()
        assertEquals(listOf(null,"b-next"),b.requests.map { it.cursor })
        assertEquals(4,done.books.size)
        assertEquals(4L,done.totalCount)
        assertTrue(MultiSearchEngine.more(registry,done).providerIds.isEmpty())
    }

    @Test fun obsoleteOrCancelledTicketsCannotOverwriteFreshSearch() = runBlocking {
        val source=Fixture("a") { page("a") }
        val registry=ProviderRegistry(listOf(source))
        val old=MultiSearchEngine.start(registry,setOf("a"),SearchRequest("old"))
        val update=old.updates().toList().single()
        val cancelled=old.state.cancel()
        assertSame(cancelled,cancelled.apply(update))
        val fresh=MultiSearchEngine.start(registry,setOf("a"),SearchRequest("fresh"))
        assertSame(fresh.state,fresh.state.apply(update))
        val done=fresh.finish()
        assertEquals("fresh",done.request.query)
        assertEquals(SearchStatus.SUCCESS,done.sources.getValue("a").results.status)
        assertFalse(done.isLoading)
        val retry=MultiSearchEngine.retry(registry,cancelled)
        assertSame(retry.state,retry.state.apply(update))
        assertEquals(1,retry.finish().books.size)
    }

    @Test fun unsupportedOptionsDoNotFallBackOrBlockSupportingSources()=runBlocking {
        val a=Fixture("a") { error("Unsupported request reached transport") }
        val b=Fixture("b",searchCapabilities=SearchCapabilities(
            serverCategories=setOf(SearchType.ALL,SearchType.AUDIO))) {
            page("b",kind=BookKind.AUDIO)
        }
        val registry=ProviderRegistry(listOf(a,b))
        val done=MultiSearchEngine.start(registry,setOf("a","b"),
            SearchRequest("fixture",category=SearchType.AUDIO)).finish()
        assertTrue(a.requests.isEmpty())
        assertEquals("unavailable",done.sources.getValue("a").results.error)
        assertEquals(listOf(BookKind.AUDIO),done.books.map { it.kind })
        assertEquals(SearchType.AUDIO,b.requests.single().category)
        assertNull(done.totalCount)
        assertThrows(CatalogFailure::class.java) {
            MultiSearchEngine.start(registry,setOf("missing"),SearchRequest("fixture"))
        }
        assertThrows(CatalogFailure::class.java) {
            MultiSearchEngine.start(registry,emptySet(),SearchRequest("fixture"))
        }
        Unit
    }

    @Test fun explicitLocalProjectionRetainsUnfilteredPagesAndIndependentCursor()=runBlocking {
        val local=Fixture("local",searchCapabilities=SearchCapabilities(
            localCategories=setOf(SearchType.AUDIO))) { req ->
            assertEquals(SearchType.ALL,req.category)
            if(req.cursor==null) page("local","local-next",total=2,kind=BookKind.TEXT)
            else page("local",total=2,bookId="audio",kind=BookKind.AUDIO)
        }
        val server=Fixture("server",searchCapabilities=SearchCapabilities(
            serverCategories=setOf(SearchType.ALL,SearchType.AUDIO))) { req ->
            assertEquals(SearchType.AUDIO,req.category)
            page("server",kind=BookKind.AUDIO)
        }
        val registry=ProviderRegistry(listOf(local,server))
        val first=MultiSearchEngine.start(registry,setOf("local","server"),
            SearchRequest("fixture",SearchType.AUDIO)).finish()
        assertTrue(first.isLocalProjection("local"))
        assertFalse(first.isLocalProjection("server"))
        assertEquals(1,first.sources.getValue("local").results.books.size)
        assertTrue(first.visible("local").isEmpty())
        assertEquals("local-next",first.sources.getValue("local").results.cursor)
        assertNull(first.totalCount)
        val done=MultiSearchEngine.more(registry,first,setOf("local")).finish()
        assertEquals(listOf(null,"local-next"),local.requests.map { it.cursor })
        assertEquals(2,done.sources.getValue("local").results.books.size)
        assertEquals(listOf("audio"),done.visible("local").map { it.id })
        assertEquals(listOf("local","server"),done.books.map { it.providerId })
        assertEquals(1,server.requests.size)
        assertNull(done.totalCount)
        Unit
    }

    @Test fun narrowProjectionUsesCombinedTextPagesWithoutInventingComicTotals()=runBlocking {
        val caps=SearchCapabilities(
            serverCategories=setOf(SearchType.ALL,SearchType.TEXT_AND_COMICS),
            localCategories=setOf(SearchType.TEXT,SearchType.COMIC),
            localCategoryBases=mapOf(SearchType.TEXT to SearchType.TEXT_AND_COMICS,
                SearchType.COMIC to SearchType.TEXT_AND_COMICS),
            filters=setOf(SearchFilter.LANGUAGE_RU))
        val local=Fixture("local",searchCapabilities=caps) { req ->
            assertEquals(SearchType.TEXT_AND_COMICS,req.category)
            assertEquals(setOf(SearchFilter.LANGUAGE_RU),req.filters)
            if(req.cursor==null) page("local","next",2,bookId="text")
            else page("local",total=2,bookId="comic",kind=BookKind.COMIC)
        }
        val server=Fixture("server",searchCapabilities=SearchCapabilities(
            serverCategories=setOf(SearchType.ALL,SearchType.COMIC),
            filters=setOf(SearchFilter.LANGUAGE_RU))) { req ->
            assertEquals(SearchType.COMIC,req.category)
            page("server",kind=BookKind.COMIC)
        }
        val registry=ProviderRegistry(listOf(local,server))
        val request=SearchRequest("fixture",SearchType.COMIC,setOf(SearchFilter.LANGUAGE_RU))
        val first=MultiSearchEngine.start(registry,setOf("local","server"),request).finish()
        assertTrue(first.isLocalProjection("local"))
        assertFalse(first.isLocalProjection("server"))
        assertTrue(first.visible("local").isEmpty())
        assertNull(first.totalCount)
        val done=MultiSearchEngine.more(registry,first,setOf("local")).finish()
        assertEquals(listOf(null,"next"),local.requests.map { it.cursor })
        assertEquals(listOf("comic"),done.visible("local").map { it.id })
        assertTrue(done.books.all { it.kind==BookKind.COMIC })
        assertNull(done.totalCount)
        assertEquals(2,done.sources.getValue("local").results.books.size)
        val text=MultiSearchEngine.start(registry,setOf("local"),
            request.copy(category=SearchType.TEXT)).finish()
        assertEquals(listOf("text"),text.books.map { it.id })
        assertTrue(text.isLocalProjection("local"))
        assertNull(text.totalCount)
        Unit
    }

    @Test fun localProjectionNeverDropsUnsupportedServerFilters()=runBlocking {
        val local=Fixture("local",searchCapabilities=SearchCapabilities(
            localCategories=setOf(SearchType.AUDIO))) { error("Unsupported filters reached transport") }
        val server=Fixture("server",searchCapabilities=SearchCapabilities(
            serverCategories=setOf(SearchType.ALL,SearchType.AUDIO),
            filters=setOf(SearchFilter.HIGH_RATED))) { req ->
            assertEquals(setOf(SearchFilter.HIGH_RATED),req.filters)
            page("server",kind=BookKind.AUDIO)
        }
        val done=MultiSearchEngine.start(ProviderRegistry(listOf(local,server)),setOf("local","server"),
            SearchRequest("fixture",SearchType.AUDIO,setOf(SearchFilter.HIGH_RATED))).finish()
        assertTrue(local.requests.isEmpty())
        assertEquals("unavailable",done.sources.getValue("local").results.error)
        assertEquals(listOf("server"),done.books.map { it.providerId })
        assertFalse(done.isLocalProjection("local"))
        Unit
    }

    @Test fun cancellingCollectorCancelsActiveSource()=runBlocking {
        withTimeout(5000) {
            val started=CompletableDeferred<Unit>()
            val stopped=CompletableDeferred<Unit>()
            val source=Fixture("a") {
                started.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
            val batch=MultiSearchEngine.start(ProviderRegistry(listOf(source)),setOf("a"),
                SearchRequest("fixture"))
            val job=launch { batch.updates().collect { error("Unexpected result") } }
            started.await()
            job.cancelAndJoin()
            stopped.await()
            assertFalse(batch.state.cancel().isLoading)
        }
        Unit
    }
}
