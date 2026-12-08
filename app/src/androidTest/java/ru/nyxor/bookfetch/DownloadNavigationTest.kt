package ru.nyxor.bookfetch

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import ru.nyxor.bookfetch.provider.*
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
        val rows=MutableStateFlow((1..500).map { index ->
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
            compose.onAllNodesWithTag("route-DOWNLOADS").fetchSemanticsNodes()
                .any { it.config.contains(SemanticsActions.ScrollToIndex) }
        }
        compose.onNodeWithText("QA history 500").assertDoesNotExist()
        compose.onNodeWithTag("nav-LIBRARY").performClick()
        compose.onNodeWithTag("route-LIBRARY").performScrollToKey("saved-qa-250")
        compose.onNodeWithText("QA history 250").assertIsDisplayed()
        compose.onNodeWithText("QA history 1").assertDoesNotExist()
        compose.onNodeWithTag("nav-DOWNLOADS").performClick()
        compose.onNodeWithTag("route-DOWNLOADS").performScrollToKey("job-qa-250")
        val anchor=compose.onNodeWithText("QA history 250")
        anchor.assertIsDisplayed()
        fun offset(): Float=compose.onNodeWithTag("route-DOWNLOADS")
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val previous=offset()
        assertTrue("Expected a nonzero history offset",previous>0f)
        val count=subscriptions.get()
        val top=anchor.fetchSemanticsNode().boundsInRoot.top
        repeat(2) {
            compose.onNodeWithTag("nav-SEARCH").performClick()
            compose.onNodeWithTag("nav-DOWNLOADS").performClick()
            compose.waitForIdle()
            anchor.assertIsDisplayed()
            assertEquals(previous,offset(),0.01f)
            assertEquals(top,anchor.fetchSemanticsNode().boundsInRoot.top,1f)
            assertEquals("History must not be recollected on tab changes",count,subscriptions.get())
        }
        compose.onNodeWithTag("nav-LIBRARY").performClick()
        compose.onNodeWithText("QA history 250").assertIsDisplayed()
    }

    @Test fun fiveHundredSearchCardsRemainLazyOnNarrowLargeFontLayout() {
        val emptyDao=object: DownloadDao {
            override fun observeAll(): Flow<List<DownloadJobEntity>> = flowOf(emptyList())
            override fun observeCount()=flowOf(0)
            override suspend fun find(id: String): DownloadJobEntity?=null
            override suspend fun findBook(providerId: String,bookId: String): DownloadJobEntity?=null
            override suspend fun nextQueued(): DownloadJobEntity?=null
            override suspend fun recoverInterrupted()=Unit
            override suspend fun upsert(job: DownloadJobEntity) { error("Unexpected write") }
            override suspend fun delete(job: DownloadJobEntity) { error("Unexpected delete") }
        }
        val queue=DownloadQueue(emptyDao,emptyMap(),deleteOutput={_,_->},clearPartial={},readPartial={0L to null})
        val provider=object: BookProvider {
            override val id="yandex"
            override suspend fun search(query: String,cursor: String?)=error("Unexpected network search")
            override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected export")
        }
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
        compose.setContent {
            MaterialTheme {
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,1.5f)) {
                    Box(Modifier.width(320.dp).fillMaxHeight()) {
                        val search=remember { ProviderSearchState().apply {
                            results=SearchResults(activeQuery="fixture",status=SearchStatus.SUCCESS,
                                books=(1..500).map { BookReference("yandex","TextBook:fixture-"+it,
                                    "QA search "+it,authors=listOf("Long fixture author name"),kind="TextBook") })
                        } }
                        val scope=rememberCoroutineScope()
                        val scroll=remember { LazyListState() }
                        ProviderSearchScreen(provider,app.coverLoader,queue,AppSettings(),search,scope,scroll,
                            "fixture",{},emptyList(),Modifier.testTag("large-font-search")) {}
                    }
                }
            }
        }
        compose.onNodeWithText("QA search 500").assertDoesNotExist()
        val list=compose.onNodeWithTag("large-font-search")
        list.performScrollToKey("book-TextBook:fixture-250")
        compose.onNodeWithText("QA search 250").assertIsDisplayed()
        compose.onNodeWithText("QA search 1").assertDoesNotExist()
        list.performScrollToKey("book-TextBook:fixture-500")
        compose.onNodeWithText("QA search 500").assertIsDisplayed()
    }
}
