package ru.nyxor.bookfetch

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference
import ru.nyxor.bookfetch.provider.*

@RunWith(AndroidJUnit4::class)
class EbookExportDialogTest {
    @get:Rule val compose=createComposeRule()
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val selected=AtomicReference<EbookFormat?>(null)
    private fun show(offers: List<EbookFormat>) {
        val provider=object: BookProvider {
            override val id="fixture"
            override val supportsEbookFormats=true
            override suspend fun search(query: String,cursor: String?)=SearchPage(emptyList())
            override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
            override suspend fun ebookFormats(bookId: String)=offers
        }
        compose.setContent {
            MaterialTheme {
                EbookExportDialog(provider,BookReference(provider.id,"book","Fixture",kind=BookKind.TEXT),
                    onClose={},onConfirm={selected.set(it)})
            }
        }
    }
    private fun awaitConfirm() {
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag("ebook-format-confirm").fetchSemanticsNodes()
                .any { !it.config.contains(SemanticsProperties.Disabled) }
        }
    }

    @Test fun preferredEpubCanBeChangedToAnotherOfferedFormat() {
        show(listOf(EbookFormat.FB2_ZIP,EbookFormat.EPUB))
        awaitConfirm()
        compose.onNodeWithTag("ebook-format-epub").assertIsSelected()
        compose.onNodeWithTag("ebook-format-fb2").assertDoesNotExist()
        compose.onNodeWithTag("ebook-format-fb2.zip").performClick().assertIsSelected()
        compose.onNodeWithTag("ebook-format-confirm").performClick()
        assertEquals(EbookFormat.FB2_ZIP,selected.get())
    }

    @Test fun singleFb2OfferNeedsNoRadioChoice() {
        show(listOf(EbookFormat.FB2))
        awaitConfirm()
        compose.onNodeWithTag("ebook-format-fb2").assertDoesNotExist()
        compose.onNodeWithTag("ebook-format-confirm").performClick()
        assertEquals(EbookFormat.FB2,selected.get())
    }

    @Test fun emptyOffersDisableDownload() {
        show(emptyList())
        val message=context.getString(R.string.ebook_formats_unavailable)
        compose.waitUntil(10000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("ebook-format-confirm").assertIsNotEnabled()
        assertNull(selected.get())
    }
}
