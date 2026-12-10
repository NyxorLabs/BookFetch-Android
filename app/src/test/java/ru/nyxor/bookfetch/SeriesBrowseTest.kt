package ru.nyxor.bookfetch

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class SeriesBrowseTest {
    private val membership=SeriesReference("42","Series")
    private val target=SeriesBrowseTarget("a",membership)
    private fun book(id: String,kind: String,position: Int?,source: String="a",series: String="42")=
        BookReference(source,id,"Book "+id,kind=kind,relatedSeries=listOf(SeriesReference(series,"Series",position)))
    private val first=book("1",BookKind.TEXT,1)

    @Test fun explicitMembershipOnlyAndOrderedGroups() {
        val result=SeriesBrowse.project(target,listOf(
            book("3",BookKind.AUDIO,1),book("2",BookKind.TEXT,2),first,first,
            book("4",BookKind.TEXT,1,"b"),book("5",BookKind.TEXT,1,series="99"),
            book("6",BookKind.TEXT,null),book("7",BookKind.COMIC,1)))
        assertEquals(listOf("1","2","6","3","7"),result.books.map { it.id })
        assertEquals(listOf("1","2",null,"1","1"),result.books.map { it.position })
        assertTrue(result.limited)
    }

    @Test fun directEntityDoesNotGuessIdentityOrMembers() {
        val entity=BookReference("a","series:42","Series",kind=BookKind.SERIES,seriesIdentity=membership)
        assertEquals(target,SeriesBrowse.fromEntity(entity))
        assertNull(SeriesBrowse.fromEntity(entity.copy(seriesIdentity=null)))
        assertNull(SeriesBrowse.fromEntity(first))
        assertNull(SeriesBrowse.seed(target,listOf(entity,book("2",BookKind.TEXT,1,series="99"))))
        assertEquals(target.copy(membership=membership.copy(position=1)),SeriesBrowse.fromMember(first,membership.copy(position=1)))
    }

    private class Fixture(private val response: SeriesContents): BookProvider {
        override val id="a"
        override val supportsSeriesFromBook=true
        var calls=0
        override suspend fun seriesForBook(bookId: String,seriesId: String): SeriesContents {
            assertEquals("1",bookId)
            assertEquals("42",seriesId)
            calls++
            return response
        }
        override suspend fun search(query: String,cursor: String?): SearchPage=error("Unexpected search")
        override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
    }

    @Test fun directSeriesDoesNotNeedKnownBook()=runBlocking {
        var calls=0
        val provider=object: BookProvider {
            override val id="a"
            override val supportsSeriesById=true
            override suspend fun seriesById(seriesId: String): SeriesContents {
                assertEquals("42",seriesId)
                calls++
                return SeriesContents(listOf(book("2",BookKind.AUDIO,2),first))
            }
            override suspend fun search(query: String,cursor: String?): SearchPage=error("Unexpected search")
            override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
        }
        val result=SeriesBrowse.loadDirect(provider,target)
        assertEquals(listOf("1","2"),result.books.map { it.id })
        assertFalse(result.limited)
        assertEquals(1,calls)
        Unit
    }

    @Test fun existingProviderOperationPreservesSeedAndMarksPartial()=runBlocking {
        val provider=Fixture(SeriesContents(listOf(book("2",BookKind.AUDIO,1)),limited=false))
        val result=SeriesBrowse.load(provider,target,first)
        assertEquals(listOf("1","2"),result.books.map { it.id })
        assertTrue(result.limited)
        assertEquals(1,provider.calls)
        Unit
    }

    @Test fun foreignSeedCannotTriggerRequest()=runBlocking {
        val provider=Fixture(SeriesContents(emptyList()))
        try {
            SeriesBrowse.load(provider,target,book("1",BookKind.TEXT,1,"b"))
            fail("Expected rejection")
        } catch(e: CatalogFailure) { assertEquals("unavailable",e.code) }
        assertEquals(0,provider.calls)
    }
}
