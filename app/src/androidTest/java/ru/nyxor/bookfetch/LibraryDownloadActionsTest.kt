package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.nyxor.bookfetch.provider.*
import java.util.concurrent.atomic.AtomicInteger

/** Real library and details composables, local fixtures, no real transfers. */
@RunWith(AndroidJUnit4::class)
class LibraryDownloadActionsTest {
    @get:Rule val compose=createComposeRule()
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
    private val writes=AtomicInteger()
    private val openedDownloads=AtomicInteger()

    private class Fixture(private val paged: Boolean, kind: String, private val many: Boolean=false,
        private val refreshResponse: (suspend (Int)->List<BookReference>)?=null): BookProvider {
        private val refreshAttempts=AtomicInteger()
        override val id=if(paged) "fixture-yandex" else "fixture-litres"
        val book=BookReference(id,"fixture-book","QA fixture title",kind=kind,
            metadata=BookMetadata(annotation="Long annotation ".repeat(100),
                topics=List(35) { "Topic number "+it }))
        override val supportsAccountLibrary=true
        override val supportsUnifiedAccountLibrary get()=paged
        override val accountLibraryViews get()=if(paged) {
            if(many) setOf(AccountLibraryView.TEXT,AccountLibraryView.SERIES) else setOf(AccountLibraryView.TEXT)
        } else emptySet()
        override val downloadKinds=setOf(BookKind.TEXT,BookKind.COMIC)
        override val supportsEbookFormats get()=!paged
        override val supportsOriginalComicFormats get()=!paged
        fun row(index: Int,kind: String): BookReference {
            val label=when(kind) {
                BookKind.AUDIO -> "Beta"
                BookKind.SERIES -> "Series"
                else -> "Alpha"
            }
            return BookReference(id,"$label-$index","$label "+index.toString().padStart(2,'0'),kind=kind)
        }
        private val rows get()=if(many)
            (0 until 30).flatMap { listOf(row(it,BookKind.TEXT),row(it,BookKind.AUDIO)) }.reversed()
            else listOf(book)
        override suspend fun accountLibrary(): AccountLibrarySnapshot {
            if(many) delay(200)
            val result=refreshResponse?.invoke(refreshAttempts.incrementAndGet()) ?: rows
            return AccountLibrarySnapshot(emptyList(),result,true)
        }
        override suspend fun unifiedAccountLibrary(): AccountLibraryPage {
            if(many) delay(200)
            val result=refreshResponse?.invoke(refreshAttempts.incrementAndGet()) ?: rows
            return AccountLibraryPage(result)
        }
        override suspend fun accountLibraryPage(view: AccountLibraryView,cursor: String?): AccountLibraryPage {
            check(many && view==AccountLibraryView.SERIES && cursor==null)
            delay(200)
            return AccountLibraryPage((0 until 30).map { row(it,BookKind.SERIES) })
        }
        override suspend fun search(query: String,cursor: String?): SearchPage=error("Unexpected search")
        override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
        override suspend fun ebookFormats(bookId: String): List<EbookFormat> {
            check(bookId==book.id)
            return if(book.kind==BookKind.COMIC) listOf(EbookFormat.PDF)
                else listOf(EbookFormat.EPUB,EbookFormat.FB2)
        }
    }

    private fun fixtureQueue(jobs: List<DownloadJobEntity>): DownloadQueue {
        val dao=object: DownloadDao {
            override fun observeAll(): Flow<List<DownloadJobEntity>> = flowOf(jobs)
            override fun observeCount()=flowOf(jobs.size)
            override suspend fun find(id: String)=jobs.firstOrNull { it.id==id }
            override suspend fun findBook(providerId: String,bookId: String)=
                jobs.firstOrNull { it.providerId==providerId && it.bookId==bookId }
            override suspend fun nextQueued(): DownloadJobEntity?=null
            override suspend fun recoverInterrupted()=Unit
            override suspend fun upsert(job: DownloadJobEntity) { writes.incrementAndGet();error("Unexpected enqueue") }
            override suspend fun delete(job: DownloadJobEntity) { error("Unexpected delete") }
        }
        return DownloadQueue(dao,emptyMap(),deleteOutput={_,_->error("Unexpected delete")},
            clearPartial={},readPartial={0L to null})
    }

    private fun show(source: Fixture,jobs: List<DownloadJobEntity> = emptyList()) {
        val queue=fixtureQueue(jobs)
        val registry=ProviderRegistry(listOf(source))
        compose.setContent {
            MaterialTheme {
                val scope=rememberCoroutineScope()
                Box(Modifier.width(320.dp).height(450.dp)) {
                    MyBooksScreen(jobs,app.coverLoader,rememberLazyListState(),
                        Modifier.fillMaxSize().testTag("qa-library"),registry,listOf(source),
                        queue,AppSettings(),scope,{}, {openedDownloads.incrementAndGet()})
                }
            }
        }
        compose.onNodeWithTag("library-source-"+source.id).performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag("library-search").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("qa-library").performScrollToKey(unifiedBookKey(source.book))
    }

    private fun quick(source: Fixture)=compose.onNodeWithTag("book-quick-"+unifiedBookKey(source.book))
    private fun dismiss()=compose.onNodeWithText(app.getString(R.string.search_cancel_action)).performClick()
    private fun assertDetailsActionVisible(source: Fixture) {
        compose.onNodeWithText(source.book.title).performClick()
        compose.onNodeWithTag("book-details-content").assertExists()
        val label=when(source.book.kind) {
            BookKind.AUDIO -> R.string.audio_download
            BookKind.COMIC -> R.string.comic_download
            else -> R.string.ebook_download_book
        }
        compose.onNodeWithTag("book-details-download").assertIsDisplayed().assertIsEnabled()
            .assertTextContains(app.getString(label))
        compose.onNodeWithTag("book-details-download").performClick()
        compose.onNodeWithText(app.getString(R.string.queue_add)).assertIsDisplayed()
        dismiss()
        assertEquals(0,writes.get())
    }

    @Test fun pagedLibraryQuickOpensConfirmationWithoutDetails() {
        val source=Fixture(true,BookKind.TEXT)
        show(source)
        quick(source).performClick()
        compose.onNodeWithText(app.getString(R.string.queue_add)).assertIsDisplayed()
        compose.onNodeWithTag("book-details-content").assertDoesNotExist()
        dismiss()
        quick(source).assertIsDisplayed()
        assertEquals(0,writes.get())
        assertDetailsActionVisible(source)
    }

    @Test fun snapshotLibraryQuickOpensOriginalFormatWithoutDetails() {
        val source=Fixture(false,BookKind.COMIC)
        show(source)
        quick(source).performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag("ebook-format-confirm").fetchSemanticsNodes()
                .any { !it.config.contains(SemanticsProperties.Disabled) }
        }
        compose.onNodeWithTag("ebook-format-confirm").assertIsDisplayed()
        compose.onNodeWithTag("book-details-content").assertDoesNotExist()
        dismiss()
        quick(source).assertIsDisplayed()
        assertEquals(0,writes.get())
        assertDetailsActionVisible(source)
    }

    @Test fun snapshotEbookUsesSameDownloadLabelAsPagedEbook() {
        val source=Fixture(false,BookKind.TEXT)
        show(source)
        assertDetailsActionVisible(source)
        assertEquals(0,writes.get())
    }

    @Test fun queuedLibraryQuickStillOpensDownloads() {
        val source=Fixture(true,BookKind.TEXT)
        val job=DownloadJobEntity("qa-job",source.id,source.book.id,source.book.title,
            state=QueueStates.COMPLETED,createdAt=1)
        show(source,listOf(job))
        quick(source).performClick()
        assertEquals(1,openedDownloads.get())
        compose.onNodeWithTag("book-details-content").assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.queue_add)).assertDoesNotExist()
        assertEquals(0,writes.get())
    }

    @Test fun localLibraryAlternateUsesExactSavedEditionAndExcludesExistingFormats() {
        val source=Fixture(false,BookKind.TEXT)
        val other=Fixture(true,BookKind.TEXT)
        val saved=DownloadJobEntity("local-original",source.id,source.book.id,source.book.title,
            state=QueueStates.COMPLETED,createdAt=2,bookKind=BookKind.TEXT,ebookFormat="epub")
        val unrelated=saved.copy(id="other-source",providerId=other.id,createdAt=1,ebookFormat="fb2")
        val jobs=listOf(saved,unrelated)
        val registry=ProviderRegistry(listOf(other,source))
        assertEquals(source.book.id,savedAlternateReference(saved,registry)?.id)
        assertEquals(source.id,savedAlternateReference(saved,registry)?.providerId)
        assertNull(savedAlternateReference(unrelated,registry))
        assertNull(savedAlternateReference(saved.copy(providerId="missing"),registry))
        assertNull(savedAlternateReference(saved.copy(state=QueueStates.FAILED),registry))
        val queue=fixtureQueue(jobs)
        compose.setContent {
            MaterialTheme {
                MyBooksScreen(jobs,app.coverLoader,rememberLazyListState(),
                    Modifier.fillMaxSize().testTag("qa-local-library"),registry,listOf(other,source),
                    queue,AppSettings(),rememberCoroutineScope(),{}, {openedDownloads.incrementAndGet()})
            }
        }
        compose.onNodeWithTag("qa-local-library").performScrollToKey("saved-local-original")
        val menu=compose.onNodeWithTag("saved-more-local-original").performScrollTo().assertIsDisplayed()
        val bounds=menu.getUnclippedBoundsInRoot()
        assertTrue((bounds.right-bounds.left).value>=47.5f)
        assertTrue((bounds.bottom-bounds.top).value>=47.5f)
        menu.performClick()
        compose.onNodeWithTag("saved-other-format-local-original").assertIsDisplayed().performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag("ebook-format-confirm").fetchSemanticsNodes()
                .any { !it.config.contains(SemanticsProperties.Disabled) }
        }
        compose.onNodeWithText(app.getString(R.string.download_existing_formats,"EPUB")).assertExists()
        compose.onNodeWithTag("ebook-format-confirm").assertIsEnabled()
        compose.onNodeWithTag("book-details-content").assertDoesNotExist()
        dismiss()
        compose.onNodeWithTag("qa-local-library").performScrollToKey("saved-other-source")
        compose.onNodeWithTag("saved-more-other-source").assertDoesNotExist()
        assertEquals(0,writes.get())
        assertEquals(0,openedDownloads.get())
    }

    @Test fun localLibraryAlternateNoOtherFormatDisablesConfirm() {
        val source=Fixture(false,BookKind.TEXT)
        val saved=DownloadJobEntity("local-original",source.id,source.book.id,source.book.title,
            state=QueueStates.COMPLETED,createdAt=2,bookKind=BookKind.TEXT,ebookFormat="epub")
        val jobs=listOf(saved,saved.copy(id="local-second",createdAt=1,ebookFormat="fb2"))
        val queue=fixtureQueue(jobs)
        compose.setContent {
            MaterialTheme {
                MyBooksScreen(jobs,app.coverLoader,rememberLazyListState(),
                    Modifier.fillMaxSize().testTag("qa-local-library"),ProviderRegistry(listOf(source)),listOf(source),
                    queue,AppSettings(),rememberCoroutineScope(),{}, {})
            }
        }
        compose.onNodeWithTag("qa-local-library").performScrollToKey("saved-local-original")
        compose.onNodeWithTag("saved-more-local-original").performScrollTo().performClick()
        compose.onNodeWithTag("saved-other-format-local-original").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithText(app.getString(R.string.download_no_other_format)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("ebook-format-confirm").assertIsNotEnabled()
        dismiss()
        assertEquals(0,writes.get())
    }

    @Test fun requestedSourceLibraryOpensExactProviderAndKeepsSelection() {
        val first=Fixture(true,BookKind.TEXT)
        val second=Fixture(false,BookKind.TEXT)
        val sources=listOf(first,second)
        val queue=fixtureQueue(emptyList())
        var request by mutableStateOf<String?>(second.id)
        val consumed=AtomicInteger()
        compose.setContent {
            MaterialTheme {
                MyBooksScreen(emptyList(),app.coverLoader,rememberLazyListState(),
                    Modifier.fillMaxSize(),ProviderRegistry(sources),sources,queue,AppSettings(),
                    rememberCoroutineScope(),{}, {},requestedSourceId=request,
                    onRequestedSourceHandled={consumed.incrementAndGet();request=null})
            }
        }
        compose.waitUntil(10000) { consumed.get()==1 }
        compose.onNodeWithTag("library-source-"+second.id).assertIsSelected()
        compose.onNodeWithTag("library-source-"+first.id).assertIsNotSelected()
        compose.runOnIdle { request=first.id }
        compose.waitUntil(10000) { consumed.get()==2 }
        compose.onNodeWithTag("library-source-"+first.id).assertIsSelected()
        compose.onNodeWithTag("library-source-"+second.id).assertIsNotSelected()
        assertEquals(0,writes.get())
    }

    private fun showNavigation(paged: Fixture,snapshot: Fixture) {
        val queue=fixtureQueue(emptyList())
        val sources=listOf(paged,snapshot)
        val registry=ProviderRegistry(sources)
        compose.setContent {
            MaterialTheme {
                val scope=rememberCoroutineScope()
                val localScroll=rememberLazyListState()
                val routes=rememberSaveableStateHolder()
                var library by remember { mutableStateOf(true) }
                Column(Modifier.fillMaxSize()) {
                    TextButton(onClick={library=!library},modifier=Modifier.testTag("qa-toggle-route")) {
                        Text("Switch route")
                    }
                    routes.SaveableStateProvider(if(library) "LIBRARY" else "SEARCH") {
                        if(library) MyBooksScreen(emptyList(),app.coverLoader,localScroll,
                            Modifier.fillMaxSize().testTag("qa-library"),registry,sources,queue,
                            AppSettings(),scope,{}, {})
                        else Text("QA search route")
                    }
                }
            }
        }
    }

    private fun selectSource(source: Fixture) {
        compose.onNodeWithTag("library-source-"+source.id).performClick()
        compose.onNodeWithTag("library-source-"+source.id).assertIsSelected()
    }

    private fun awaitVisibleBook(book: BookReference) {
        compose.waitUntil(10000) {
            compose.onAllNodesWithText(book.title).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(book.title).assertIsDisplayed()
    }

    private fun scrollTo(book: BookReference) {
        compose.onNodeWithTag("qa-library").performScrollToKey(unifiedBookKey(book))
        compose.onNodeWithText(book.title).assertIsDisplayed()
    }

    private fun configureList(kind: String,query: String) {
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag("library-search").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("library-kind-"+kind).performScrollTo().performClick()
        compose.onNodeWithTag("library-sort").performScrollTo().performClick()
        compose.onNodeWithTag("library-sort-TITLE_ASC").performClick()
        compose.onNodeWithTag("library-search").performScrollTo().performTextReplacement(query)
    }

    private fun assertFilters(header: String,kind: String,query: String) {
        compose.onNodeWithTag("qa-library").performScrollToKey(header)
        compose.onNodeWithTag("library-kind-"+kind).performScrollTo().assertIsSelected()
        compose.onNodeWithTag("library-sort").performScrollTo()
            .assertTextContains(app.getString(R.string.account_library_sort_alphabet))
        compose.onNodeWithTag("library-search").performScrollTo().assertTextContains(query)
    }

    @Test fun sourceSwitchRestoresIndependentFilterSortQueryAndScrollAfterReload() {
        val paged=Fixture(true,BookKind.TEXT,true)
        val snapshot=Fixture(false,BookKind.TEXT,true)
        showNavigation(paged,snapshot)
        selectSource(paged)
        configureList(BookKind.TEXT,"Alpha")
        val first=paged.row(12,BookKind.TEXT)
        scrollTo(first)
        selectSource(snapshot)
        configureList(BookKind.AUDIO,"Beta")
        val second=snapshot.row(18,BookKind.AUDIO)
        scrollTo(second)
        selectSource(paged)
        awaitVisibleBook(first)
        assertFilters("paged-library-header",BookKind.TEXT,"Alpha")
        selectSource(snapshot)
        awaitVisibleBook(second)
        assertFilters("library-source-header",BookKind.AUDIO,"Beta")
        assertEquals(0,writes.get())
    }

    @Test fun leavingLibraryRestoresSelectedSourceAndScroll() {
        val paged=Fixture(true,BookKind.TEXT,true)
        val snapshot=Fixture(false,BookKind.TEXT,true)
        showNavigation(paged,snapshot)
        selectSource(snapshot)
        configureList(BookKind.AUDIO,"Beta")
        val target=snapshot.row(14,BookKind.AUDIO)
        scrollTo(target)
        compose.onNodeWithTag("qa-toggle-route").performClick()
        compose.onNodeWithText("QA search route").assertIsDisplayed()
        compose.onNodeWithTag("qa-toggle-route").performClick()
        compose.onNodeWithTag("library-source-"+snapshot.id).assertIsSelected()
        awaitVisibleBook(target)
        assertFilters("library-source-header",BookKind.AUDIO,"Beta")
    }

    @Test fun followedSeriesViewAndScrollSurviveSourceSwitch() {
        val paged=Fixture(true,BookKind.TEXT,true)
        val snapshot=Fixture(false,BookKind.TEXT,true)
        showNavigation(paged,snapshot)
        selectSource(paged)
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag("library-search").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("library-view-SERIES").performScrollTo().performClick()
        val target=paged.row(15,BookKind.SERIES)
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("Series 00").fetchSemanticsNodes().isNotEmpty()
        }
        scrollTo(target)
        selectSource(snapshot)
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag("library-search").fetchSemanticsNodes().isNotEmpty()
        }
        selectSource(paged)
        awaitVisibleBook(target)
        compose.onNodeWithTag("qa-library").performScrollToKey("paged-library-header")
        compose.onNodeWithTag("library-view-SERIES").performScrollTo().assertIsSelected()
    }

    private fun showFilterControls(width: Int,fontScale: Float,comicLabel: Int) {
        val source=Fixture(false,BookKind.TEXT,true)
        val rows=listOf(source.row(0,BookKind.TEXT),source.row(1,BookKind.AUDIO),
            source.row(2,BookKind.COMIC))
        compose.setContent {
            MaterialTheme {
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,fontScale)) {
                    var kind by remember { mutableStateOf<String?>(null) }
                    var sort by remember { mutableStateOf(AccountLibrarySort.SOURCE) }
                    Box(Modifier.width(width.dp)) {
                        AccountLibraryFilterControls(rows,kind,sort,"",rows.size,true,
                            comicLabel=comicLabel,onKind={kind=it},onSort={sort=it},onFilter={})
                    }
                }
            }
        }
    }

    @Test fun localLibraryFiltersCompletedRecordsAndRestoresSelectionAcrossSources() {
        val source = Fixture(false, BookKind.TEXT)
        val a = DownloadJobEntity("local-a", "yandex", "TextBook:local-a", "Night Alpha",
            state = QueueStates.COMPLETED, createdAt = 1L)
        val b = DownloadJobEntity("local-b", "litres", "local-b", "Night Beta",
            state = QueueStates.COMPLETED, createdAt = 2L, bookKind = BookKind.AUDIO)
        val c = DownloadJobEntity("local-c", "litres", "local-c", "Day Comic",
            state = QueueStates.COMPLETED, createdAt = 3L, bookKind = BookKind.COMIC)
        // Exercise non-completed records without triggering unrelated startup
        // recovery: this fixture queue deliberately has no transfer handlers.
        // QUEUED rows without a handler are correctly paused on initialization.
        val active = a.copy(id = "active", title = "Night Active", state = QueueStates.PAUSED)
        val jobs = listOf(a,b,c,active)
        val locale = java.util.Locale.ENGLISH
        // Keep explicit coverage of QUEUED and other non-completed states in
        // the pure projection, separately from the no-write UI fixture.
        for (state in listOf(QueueStates.QUEUED, QueueStates.RUNNING, QueueStates.PAUSED,
            QueueStates.PAUSING, QueueStates.CANCELLING, QueueStates.INTERRUPTED,
            QueueStates.FAILED, QueueStates.CANCELED)) {
            assertEquals(listOf(c,b,a), filterSavedLibraryJobs(
                listOf(a,b,c,active.copy(state=state)), SavedLibraryKind.ALL, "",
                SavedLibrarySort.RECENT, locale))
        }
        assertEquals(listOf(c,b,a),filterSavedLibraryJobs(jobs,SavedLibraryKind.ALL,"",SavedLibrarySort.RECENT,locale))
        assertEquals(listOf(a,b),filterSavedLibraryJobs(jobs,SavedLibraryKind.ALL," NIGHT ",SavedLibrarySort.TITLE_ASC,locale))
        assertEquals(listOf(b,a),filterSavedLibraryJobs(jobs,SavedLibraryKind.ALL,"night",SavedLibrarySort.TITLE_DESC,locale))
        assertEquals(listOf(b),filterSavedLibraryJobs(jobs,SavedLibraryKind.AUDIO,"night",SavedLibrarySort.TITLE_ASC,locale))
        assertTrue(filterSavedLibraryJobs(jobs,SavedLibraryKind.COMIC,"night",SavedLibrarySort.RECENT,locale).isEmpty())
        val queue = fixtureQueue(jobs)
        val registry = ProviderRegistry(listOf(source))
        compose.setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                MyBooksScreen(jobs,app.coverLoader,rememberLazyListState(),
                    Modifier.fillMaxSize().testTag("qa-local-library"),registry,listOf(source),
                    queue,AppSettings(),scope,{}, {})
            }
        }
        fun header(tag: String): SemanticsNodeInteraction {
            compose.onNodeWithTag("qa-local-library").performScrollToKey("library-header")
            return compose.onNodeWithTag(tag).performScrollTo()
        }
        header("saved-library-count").assertTextContains(app.getString(R.string.account_library_shown,3,3))
        header("saved-library-search").performTextReplacement("Night")
        header("saved-library-count").assertTextContains(app.getString(R.string.account_library_shown,2,3))
        header("saved-library-filters").performClick()
        header("saved-library-kind").performClick()
        compose.onNodeWithTag("saved-library-kind-AUDIO").performClick()
        header("saved-library-sort").performClick()
        compose.onNodeWithTag("saved-library-sort-TITLE_ASC").performClick()
        header("saved-library-count").assertTextContains(app.getString(R.string.account_library_shown,1,3))
        compose.onNodeWithTag("library-source-"+source.id).performClick()
        compose.onNodeWithTag("library-local").performClick()
        header("saved-library-search").assertTextContains("Night")
        header("saved-library-count").assertTextContains(app.getString(R.string.account_library_shown,1,3))
        header("saved-library-sort").assertTextContains(app.getString(R.string.account_library_sort_alphabet))
        compose.onNodeWithTag("qa-local-library").performScrollToKey("saved-local-b")
        compose.onNodeWithTag("saved-card-local-b").assertIsDisplayed()
        header("saved-library-search").performTextReplacement("no match")
        header("saved-library-reset").performClick()
        header("saved-library-count").assertTextContains(app.getString(R.string.account_library_shown,3,3))
        assertEquals(0,writes.get())
    }

    @Test fun libraryFiltersUseTwoAlignedRowsOnNormalPhone() {
        showFilterControls(320,1f,R.string.search_category_comic_pdf)
        val tags=listOf("ALL",BookKind.TEXT,BookKind.AUDIO,BookKind.COMIC)
        val bounds=tags.map {
            compose.onNodeWithTag("library-kind-"+it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        assertEquals(bounds[0].top,bounds[1].top,2f)
        assertEquals(bounds[2].top,bounds[3].top,2f)
        assertTrue(bounds[2].top>=bounds[0].bottom-2f)
        assertTrue(bounds[1].left>=bounds[0].right-2f)
        assertTrue(bounds[3].left>=bounds[2].right-2f)
        val sortBounds=compose.onNodeWithTag("library-sort").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val searchBounds=compose.onNodeWithTag("library-search").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val countBounds=compose.onNodeWithTag("library-count").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(sortBounds.top>=maxOf(bounds[2].bottom,bounds[3].bottom)-2f)
        assertTrue(searchBounds.top>=sortBounds.bottom-2f)
        assertTrue(countBounds.top>=searchBounds.bottom-2f)
        compose.onNodeWithTag("library-sort").performClick()
        compose.onNodeWithTag("library-sort-TITLE_DESC").performClick()
        compose.onNodeWithTag("library-sort")
            .assertTextContains(app.getString(R.string.account_library_sort_descending))
        compose.onNodeWithTag("library-sort").performClick()
        compose.onNodeWithTag("library-sort-AUTHOR").performClick()
        compose.onNodeWithTag("library-sort")
            .assertTextContains(app.getString(R.string.account_library_sort_author))
    }

    @Test fun libraryFiltersStackAtLargeFontAndRemainSelectable() {
        showFilterControls(280,1.5f,R.string.search_category_comic_pdf)
        val tags=listOf("ALL",BookKind.TEXT,BookKind.AUDIO,BookKind.COMIC)
        val bounds=tags.map {
            compose.onNodeWithTag("library-kind-"+it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        for(i in 1 until bounds.size) {
            assertEquals(bounds[0].left,bounds[i].left,2f)
            assertTrue(bounds[i].top>=bounds[i-1].bottom-2f)
        }
        compose.onNodeWithTag("library-kind-"+BookKind.COMIC).performClick().assertIsSelected()
        compose.onNodeWithTag("library-kind-ALL").assertIsNotSelected()
    }

    private fun refreshFailureRecovery(paged: Boolean) {
        val entered=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        val id=if(paged) "fixture-yandex" else "fixture-litres"
        val previous=BookReference(id,"fixture-book","QA fixture title",kind=BookKind.TEXT)
        val replacement=BookReference(id,"fresh","QA refreshed title",kind=BookKind.TEXT)
        val calls=AtomicInteger()
        val source=Fixture(paged,BookKind.TEXT,refreshResponse={ attempt ->
            calls.incrementAndGet()
            when(attempt) {
                1 -> listOf(previous)
                2 -> {
                    entered.complete(Unit)
                    release.await()
                    throw CatalogFailure("network")
                }
                3 -> listOf(replacement)
                4 -> throw CatalogFailure("auth")
                else -> error("Unexpected refresh")
            }
        })
        show(source)
        val key=if(paged) "paged-library-header" else "library-source-header"
        fun header(tag: String): SemanticsNodeInteraction {
            compose.onNodeWithTag("qa-library").performScrollToKey(key)
            return compose.onNodeWithTag(tag).performScrollTo()
        }
        fun headerText(resource: Int): SemanticsNodeInteraction {
            compose.onNodeWithTag("qa-library").performScrollToKey(key)
            return compose.onNodeWithText(app.getString(resource)).performScrollTo()
        }
        header("library-refresh").performClick()
        compose.waitUntil(10000) { entered.isCompleted }
        header("library-progress").assertIsDisplayed()
        header("library-refresh").assertIsNotEnabled()
        header("library-count").assertTextContains(app.getString(R.string.account_library_loaded_shown,1,1))
        scrollTo(previous)
        release.complete(Unit)
        compose.onNodeWithTag("qa-library").performScrollToKey(key)
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag("library-refresh").fetchSemanticsNodes()
                .any { !it.config.contains(SemanticsProperties.Disabled) }
        }
        headerText(R.string.search_network).assertIsDisplayed()
        headerText(R.string.account_library_previous).assertIsDisplayed()
        header("library-count").assertTextContains(app.getString(R.string.account_library_loaded_shown,1,1))
        scrollTo(previous)
        if(paged) {
            compose.onNodeWithTag("qa-library").performScrollToKey(key)
            compose.onNode(hasText(app.getString(R.string.account_library_refresh)) and
                !hasTestTag("library-refresh")).performScrollTo().assertIsEnabled().performClick()
        } else header("library-refresh").performClick()
        compose.waitUntil(10000) {
            calls.get()==3 && compose.onAllNodesWithTag("library-refresh").fetchSemanticsNodes()
                .any { !it.config.contains(SemanticsProperties.Disabled) }
        }
        scrollTo(replacement)
        header("library-count").assertTextContains(app.getString(R.string.account_library_loaded_shown,1,1))
        compose.onNodeWithText(app.getString(R.string.account_library_previous)).assertDoesNotExist()
        header("library-refresh").performClick()
        compose.waitUntil(10000) {
            calls.get()==4 && compose.onAllNodesWithTag("library-refresh").fetchSemanticsNodes()
                .any { !it.config.contains(SemanticsProperties.Disabled) }
        }
        headerText(R.string.account_library_signin).assertIsDisplayed()
        compose.onNodeWithTag("library-count").assertDoesNotExist()
        compose.onNodeWithText(replacement.title).assertDoesNotExist()
        assertEquals(0,writes.get())
        assertEquals(4,calls.get())
    }

    @Test fun pagedLibraryRefreshFailureRetainsListAndAuthClearsIt() {
        refreshFailureRecovery(true)
    }

    @Test fun snapshotLibraryRefreshFailureRetainsListAndAuthClearsIt() {
        refreshFailureRecovery(false)
    }
}
