package ru.nyxor.bookfetch

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ActionConfirmationTest {
    @get:Rule val compose=createComposeRule()

    @Test fun cancelDialogDismissesWithoutChangingJobAndConfirmDiscardsOnlySelectedProgress() {
        val selected=DownloadJobEntity("qa-paused","yandex","TextBook:qa-paused","QA paused",
            state=QueueStates.PAUSED,bytesDownloaded=321,createdAt=1)
        val other=DownloadJobEntity("qa-other","yandex","TextBook:qa-other","QA other",
            state=QueueStates.COMPLETED,bytesDownloaded=100,createdAt=2)
        val rows=MutableStateFlow(listOf(selected,other))
        val cleared=MutableStateFlow<List<String>>(emptyList())
        val dao=object: DownloadDao {
            override fun observeAll(): Flow<List<DownloadJobEntity>> = rows
            override fun observeCount()=rows.map { it.size }
            override suspend fun find(id: String)=rows.value.firstOrNull { it.id==id }
            override suspend fun findBook(providerId: String,bookId: String)=
                rows.value.firstOrNull { it.providerId==providerId && it.bookId==bookId }
            override suspend fun nextQueued(): DownloadJobEntity?=null
            override suspend fun recoverInterrupted()=Unit
            override suspend fun upsert(job: DownloadJobEntity) {
                rows.update { old -> old.map { if(it.id==job.id) job else it } }
            }
            override suspend fun delete(job: DownloadJobEntity) {
                rows.update { it.filterNot { row -> row.id==job.id } }
            }
        }
        val queue=DownloadQueue(dao,emptyMap(),deleteOutput={_,_->error("Unexpected file delete")},
            clearPartial={id->cleared.update { it+id }},readPartial={321L to 500L})
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
        compose.setContent {
            MaterialTheme { BookFetchApp(app,AppSettings(),false,{},queue,{}) }
        }
        compose.onNodeWithTag("nav-DOWNLOADS").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag("route-DOWNLOADS").fetchSemanticsNodes()
                .any { it.config.contains(SemanticsActions.ScrollToIndex) }
        }
        compose.onNodeWithTag("route-DOWNLOADS").performScrollToKey("job-qa-paused")
        val cancel=compose.onNodeWithTag("cancel-job-qa-paused")
        cancel.assertIsDisplayed().performClick()
        compose.onNodeWithTag("destructive-dismiss").performClick()
        assertEquals(selected,rows.value.first())
        assertTrue(cleared.value.isEmpty())
        cancel.performClick()
        compose.onNodeWithTag("destructive-confirm").performClick()
        compose.waitUntil(10000) { rows.value.first().state==QueueStates.CANCELED }
        assertEquals(0L,rows.value.first().bytesDownloaded)
        assertEquals(other,rows.value.last())
        assertEquals(listOf(selected.id),cleared.value)
    }

    @Test fun disabledConfirmationCannotCommitAndDismissIsNonDestructive() {
        val calls=AtomicInteger()
        val dismissed=AtomicInteger()
        compose.setContent {
            MaterialTheme {
                var visible by remember { mutableStateOf(true) }
                if(visible) DestructiveConfirmation("QA title","QA message","QA confirm",
                    enabled=false,onDismiss={dismissed.incrementAndGet();visible=false},
                    onConfirm={calls.incrementAndGet()})
            }
        }
        compose.onNodeWithTag("destructive-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("destructive-dismiss").performClick()
        assertEquals(0,calls.get())
        assertEquals(1,dismissed.get())
    }
}
