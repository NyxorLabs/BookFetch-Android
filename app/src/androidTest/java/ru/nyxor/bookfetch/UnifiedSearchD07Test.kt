package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
            .assertTextContains(app.getString(R.string.search_loading_more))
        compose.onNodeWithTag("multi-next-progress",useUnmergedTree=true).assertIsDisplayed()
        footer("multi-next-cancel").assertIsEnabled()
        compose.runOnIdle {
            assertEquals(setOf(aFirst, bFirst), session.snapshot!!.books.toSet())
            assertEquals(2,a.requests.size)
            assertFalse(session.pendingFooter!!.retry)
        }
        headerText(app.getString(R.string.search_cancel_action)).assertIsDisplayed()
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
}
