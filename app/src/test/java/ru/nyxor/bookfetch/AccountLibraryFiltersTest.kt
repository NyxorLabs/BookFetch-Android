package ru.nyxor.bookfetch

import org.junit.Assert.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class AccountLibraryFiltersTest {
    private val text=BookReference("litres","1","Zebra",kind=BookKind.TEXT)
    private val audio=BookReference("litres","2","Alpha",kind=BookKind.AUDIO)
    private val audio2=BookReference("litres","3","Beta",kind=BookKind.AUDIO)
    private val comic=BookReference("litres","4","Comic",kind=BookKind.COMIC)
    private val unknown=BookReference("litres","5","Other",kind=BookKind.UNKNOWN)
    private val books=listOf(text,audio2,audio,comic,unknown)
    private fun select(kind: String?=null,query: String="",sort: AccountLibrarySort=AccountLibrarySort.SOURCE)=
        filterAccountLibraryBooks(books,kind,query,sort,"en")

    @Test fun typesAreIndependentAndUnknownRemainsInAll() {
        assertEquals(books,select())
        assertEquals(listOf(text),select(BookKind.TEXT))
        assertEquals(listOf(audio2,audio),select(BookKind.AUDIO))
        assertEquals(listOf(comic),select(BookKind.COMIC))
    }
    @Test fun searchAndSortCombineWithType() {
        assertEquals(listOf(audio,audio2),select(BookKind.AUDIO,sort=AccountLibrarySort.TITLE_ASC))
        assertEquals(listOf(audio),select(BookKind.AUDIO,"Alpha",AccountLibrarySort.TITLE_ASC))
        assertTrue(select(BookKind.TEXT,"Alpha").isEmpty())
        assertEquals(listOf(audio2,audio),select(BookKind.AUDIO))
    }
    @Test fun titleDescendingAndAuthorSortAreDeterministic() {
        assertEquals(listOf(audio2,audio),select(BookKind.AUDIO,sort=AccountLibrarySort.TITLE_DESC))
        val z=text.copy(authors=listOf("Zulu"))
        val a=audio.copy(authors=listOf("Adams"))
        val b=audio2.copy(authors=listOf("Adams"))
        val noAuthor=comic.copy(authors=listOf("  "))
        val input=listOf(noAuthor,z,b,a,unknown)
        assertEquals(listOf(a,b,z,noAuthor,unknown),
            filterAccountLibraryBooks(input,null,"",AccountLibrarySort.AUTHOR,"en"))
    }
    @Test fun identicalTitlesKeepSeparateEditionsAndStableIdentityTieBreak() {
        val a=text.copy(id="a",title="Same")
        val b=text.copy(id="b",title="Same")
        for (sort in listOf(AccountLibrarySort.TITLE_ASC,AccountLibrarySort.TITLE_DESC,AccountLibrarySort.AUTHOR))
            assertEquals(listOf(a,b),filterAccountLibraryBooks(listOf(b,a),null,"",sort,"en"))
    }
    @Test fun pagedRefreshKeepsListDuringRequestAndTransientErrorButClearsOnAuth() = runBlocking {
        val state=AccountLibraryPageState()
        val entered=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        var attempts=0
        val source=object: BookProvider {
            override val id="litres"
            override suspend fun search(query: String,cursor: String?)=error("Unexpected search")
            override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
            override suspend fun unifiedAccountLibrary(): AccountLibraryPage = when(++attempts) {
                1 -> AccountLibraryPage(listOf(text),limited=true)
                2 -> { entered.complete(Unit);release.await();throw CatalogFailure("network") }
                3 -> AccountLibraryPage(listOf(audio))
                4 -> throw CatalogFailure("auth")
                else -> error("Unexpected request")
            }
        }
        state.load(source,null)
        val refresh=launch { state.load(source,null,true) }
        entered.await()
        assertTrue(state.busy)
        assertTrue(state.loaded)
        assertEquals(listOf(text),state.books)
        release.complete(Unit)
        refresh.join()
        assertEquals("network",state.error)
        assertTrue(state.retryReset)
        assertEquals(listOf(text),state.books)
        state.load(source,null,state.retryReset)
        assertEquals(listOf(audio),state.books)
        assertFalse(state.limited)
        assertNull(state.error)
        state.load(source,null,true)
        assertEquals("auth",state.error)
        assertTrue(state.books.isEmpty())
        assertFalse(state.loaded)
        assertTrue(state.retryReset)
    }

    @Test fun combinedSnapshotCountsAnEditionOnlyOnce() {
        val snapshot=AccountLibrarySnapshot(listOf(audio),listOf(text,audio,comic),false)
        assertEquals(3,snapshot.books.size)
        assertEquals(listOf(audio),filterAccountLibraryBooks(snapshot.books,BookKind.AUDIO,"",AccountLibrarySort.SOURCE,"en"))
        assertFalse(snapshot.complete)
    }
}
