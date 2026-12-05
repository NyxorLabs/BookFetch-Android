package ru.nyxor.bookfetch

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class DownloadNavigationTest {
    @get:Rule val compose=createComposeRule()

    @Test fun returningToDownloadsRetainsScrollAndDoesNotRestartHistoryQuery() {
        val rows=MutableStateFlow((1..12).map { index ->
            DownloadJobEntity("qa-"+index,"yandex","TextBook:qa-"+index,
                "QA history "+index,state=QueueStates.COMPLETED,createdAt=index.toLong(),
                bytesDownloaded=1000,totalBytes=1000,exportAuthorized=true)
        })
        val subscriptions=AtomicInteger()
        val dao=object: DownloadDao {
            override fun observeAll(): Flow<List<DownloadJobEntity>> =
                rows.onStart { subscriptions.incrementAndGet();delay(1000) }
            override fun observeCount()=rows.map { it.size }
            override suspend fun find(id: String)=rows.value.firstOrNull { it.id==id }
            override suspend fun findBook(providerId: String,bookId: String)=
                rows.value.firstOrNull { it.providerId==providerId && it.bookId==bookId }
            override suspend fun nextQueued(): DownloadJobEntity?=null
            override suspend fun recoverInterrupted()=Unit
            override suspend fun upsert(job: DownloadJobEntity) { error("Unexpected write") }
            override suspend fun delete(job: DownloadJobEntity) { error("Unexpected delete") }
        }
        val queue=DownloadQueue(dao,emptyMap(),deleteOutput={_,_->},clearPartial={},
            readPartial={0L to null})
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
        compose.setContent {
            MaterialTheme {
                BookFetchApp(app,AppSettings(),false,{},queue,{})
            }
        }
        compose.onNodeWithTag("nav-DOWNLOADS").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("QA history 12").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("nav-LIBRARY").performClick()
        compose.onNodeWithText("QA history 1").assertIsDisplayed()
        compose.onNodeWithTag("nav-DOWNLOADS").performClick()
        val anchor=compose.onNodeWithText("QA history 10")
        anchor.performScrollTo().assertIsDisplayed()
        fun offset(): Float=compose.onNodeWithTag("route-DOWNLOADS")
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val previous=offset()
        assertTrue("Expected a nonzero history offset",previous>0f)
        val count=subscriptions.get()
        repeat(2) {
            compose.onNodeWithTag("nav-SEARCH").performClick()
            compose.onNodeWithTag("nav-DOWNLOADS").performClick()
            compose.waitForIdle()
            anchor.assertIsDisplayed()
            assertEquals(previous,offset(),1f)
            assertEquals("History must not be recollected on tab changes",count,subscriptions.get())
        }
    }
}
