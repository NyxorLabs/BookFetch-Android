package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.nyxor.bookfetch.provider.*
import java.util.concurrent.atomic.AtomicInteger

/** Real search screen, deterministic provider responses and no account/network access. */
@RunWith(AndroidJUnit4::class)
class SearchCategoryIntegrationTest {
    @get:Rule val compose=createComposeRule()
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
    private val allKinds=setOf(BookKind.TEXT,BookKind.SERIAL,BookKind.AUDIO,BookKind.COMIC,BookKind.SERIES)

    private class FixtureProvider(override val id: String,override val searchKinds: Set<String>): BookProvider {
        val searches=AtomicInteger()
        val seriesRequests=AtomicInteger()
        override val supportsSeries get()=BookKind.SERIES in searchKinds
        private fun book(key: String,kind: String)=BookReference(id,key,"QA "+id+" "+key,kind=kind)
        override suspend fun search(query: String,cursor: String?): SearchPage {
            searches.incrementAndGet()
            require(query.startsWith("fixture"))
            return if(id=="a") when(cursor) {
                null -> SearchPage(listOf(book("text",BookKind.TEXT),book("serial",BookKind.SERIAL),
                    book("text",BookKind.TEXT)),"next")
                "next" -> SearchPage(listOf(book("audio",BookKind.AUDIO),book("series",BookKind.SERIES),
                    book("comic",BookKind.COMIC),book("other",BookKind.UNKNOWN),book("text",BookKind.TEXT)))
                else -> error("Unexpected cursor")
            } else {
                check(cursor==null)
                SearchPage(listOf(book("text",BookKind.TEXT)))
            }
        }
        override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
        override suspend fun series(bookId: String): SeriesContents {
            check(bookId=="series")
            seriesRequests.incrementAndGet()
            return SeriesContents(listOf(book("member",BookKind.TEXT)))
        }
    }

    private fun queue()=DownloadQueue(object: DownloadDao {
        override fun observeAll(): Flow<List<DownloadJobEntity>> = flowOf(emptyList())
        override fun observeCount()=flowOf(0)
        override suspend fun find(id: String): DownloadJobEntity?=null
        override suspend fun findBook(providerId: String,bookId: String): DownloadJobEntity?=null
        override suspend fun nextQueued(): DownloadJobEntity?=null
        override suspend fun recoverInterrupted()=Unit
        override suspend fun upsert(job: DownloadJobEntity) { error("Unexpected download write") }
        override suspend fun delete(job: DownloadJobEntity) { error("Unexpected delete") }
    },emptyMap(),deleteOutput={_,_->error("Unexpected output deletion")},clearPartial={},
        readPartial={0L to null})

    private fun header(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("qa-search").performScrollToKey("search-header")
        return compose.onNodeWithTag(tag).performScrollTo()
    }
    private fun choose(category: SearchCategory) {
        header("search-category").performClick()
        compose.onNodeWithTag("search-category-"+category.name).performScrollTo().performClick()
    }
    private fun switch(id: String) {
        header("search-source").performClick()
        compose.onNodeWithTag("search-source-"+id).performClick()
    }
    private fun showBook(id: String,title: String) {
        compose.onNodeWithTag("qa-search").performScrollToKey("book-"+id)
        compose.onNodeWithText(title).assertIsDisplayed()
    }
    private fun awaitResults(state: ProviderSearchState,count: Int) {
        compose.waitUntil(10000) { state.results.status==SearchStatus.SUCCESS && state.results.books.size==count }
    }

    @Test fun unifiedSearchKeepsCategoriesWithoutResultFilterDialog() {
        val provider=FixtureProvider("a",allKinds)
        val session=UnifiedSearchSession()
        val registry=ProviderRegistry(listOf(provider))
        compose.setContent {
            MaterialTheme {
                val scope=rememberCoroutineScope()
                androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
                    UnifiedSearchHeader(session,registry,listOf(provider),setOf("a"),
                        "fixture",{},scope,{},false,onReset={},onPage={})
                }
            }
        }
        compose.onNodeWithTag("multi-category-ALL").assertIsSelected()
        compose.onNodeWithTag("search-submit").performClick()
        compose.waitUntil(10000) { session.snapshot?.books?.isNotEmpty()==true && !session.busy }
        compose.onNodeWithTag("multi-filters").assertDoesNotExist()
        compose.onNodeWithTag("multi-category-ALL").assertIsSelected()
        compose.runOnIdle {
            assertTrue(session.snapshot!!.request.filters.isEmpty())
        }
    }

    @Test fun unifiedCategoriesWrapInNarrowViewport() {
        val categories=setOf(SearchType.ALL,SearchType.TEXT,SearchType.AUDIO,SearchType.COMIC,
            SearchType.SERIES,SearchType.PERSON)
        var selected by mutableStateOf(SearchType.ALL)
        compose.setContent {
            MaterialTheme {
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,1.3f)) {
                    Box(Modifier.width(300.dp).height(420.dp)) {
                        SearchCategoryChips(categories,selected,mapOf(SearchType.ALL to 200),true) { selected=it }
                    }
                }
            }
        }
        categories.forEach { compose.onNodeWithTag("multi-category-"+it.name).assertIsDisplayed() }
        val rows=categories.map {
            compose.onNodeWithTag("multi-category-"+it.name).fetchSemanticsNode().boundsInRoot.top
        }.distinct()
        assertTrue(rows.size>1)
        compose.onNodeWithTag("multi-category-TEXT").performClick().assertIsSelected()
        compose.onNodeWithTag("multi-category-COMIC").performClick().assertIsSelected()
        compose.onNodeWithTag("multi-category-TEXT_AND_COMICS").assertDoesNotExist()
        compose.onNodeWithTag("multi-category-PERSON").performClick().assertIsSelected()
    }

    @Test fun filterAndPaginationPreserveIndependentProviderSessions() {
        val a=FixtureProvider("a",allKinds)
        val b=FixtureProvider("b",setOf(BookKind.TEXT))
        val sources=listOf(a,b)
        val sessions=ProviderSearchSessions()
        val queue=queue()
        val first=sessions.forProvider("a")
        val second=sessions.forProvider("b")
        compose.setContent {
            MaterialTheme {
                var selected by rememberSaveable { mutableStateOf("a") }
                val queries=rememberSaveableStateHolder()
                val scope=rememberCoroutineScope()
                val provider=sources.single { it.id==selected }
                key(provider.id) {
                    queries.SaveableStateProvider(provider.id) {
                        var query by rememberSaveable { mutableStateOf("fixture-"+provider.id) }
                        val state=sessions.forProvider(provider.id)
                        ProviderSearchScreen(provider,app.coverLoader,queue,AppSettings(),state,scope,state.scroll,
                            query,{query=it},emptyList(),Modifier.fillMaxSize().testTag("qa-search"),
                            sources,{selected=it}) {}
                    }
                }
            }
        }
        // Filter is usable before the first search.
        choose(SearchCategory.AUDIO)
        compose.runOnIdle {
            assertEquals(SearchCategory.AUDIO,first.category)
            assertEquals(0,a.searches.get())
        }
        header("search-submit").performClick()
        awaitResults(first,2)
        compose.onNodeWithTag("qa-search").performScrollToKey("search-header")
        compose.onNodeWithText(app.getString(R.string.search_category_no_matches)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("qa-search").performScrollToKey("search-more")
        compose.onNodeWithTag("search-next-page").assertIsEnabled().performClick()
        awaitResults(first,6)
        showBook("audio","QA a audio")
        compose.runOnIdle {
            assertEquals(2,a.searches.get())
            assertEquals(1,first.results.count(SearchCategory.AUDIO))
            assertEquals(2,first.results.count(SearchCategory.TEXT_ALL))
            assertNull(first.results.cursor)
        }
        choose(SearchCategory.TEXT_ALL)
        showBook("text","QA a text")
        showBook("serial","QA a serial")
        compose.runOnIdle { assertEquals(2,a.searches.get()) }
        choose(SearchCategory.SERIES)
        showBook("series","QA a series")
        compose.onNodeWithTag("search-series-series").performScrollTo().performClick()
        compose.waitUntil(10000) { compose.onAllNodesWithText("QA a member").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("search-series-close").performClick()
        compose.runOnIdle {
            assertEquals(1,a.seriesRequests.get())
            assertEquals(SearchCategory.SERIES,first.category)
            assertEquals(2,a.searches.get())
        }
        switch("b")
        header("search-category").performClick()
        compose.onNodeWithTag("search-category-AUDIO").assertDoesNotExist()
        compose.onNodeWithTag("search-category-SERIES").assertDoesNotExist()
        compose.onNodeWithTag("search-category-TEXT").performClick()
        header("search-submit").performClick()
        awaitResults(second,1)
        showBook("text","QA b text")
        switch("a")
        compose.runOnIdle {
            assertEquals(SearchCategory.SERIES,first.category)
            assertEquals(SearchCategory.TEXT,second.category)
            assertEquals("fixture-a",first.results.activeQuery)
            assertEquals("fixture-b",second.results.activeQuery)
            assertEquals(2,a.searches.get())
            assertEquals(1,b.searches.get())
        }
        showBook("series","QA a series")
        header("search-query").performTextReplacement("fixture-new")
        header("search-submit").performClick()
        awaitResults(first,2)
        compose.runOnIdle {
            assertEquals("fixture-new",first.results.activeQuery)
            assertEquals("next",first.results.cursor)
            assertEquals(SearchCategory.SERIES,first.category)
            assertEquals(3,a.searches.get())
        }
    }

    @Test fun shortNarrowViewportKeepsFilterReachable() {
        val provider=FixtureProvider("a",allKinds)
        val state=ProviderSearchState()
        val queue=queue()
        compose.setContent {
            MaterialTheme {
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,1.5f)) {
                    Box(Modifier.width(320.dp).height(280.dp)) {
                        val scope=rememberCoroutineScope()
                        ProviderSearchScreen(provider,app.coverLoader,queue,AppSettings(),state,scope,state.scroll,
                            "fixture",{},emptyList(),Modifier.fillMaxSize().testTag("qa-search")) {}
                    }
                }
            }
        }
        // Tap the label side of the full-width row, not just its arrow.
        header("search-category").assertIsDisplayed().performTouchInput {
            click(Offset(width*0.2f,height*0.5f))
        }
        compose.onNodeWithTag("search-category-AUDIO").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(SearchCategory.AUDIO,state.category)
            assertEquals(0,provider.searches.get())
        }
        header("search-category").assertIsDisplayed()
    }
}
