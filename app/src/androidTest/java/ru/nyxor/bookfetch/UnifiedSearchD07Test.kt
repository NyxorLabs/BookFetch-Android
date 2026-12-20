package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.nyxor.bookfetch.provider.*

/** Real unified search UI with deterministic providers; no accounts, network,
 * existing records, or download operations are used. */
@RunWith(AndroidJUnit4::class)
class UnifiedSearchD07Test {
    @get:Rule val compose = createComposeRule()

    private class Fixture(
        override val id: String,
        private val response: suspend (SearchRequest, Int) -> SearchResponse
    ) : BookProvider {
        val requests = java.util.Collections.synchronizedList(mutableListOf<SearchRequest>())
        override fun displayName(language: String) = "Fixture " + id
        override suspend fun search(query: String, cursor: String?): SearchPage =
            error("Unexpected legacy search")
        override suspend fun acquisitions(bookId: String): List<Acquisition> =
            error("Unexpected acquisition")
        override suspend fun search(request: SearchRequest): SearchResponse {
            requests.add(request)
            return response(request, requests.size)
        }
    }

    private fun queue() = DownloadQueue(object : DownloadDao {
        override fun observeAll(): Flow<List<DownloadJobEntity>> = flowOf(emptyList())
        override fun observeCount() = flowOf(0)
        override suspend fun find(id: String): DownloadJobEntity? = null
        override suspend fun findBook(providerId: String, bookId: String): DownloadJobEntity? = null
        override suspend fun nextQueued(): DownloadJobEntity? = null
        override suspend fun recoverInterrupted() = Unit
        override suspend fun upsert(job: DownloadJobEntity) { error("Unexpected download write") }
        override suspend fun delete(job: DownloadJobEntity) { error("Unexpected delete") }
    }, emptyMap(), deleteOutput = { _, _ -> error("Unexpected output deletion") },
        clearPartial = {}, readPartial = { 0L to null })

    private fun header(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("qa-d07").performScrollToKey("search-header")
        return compose.onNodeWithTag(tag).performScrollTo()
    }

    private fun headerText(text: String, substring: Boolean = false): SemanticsNodeInteraction {
        compose.onNodeWithTag("qa-d07").performScrollToKey("search-header")
        return compose.onNodeWithText(text, substring = substring).performScrollTo()
    }

    private fun footer(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("qa-d07").performScrollToKey("search-unified-more")
        return compose.onNodeWithTag(tag).performScrollTo()
    }

    private fun pageProgress(label: String) {
        compose.onNodeWithTag("multi-page-progress").assertIsDisplayed()
            .assertTextContains(label)
            .assert(SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test fun delayedSearchCancellationRetryAndPagingKeepFrozenCyrillicQuery() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
        val term = "Ночной дозор"
        val draft = "Другой запрос"
        val cancelled = CompletableDeferred<Unit>()
        val slowStarted = CompletableDeferred<Unit>()
        val nextStarted = CompletableDeferred<Unit>()
        val releaseNext = CompletableDeferred<Unit>()
        val aFirst = BookReference("a", "first", term, kind = BookKind.TEXT)
        val aNext = BookReference("a", "next", "Дневной дозор", kind = BookKind.TEXT)
        val bFirst = BookReference("b", "first", term, kind = BookKind.AUDIO)
        val a = Fixture("a") { request, attempt ->
            check(request.query == term)
            when (attempt) {
                1 -> {
                    check(request.cursor == null)
                    SearchResponse(listOf(aFirst), nextCursor = "a-next", totalCount = 2)
                }
                2 -> {
                    check(request.cursor == "a-next")
                    nextStarted.complete(Unit)
                    releaseNext.await()
                    SearchResponse(listOf(aNext), totalCount = 2)
                }
                else -> error("Unexpected source A attempt")
            }
        }
        val b = Fixture("b") { request, attempt ->
            check(request.query == term && request.cursor == null)
            when (attempt) {
                1 -> {
                    slowStarted.complete(Unit)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                }
                2 -> throw CatalogFailure("network")
                3 -> SearchResponse(listOf(bFirst), totalCount = 1)
                else -> error("Unexpected source B attempt")
            }
        }
        val session = UnifiedSearchSession()
        val queue = queue()
        val sources = listOf(a, b)
        val ids = setOf("a", "b")
        compose.setContent {
            MaterialTheme {
                var query by remember { mutableStateOf("") }
                val scope = rememberCoroutineScope()
                ProviderSearchScreen(a, app.coverLoader, queue, AppSettings(),
                    session.actions, scope, session.actions.scroll, query, { query = it },
                    emptyList(), Modifier.fillMaxSize().testTag("qa-d07"),
                    sources = sources, unified = session, selectedIds = ids) {}
            }
        }

        // Compose text semantics accepts Unicode without depending on the AVD IME.
        header("search-query").performTextReplacement(term)
        header("search-submit").performClick()
        compose.waitUntil(10000) {
            slowStarted.isCompleted && session.snapshot?.books?.size == 1 && session.busy
        }
        header("search-submit").assertIsNotEnabled()
        headerText(app.getString(R.string.search_source_loading), substring = true).assertIsDisplayed()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
            .assertCountEquals(1)
        headerText(app.getString(R.string.search_cancel_action)).performClick()
        compose.waitUntil(10000) { cancelled.isCompleted && !session.busy }
        compose.runOnIdle {
            assertEquals(listOf(aFirst), session.snapshot!!.books)
            assertEquals(SearchStatus.CANCELLED, session.snapshot!!.sources.getValue("b").results.status)
        }

        footer("multi-next-b").assertIsEnabled().performClick()
        compose.waitUntil(10000) {
            !session.busy && session.snapshot?.sources?.get("b")?.results?.status == SearchStatus.ERROR
        }
        // The same error is intentionally visible in two places. Check both
        // explicitly instead of globally selecting a non-unique text node.
        header("multi-header-status-b").assertIsDisplayed()
            .assertTextContains(app.getString(R.string.search_network),substring=true)
        footer("multi-footer-status-b").assertIsDisplayed()
            .assertTextContains(app.getString(R.string.search_network),substring=true)
        footer("multi-next-b").assertIsEnabled().performClick()
        compose.waitUntil(10000) {
            !session.busy && session.snapshot?.books?.size == 2
        }
        compose.runOnIdle { assertEquals(setOf(aFirst, bFirst), session.snapshot!!.books.toSet()) }
        compose.onNodeWithTag("multi-footer-status-b").assertDoesNotExist()
        header("multi-header-status-b").assertIsDisplayed()
            .assertTextContains(app.getString(R.string.search_compact_count,1,1),substring=true)

        header("search-query").performTextReplacement(draft)
        headerText(app.getString(R.string.search_options_changed)).assertIsDisplayed()
        headerText(app.getString(R.string.search_results_for, term)).assertIsDisplayed()
        footer("multi-next-all").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(term, session.snapshot!!.request.query)
            assertEquals(1, a.requests.size)
            assertEquals(3, b.requests.size)
        }

        header("search-query").performTextReplacement(term)
        footer("multi-next-all").assertIsEnabled().performClick()
        compose.waitUntil(10000) { nextStarted.isCompleted && session.busy }
        footer("multi-next-all").assertIsDisplayed().assertIsNotEnabled()
        pageProgress(app.getString(R.string.search_loading_more))
        compose.onNodeWithTag("multi-next-cancel").assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle {
            assertEquals(setOf(aFirst, bFirst), session.snapshot!!.books.toSet())
            assertEquals(2,a.requests.size)
            assertFalse(session.pendingFooter!!.retry)
        }
        releaseNext.complete(Unit)
        compose.waitUntil(10000) {
            !session.busy && session.snapshot?.books?.size == 3
        }
        compose.runOnIdle {
            assertEquals(setOf(aFirst, bFirst, aNext), session.snapshot!!.books.toSet())
            assertEquals(listOf(null, "a-next"), a.requests.map { it.cursor })
            assertEquals(listOf(null, null, null), b.requests.map { it.cursor })
            assertTrue((a.requests + b.requests).all { it.query == term })
        }
        compose.runOnIdle { assertNull(session.pendingFooter) }
        compose.onNodeWithTag("qa-d07").performScrollToKey("book-" + unifiedBookKey(aNext))
        compose.onNodeWithTag("book-details-" + unifiedBookKey(aNext)).assertIsDisplayed()
    }

    @Test fun repeatedTapAtOriginalLoadMorePointKeepsSearchOpen() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
        val term = "Dostoevsky"
        val firstPage = List(8) { BookReference("a", "first-$it", "Book $it", kind = BookKind.TEXT) }
        val next = BookReference("a", "next", "Next book", kind = BookKind.TEXT)
        val pageStarted = CompletableDeferred<Unit>()
        val releasePage = CompletableDeferred<Unit>()
        val source = Fixture("a") { request, attempt ->
            when (attempt) {
                1 -> SearchResponse(firstPage, nextCursor = "page-2")
                2 -> {
                    check(request.cursor == "page-2")
                    pageStarted.complete(Unit)
                    releasePage.await()
                    throw CatalogFailure("network")
                }
                3 -> SearchResponse(listOf(firstPage.last(), next))
                else -> error("Unexpected extra page request")
            }
        }
        val session = UnifiedSearchSession()
        val queue = queue()
        compose.setContent {
            MaterialTheme {
                ProviderSearchScreen(source, app.coverLoader, queue, AppSettings(),
                    session.actions, rememberCoroutineScope(), session.actions.scroll, term, {},
                    emptyList(), Modifier.fillMaxSize().testTag("qa-d07"), unified = session) {}
            }
        }
        header("search-submit").performClick()
        compose.waitUntil(10000) { !session.busy && session.snapshot?.books?.size == 8 }

        // Capture the screen point once. Re-finding the footer between taps would
        // follow its new position and miss the accidental navigation in Attempt-02.
        val point = footer("multi-next-all").fetchSemanticsNode().boundsInRoot.center
        val root = compose.onRoot()
        root.performTouchInput { click(point) }
        compose.waitUntil(10000) { pageStarted.isCompleted && session.busy }
        pageProgress(app.getString(R.string.search_loading_more))
        root.performTouchInput { advanceEventTime(120); click(point) }
        compose.runOnIdle {
            assertEquals(listOf(null, "page-2"), source.requests.map { it.cursor })
            assertTrue("Second tap opened Details", session.actions.catalogRoutes.value.isEmpty())
        }
        pageProgress(app.getString(R.string.search_loading_more))
        releasePage.complete(Unit)
        compose.waitUntil(10000) { !session.busy }
        compose.runOnIdle { assertEquals(firstPage, session.snapshot!!.books) }
        footer("multi-next-a").assertIsEnabled().performClick()
        compose.waitUntil(10000) { !session.busy && session.snapshot?.books?.size == 9 }
        compose.runOnIdle {
            assertEquals(firstPage + next, session.snapshot!!.books)
            assertEquals(listOf(null, "page-2", "page-2"), source.requests.map { it.cursor })
        }
        compose.onNodeWithTag("qa-d07").performScrollToKey("book-" + unifiedBookKey(next))
        compose.onNodeWithTag("book-details-" + unifiedBookKey(next)).performTouchInput { click() }
        compose.onNodeWithTag("book-details-content").assertIsDisplayed()
    }

    @Test fun paginationProgressStaysVisibleWhenFastSourcePushesFooterOffscreen() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
        val term = "Sherlock"
        val first = BookReference("a", "first", term, kind = BookKind.TEXT)
        val other = BookReference("b", "first", term, kind = BookKind.TEXT)
        val extra = List(20) { BookReference("a", "extra-$it", term, kind = BookKind.TEXT) }
        val last = BookReference("b", "last", term, kind = BookKind.TEXT)
        val fastStarted = CompletableDeferred<Unit>()
        val slowStarted = CompletableDeferred<Unit>()
        val releaseFast = CompletableDeferred<Unit>()
        val releaseError = CompletableDeferred<Unit>()
        val releaseRetry = CompletableDeferred<Unit>()
        val fast = Fixture("a") { request, attempt ->
            check(request.query == term)
            when (attempt) {
                1 -> SearchResponse(listOf(first), nextCursor = "a-page")
                2 -> {
                    check(request.cursor == "a-page")
                    fastStarted.complete(Unit)
                    releaseFast.await()
                    SearchResponse(listOf(first) + extra, nextCursor = "a-after")
                }
                else -> error("Unexpected extra request to fast source")
            }
        }
        val slow = Fixture("b") { request, attempt ->
            check(request.query == term)
            when (attempt) {
                1 -> SearchResponse(listOf(other), nextCursor = "b-page")
                2 -> {
                    check(request.cursor == "b-page")
                    slowStarted.complete(Unit)
                    releaseError.await()
                    throw CatalogFailure("network")
                }
                3 -> {
                    check(request.cursor == "b-page")
                    releaseRetry.await()
                    SearchResponse(listOf(other, last, last))
                }
                else -> error("Unexpected extra request to slow source")
            }
        }
        val session = UnifiedSearchSession()
        val queue = queue()
        val sources = listOf(fast, slow)
        val ids = setOf("a", "b")
        compose.setContent {
            MaterialTheme {
                var query by remember { mutableStateOf("") }
                val scope = rememberCoroutineScope()
                ProviderSearchScreen(fast, app.coverLoader, queue, AppSettings(),
                    session.actions, scope, session.actions.scroll, query, { query = it },
                    emptyList(), Modifier.fillMaxSize().testTag("qa-d07"),
                    sources = sources, unified = session, selectedIds = ids) {}
            }
        }
        header("search-query").performTextReplacement(term)
        header("search-submit").performClick()
        compose.waitUntil(10000) { !session.busy && session.snapshot?.books?.size == 2 }
        val loadMore = footer("multi-next-all")
        loadMore.assertTextContains(app.getString(R.string.series_load_more))
            .performTouchInput { click() }
        compose.waitUntil(10000) { fastStarted.isCompleted && slowStarted.isCompleted }
        footer("multi-next-all").assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(2, fast.requests.size)
            assertEquals(2, slow.requests.size)
            assertEquals(setOf(first, other), session.snapshot!!.books.toSet())
        }

        releaseFast.complete(Unit)
        compose.waitUntil(10000) { session.busy && session.snapshot?.books?.size == 22 }
        // Check the current viewport after the fast page moves the lazy footer.
        // Scrolling to a progress node here would hide the defect.
        pageProgress(app.getString(R.string.search_loading_more))
        compose.runOnIdle {
            assertEquals(2, fast.requests.size)
            assertEquals(2, slow.requests.size)
        }

        releaseError.complete(Unit)
        compose.waitUntil(10000) { !session.busy }
        compose.onNodeWithTag("multi-page-progress").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals((listOf(first, other) + extra).toSet(), session.snapshot!!.books.toSet())
        }
        footer("multi-footer-status-b").assertTextContains(app.getString(R.string.search_network), substring = true)
        footer("multi-next-b").assertIsEnabled().performClick()
        compose.waitUntil(10000) { session.busy && slow.requests.size == 3 }
        pageProgress(app.getString(R.string.search_retrying_source, "Fixture b"))
        releaseRetry.complete(Unit)
        compose.waitUntil(10000) { !session.busy && session.snapshot?.books?.size == 23 }
        compose.runOnIdle {
            assertEquals((listOf(first, other, last) + extra).toSet(), session.snapshot!!.books.toSet())
            assertEquals(listOf(null, "a-page"), fast.requests.map { it.cursor })
            assertEquals(listOf(null, "b-page", "b-page"), slow.requests.map { it.cursor })
        }
        compose.onNodeWithTag("multi-page-progress").assertDoesNotExist()
        compose.onNodeWithTag("multi-footer-status-b").assertDoesNotExist()
        footer("multi-next-all").assertIsEnabled()
    }

    /** Actual footer, real search session, controlled provider responses. No live network. */
    @Test fun paginationFooterCancelsRetriesAndRejectsDuplicateAtLargeFont() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val term = "Ночной дозор"
        val first = BookReference("a","first",term,kind=BookKind.TEXT)
        val next = BookReference("a","next","Дневной дозор",kind=BookKind.TEXT)
        val pending = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val retryPending = CompletableDeferred<Unit>()
        val releaseRetry = CompletableDeferred<Unit>()
        val source = Fixture("a") { request, attempt ->
            check(request.query == term)
            when(attempt) {
                1 -> {
                    check(request.cursor == null)
                    SearchResponse(listOf(first),nextCursor="next",totalCount=2)
                }
                2 -> {
                    check(request.cursor == "next")
                    pending.complete(Unit)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                }
                3 -> {
                    check(request.cursor == "next")
                    throw CatalogFailure("network")
                }
                4 -> {
                    check(request.cursor == "next")
                    retryPending.complete(Unit)
                    releaseRetry.await()
                    SearchResponse(listOf(next),totalCount=2)
                }
                else -> error("Unexpected extra request")
            }
        }
        val registry = ProviderRegistry(listOf(source))
        val ids = setOf("a")
        val session = UnifiedSearchSession()
        lateinit var scope: kotlinx.coroutines.CoroutineScope
        compose.setContent {
            MaterialTheme {
                scope=rememberCoroutineScope()
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,2f)) {
                    Column(Modifier.width(300.dp).verticalScroll(rememberScrollState())) {
                        UnifiedSearchPendingPage(session, registry)
                        UnifiedSearchFooter(session,registry,ids,term,scope,{})
                    }
                }
                LaunchedEffect(Unit) { session.start(registry,ids,term,scope) }
            }
        }
        fun control(tag: String) = compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        fun target(tag: String) {
            val node=control(tag).fetchSemanticsNode()
            assertTrue("Target too short: "+tag,
                node.boundsInRoot.height >= 48f*app.resources.displayMetrics.density-1f)
        }
        compose.waitUntil(10000) { !session.busy && session.snapshot?.books?.size==1 }
        target("multi-next-all")
        control("multi-next-all").assertIsEnabled().performClick()
        compose.waitUntil(10000) { pending.isCompleted && session.busy }
        control("multi-next-all").assertIsNotEnabled()
        pageProgress(app.getString(R.string.search_loading_more))
        target("multi-next-cancel")
        compose.runOnIdle {
            session.more(registry,ids,term,ids,false,scope)
            assertEquals(2,source.requests.size)
            assertEquals(listOf(first),session.snapshot!!.books)
        }
        control("multi-next-cancel").assertIsEnabled().performClick()
        compose.waitUntil(10000) { cancelled.isCompleted && !session.busy }
        compose.runOnIdle {
            assertNull(session.pendingFooter)
            assertEquals(SearchStatus.CANCELLED,session.snapshot!!.sources.getValue("a").results.status)
            assertEquals(listOf(first),session.snapshot!!.books)
        }
        control("multi-next-a").assertIsEnabled().performClick()
        compose.waitUntil(10000) {
            !session.busy && session.snapshot?.sources?.get("a")?.results?.status==SearchStatus.ERROR
        }
        control("multi-footer-status-a").assertTextContains(app.getString(R.string.search_network),substring=true)
        target("multi-next-a")
        control("multi-next-a").assertIsEnabled().performClick()
        compose.waitUntil(10000) { retryPending.isCompleted && session.busy }
        control("multi-next-a").assertIsNotEnabled()
        pageProgress(app.getString(R.string.search_retrying_source, "Fixture a"))
        control("multi-next-cancel").assertIsEnabled()
        releaseRetry.complete(Unit)
        compose.waitUntil(10000) { !session.busy && session.snapshot?.books?.size==2 }
        compose.runOnIdle {
            assertNull(session.pendingFooter)
            assertEquals(setOf(first,next),session.snapshot!!.books.toSet())
            assertEquals(listOf(null,"next","next","next"),source.requests.map { it.cursor })
            assertTrue(source.requests.all { it.query==term })
        }
        compose.onNodeWithTag("multi-footer-status-a").assertDoesNotExist()
        compose.onNodeWithTag("multi-next-a").assertDoesNotExist()
    }
}
