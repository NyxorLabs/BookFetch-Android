package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.ProviderRegistry

@RunWith(AndroidJUnit4::class)
class DownloadCardTest {
    @get:Rule val compose=createComposeRule()
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
    private val actions=mutableListOf<String>()

    private fun show(job: DownloadJobEntity,available: Boolean=true,busy: Boolean=false,font: Float=1f,
        presence: SavedOutputPresence?=null) {
        compose.setContent {
            MaterialTheme {
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,font)) {
                    Box(Modifier.width(320.dp)) {
                        DownloadQueueCard(job,app.coverLoader,ProviderRegistry(),"en",available,busy,null,null,
                            onPause={actions.add("pause")},onResume={actions.add("resume")},
                            onCancel={actions.add("cancel")},onRetry={actions.add("retry")},
                            onRemove={actions.add("remove-request")},presence=presence)
                    }
                }
            }
        }
    }

    private fun job(state: String,kind: String=BookKind.TEXT)=DownloadJobEntity(
        "fixture","fixture-source","fixture-book","Fixture book",state=state,createdAt=1,
        bookKind=kind,exportAuthorized=true,ebookFormat=if(kind==BookKind.TEXT) "fb2" else null)

    @Test fun activeCardShowsMeasuredChapterAndOverallAndKeepsActions() {
        show(job(QueueStates.RUNNING,BookKind.AUDIO).copy(stage="download",chaptersDone=1,
            chaptersTotal=4,currentChapter=2,chapterBytes=50,chapterTotalBytes=100,bytesDownloaded=150))
        compose.onNodeWithTag("download-card-progress-overall").assertIsDisplayed()
        compose.onNodeWithTag("download-card-progress-chapter").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.download_notification_overall,37)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.audio_transcode_chapter_percent,50)).assertIsDisplayed()
        compose.onNodeWithTag("pause-job-fixture").performClick()
        compose.onNodeWithTag("cancel-job-fixture").performClick()
        compose.onNodeWithTag("download-more-fixture").assertDoesNotExist()
        assertEquals(listOf("pause","cancel"),actions)
    }

    @Test fun completedCardKeepsOpenShareAndRemovalInMenu() {
        show(job(QueueStates.COMPLETED).copy(bytesDownloaded=1000,outputUri="content://fixture/book"))
        compose.onNodeWithText(app.getString(R.string.saved_open)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.saved_share)).assertIsDisplayed()
        compose.onNodeWithTag("delete-job-fixture").assertDoesNotExist()
        compose.onNodeWithTag("download-more-fixture").performClick()
        compose.onNodeWithTag("delete-job-fixture").assertIsDisplayed().performClick()
        assertEquals(listOf("remove-request"),actions)
    }

    @Test fun unavailableSourceKeepsErrorAndAllowsOnlyRemoval() {
        show(job(QueueStates.FAILED).copy(stage="download",errorCode="network"),available=false)
        compose.onNodeWithText(app.getString(R.string.queue_source_missing)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.search_network)).assertIsDisplayed()
        compose.onNodeWithTag("retry-job-fixture").assertDoesNotExist()
        compose.onNodeWithTag("resume-job-fixture").assertDoesNotExist()
        compose.onNodeWithTag("download-more-fixture").performClick()
        compose.onNodeWithTag("delete-job-fixture").performClick()
        assertEquals(listOf("remove-request"),actions)
    }

    @Test fun missingCompletedOutputOffersExplicitRedownload() {
        show(job(QueueStates.COMPLETED).copy(bytesDownloaded=1000,outputUri="content://fixture/book"),
            presence=SavedOutputPresence.MISSING)
        compose.onNodeWithText(app.getString(R.string.queue_output_missing)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.saved_open)).assertDoesNotExist()
        compose.onNodeWithTag("retry-job-fixture").performClick()
        assertEquals(listOf("retry"),actions)
    }

    @Test fun unknownCompletedOutputDoesNotOfferRedownload() {
        show(job(QueueStates.COMPLETED).copy(bytesDownloaded=1000,outputUri="content://fixture/book"),
            presence=SavedOutputPresence.UNKNOWN)
        compose.onNodeWithText(app.getString(R.string.queue_output_unknown)).assertIsDisplayed()
        compose.onNodeWithTag("retry-job-fixture").assertDoesNotExist()
        assertTrue(actions.isEmpty())
    }

    @Test fun savingCardDoesNotPretendToHaveKnownProgressOrCancelableWork() {
        show(job(QueueStates.RUNNING).copy(stage="save",bytesDownloaded=1000,totalBytes=1000),font=1.5f)
        compose.onNodeWithTag("download-card-progress-overall").assertDoesNotExist()
        compose.onNodeWithTag("download-card-progress-chapter").assertDoesNotExist()
        compose.onNodeWithTag("cancel-job-fixture").assertDoesNotExist()
        compose.onNodeWithTag("pause-job-fixture").assertDoesNotExist()
        assertTrue(actions.isEmpty())
    }
}
