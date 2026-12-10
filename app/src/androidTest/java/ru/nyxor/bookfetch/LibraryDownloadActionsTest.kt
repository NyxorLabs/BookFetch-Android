package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.*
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

    private class Fixture(private val paged: Boolean, kind: String): BookProvider {
        override val id=if(paged) "fixture-yandex" else "fixture-litres"
        val book=BookReference(id,"fixture-book","QA fixture title",kind=kind,
            metadata=BookMetadata(annotation="Long annotation ".repeat(100),
                topics=List(35) { "Topic number "+it }))
        override val supportsAccountLibrary=true
        override val supportsUnifiedAccountLibrary get()=paged
        override val accountLibraryViews get()=if(paged) setOf(AccountLibraryView.TEXT) else emptySet()
        override val downloadKinds=setOf(BookKind.TEXT,BookKind.COMIC)
        override val supportsEbookFormats get()=!paged
        override val supportsOriginalComicFormats get()=!paged
        override suspend fun accountLibrary()=AccountLibrarySnapshot(emptyList(),listOf(book),true)
        override suspend fun unifiedAccountLibrary()=AccountLibraryPage(listOf(book))
        override suspend fun search(query: String,cursor: String?): SearchPage=error("Unexpected search")
        override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
        override suspend fun ebookFormats(bookId: String): List<EbookFormat> {
            check(bookId==book.id)
            return if(book.kind==BookKind.COMIC) listOf(EbookFormat.PDF)
                else listOf(EbookFormat.EPUB,EbookFormat.FB2)
        }
    }

    private fun show(source: Fixture,jobs: List<DownloadJobEntity> = emptyList()) {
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
        val queue=DownloadQueue(dao,emptyMap(),deleteOutput={_,_->error("Unexpected delete")},
            clearPartial={},readPartial={0L to null})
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
        compose.onNodeWithTag("book-details-download").assertIsDisplayed().assertIsEnabled()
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
}
