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

    @Test fun catalogNavigationRetainsParentAndSourceIdentity() {
        val root=CatalogDetailRoute.Series(SeriesBrowseUiState(target,listOf(first)))
        val member=CatalogDetailRoute.Book(first)
        val routes=pushCatalogRoute(listOf(root),member)
        assertSame(root,activeCatalogPage(routes))
        assertEquals(listOf(root),pushCatalogRoute(routes,CatalogDetailRoute.Series(
            SeriesBrowseUiState(target,emptyList()))))
        val other=CatalogDetailRoute.Series(SeriesBrowseUiState(target.copy(providerId="b"),emptyList()))
        assertEquals(3,pushCatalogRoute(routes,other).size)
        assertTrue(matchesCatalogFilter(first,"BOOK 1"))
        assertFalse(matchesCatalogFilter(first,"missing"))
        val modes=setOf(PersonWorksMode.AUTHOR_TEXT,PersonWorksMode.NARRATOR_SEARCH)
        assertEquals(PersonWorksMode.NARRATOR_SEARCH,defaultPersonMode(modes,SearchType.NARRATOR))
        assertEquals(PersonWorksMode.AUTHOR_TEXT,defaultPersonMode(modes,SearchType.AUTHOR))
    }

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

    @Test fun personBatchSelectsVisibleEligibleAndAlternativeEditions() {
        fun fixture(exact: Boolean)=object: BookProvider {
            override val id="a"
            override val downloadKinds=setOf(BookKind.TEXT,BookKind.AUDIO)
            override val supportsEbookFormats=exact
            override suspend fun search(query: String,cursor: String?): SearchPage=error("Unexpected search")
            override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
        }
        val visible=listOf(first,first,book("2",BookKind.AUDIO,1),book("3",BookKind.TEXT,1,"b"),
            book("4",BookKind.TEXT,1),book("5",BookKind.PERSON,null))
        val queued=setOf("a" to "4","b" to "1")
        assertEquals(listOf("1","2"),SeriesBatchExport.eligiblePersonWorks(fixture(false),visible,queued).map { it.id })
        assertEquals(listOf("1","4"),SeriesBatchExport.eligiblePersonWorks(fixture(true),visible,queued).map { it.id })
        assertEquals(listOf("1","2"),SeriesBatchExport.eligiblePersonWorks(fixture(false),visible,queued+("a" to "2")).map { it.id })
    }

    @Test fun batchAlternativeEligibilityDependsOnActualDialogCapabilities() {
        val provider=object: BookProvider {
            override val id="a"
            override val downloadKinds=setOf(BookKind.TEXT,BookKind.AUDIO,BookKind.COMIC,BookKind.SERIAL)
            override val supportsEbookFormats=true
            override val supportsOriginalComicFormats=true
            override val supportsAudioSourceVariants=true
            override suspend fun search(query: String,cursor: String?): SearchPage=error("Unexpected search")
            override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
        }
        val text=book("1",BookKind.TEXT,1)
        val audio=book("2",BookKind.AUDIO,1)
        val comic=book("3",BookKind.COMIC,1)
        val serial=book("4",BookKind.SERIAL,1)
        val queued=setOf("a" to "1","a" to "2","a" to "3","a" to "4")
        assertTrue(SeriesBatchExport.eligible(provider,text,queued,true))
        assertTrue(SeriesBatchExport.eligible(provider,audio,queued,true))
        assertFalse(SeriesBatchExport.eligible(provider,comic,queued,true))
        assertTrue(SeriesBatchExport.eligible(provider,comic,emptySet(),true))
        assertFalse(SeriesBatchExport.eligible(provider,serial,queued,true))
        assertFalse(SeriesBatchExport.eligible(provider,text,emptySet(),false))
        assertFalse(SeriesBatchExport.eligible(provider,audio,emptySet(),false))
        assertFalse(SeriesBatchExport.eligible(provider,comic,emptySet(),false))
        val native=object: BookProvider by provider {
            override val supportsEbookFormats=false
            override val supportsOriginalComicFormats=false
            override val supportsAudioSourceVariants=false
        }
        assertFalse(SeriesBatchExport.eligible(native,text,queued,false))
        assertTrue(SeriesBatchExport.eligible(native,audio,queued,false))
        assertTrue(SeriesBatchExport.eligible(native,comic,queued,false))
        assertFalse(SeriesBatchExport.eligible(native,serial,queued,false))
        assertFalse(SeriesBatchExport.eligible(native,book("2",BookKind.AUDIO,1,"other"),emptySet(),false))
    }

    @Test fun personBatchSelectionIsIndependentForEachRole() {
        val person=BookReference("a","p","Person",kind=BookKind.PERSON)
        val catalog=PersonCatalogState(person,setOf(PersonWorksMode.AUTHOR_TEXT,PersonWorksMode.NARRATOR_SEARCH),
            PersonWorksMode.AUTHOR_TEXT)
        catalog.current.selection=setOf("1")
        catalog.current.selectionMode=true
        catalog.select(PersonWorksMode.NARRATOR_SEARCH)
        assertTrue(catalog.current.selection.isEmpty())
        assertFalse(catalog.current.selectionMode)
        catalog.select(PersonWorksMode.AUTHOR_TEXT)
        assertEquals(setOf("1"),catalog.current.selection)
        assertTrue(catalog.current.selectionMode)
    }

    @Test fun batchResolvesOnlyExactOfferedFormatAndVariant()=runBlocking {
        var calls=0
        val provider=object: BookProvider {
            override val id="a"
            override val downloadKinds=setOf(BookKind.TEXT,BookKind.AUDIO,BookKind.COMIC)
            override val supportsEbookFormats=true
            override val supportsOriginalComicFormats=true
            override val supportsAudioSourceVariants=true
            override fun acceptsAudioSourceVariant(id: String)=id=="mp3" || id=="zip"
            override suspend fun ebookFormats(bookId: String): List<EbookFormat> {
                calls++
                return if(bookId=="3") listOf(EbookFormat.PDF) else listOf(EbookFormat.EPUB)
            }
            override suspend fun audioSourceVariants(bookId: String): List<AudioSourceVariant> {
                calls++
                return listOf(AudioSourceVariant("mp3",2,100))
            }
            override suspend fun search(query: String,cursor: String?): SearchPage=error("Unexpected search")
            override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
        }
        assertEquals(SeriesExportChoice(EbookFormat.EPUB,null),SeriesBatchExport.resolve(provider,first,EbookFormat.EPUB,"mp3"))
        assertEquals(SeriesExportChoice(null,"mp3"),SeriesBatchExport.resolve(provider,book("2",BookKind.AUDIO,1),EbookFormat.EPUB,"mp3"))
        assertEquals(SeriesExportChoice(EbookFormat.PDF,null),SeriesBatchExport.resolve(provider,book("3",BookKind.COMIC,1),EbookFormat.EPUB,"mp3"))
        for((b,f,v) in listOf(Triple(first,EbookFormat.FB2,"mp3"),
            Triple(book("2",BookKind.AUDIO,1),EbookFormat.EPUB,"zip"),
            Triple(book("4",BookKind.TEXT,1,"other"),EbookFormat.EPUB,"mp3"))) {
            try { SeriesBatchExport.resolve(provider,b,f,v); fail("Expected rejection") }
            catch(e: CatalogFailure) { assertEquals("unavailable",e.code) }
        }
        assertEquals(5,calls)
        Unit
    }

    @Test fun appendPagesRejectOverlapOrChangedCountAndPreserveOrdering() {
        val current=SeriesContents(listOf(first),true,"next",3)
        val middle=SeriesContents(listOf(book("3",BookKind.AUDIO,1)),true,"last",3)
        val merged=SeriesBrowse.appendPage(target,current,middle)
        assertEquals("last",merged.nextCursor)
        assertTrue(merged.limited)
        val last=SeriesContents(listOf(book("2",BookKind.TEXT,2)),false,null,3)
        val complete=SeriesBrowse.appendPage(target,merged,last)
        assertEquals(listOf("1","2","3"),complete.books.map { it.id })
        assertFalse(complete.limited)
        assertNull(complete.nextCursor)
        for(bad in listOf(middle.copy(books=listOf(first)),middle.copy(nextCursor="next"),
            middle.copy(totalItems=4),middle.copy(books=emptyList()))) {
            val stopped=SeriesBrowse.appendPage(target,current,bad)
            assertEquals(current.books,stopped.books)
            assertTrue(stopped.limited)
            assertNull(stopped.nextCursor)
        }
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
