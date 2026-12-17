package ru.nyxor.bookfetch

import android.app.Notification
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.nyxor.bookfetch.provider.BookKind
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DownloadFailureTest {
    @get:Rule val compose=createComposeRule()
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val app get()=context.applicationContext as BookFetchApplication

    private fun fixture(id: String,state: String=QueueStates.QUEUED)=DownloadJobEntity(
        id,"fixture",id,"QA "+id,createdAt=1,state=state,exportAuthorized=true,
        bookKind=BookKind.TEXT,ebookFormat="fb2")

    @Test fun persistedFailureDoesNotAbortQueueWhenNotificationThrows()=runBlocking {
        withTimeout(10000) {
            val db=Room.inMemoryDatabaseBuilder(context,BookFetchDatabase::class.java).build()
            try {
                val dao=db.downloads()
                val old=fixture("old",QueueStates.FAILED).copy(errorCode="network")
                val failed=fixture("new-failure")
                val good=fixture("good")
                for(row in listOf(old,failed,good)) dao.upsert(row)
                val announced=mutableListOf<DownloadJobEntity>()
                val cleared=mutableListOf<String>()
                val queue=DownloadQueue(dao,mapOf("fixture" to DownloadHandler { job,progress ->
                    if(job.id==failed.id) {
                        progress(EpubProgress("save"))
                        throw EpubFailure("folder")
                    }
                    SavedEpub("content://fixture/good",10)
                }),deleteOutput={_,_->error("Unexpected output delete")},clearPartial={},
                    readPartial={0L to null},onFailure={row ->
                        announced.add(row)
                        throw SecurityException("synthetic notification denied")
                    },onFailureCleared={cleared.add(it)})
                queue.runUntilIdle()
                assertEquals(1,announced.size)
                assertEquals(failed.id,announced.single().id)
                assertEquals(QueueStates.FAILED,announced.single().state)
                assertEquals("save",announced.single().stage)
                assertEquals("folder",announced.single().errorCode)
                assertEquals(announced.single(),dao.find(failed.id))
                assertEquals(old,dao.find(old.id))
                assertEquals(QueueStates.COMPLETED,dao.find(good.id)?.state)
                queue.runUntilIdle()
                assertEquals(1,announced.size)
                queue.retry(failed.id,true)
                assertEquals(QueueStates.QUEUED,dao.find(failed.id)?.state)
                assertTrue(failed.id in cleared)
                queue.runUntilIdle()
                assertEquals(2,announced.size)
                queue.remove(failed.id,false)
                assertNull(dao.find(failed.id))
                assertEquals(2,cleared.count { it==failed.id })
            } finally { db.close() }
        }
    }

    @Test fun failureNotificationHasSeparateIdentityAndExplicitDestination() {
        val first=fixture("one",QueueStates.FAILED).copy(stage="save",errorCode="folder")
        val second=first.copy(id="two")
        val n=context.downloadFailureNotification(first)
        val other=context.downloadFailureNotification(second)
        assertEquals(Notification.CATEGORY_ERROR,n.category)
        assertEquals(DOWNLOAD_FAILURE_CHANNEL_ID,n.channelId)
        assertNotEquals(DOWNLOAD_CHANNEL_ID,n.channelId)
        assertNotEquals(DOWNLOAD_NOTIFICATION_ID,DOWNLOAD_FAILURE_NOTIFICATION_ID)
        assertEquals(Notification.VISIBILITY_PRIVATE,n.visibility)
        assertEquals(0,n.flags and Notification.FLAG_ONGOING_EVENT)
        assertTrue((n.flags and Notification.FLAG_AUTO_CANCEL)!=0)
        assertNotEquals(n.contentIntent,other.contentIntent)
        assertNotEquals(context.downloadNotification(emptyList(),0).contentIntent,n.contentIntent)
        assertEquals(context.getString(R.string.queue_failed),
            n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertTrue(n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
            .contains(context.getString(R.string.epub_folder)))
        val intent=context.downloadFailureIntent(first.id)
        assertEquals(MainActivity::class.java.name,intent.component?.className)
        assertTrue(intent.getBooleanExtra(DownloadForegroundService.EXTRA_OPEN_DOWNLOADS,false))
        assertEquals(first.id,intent.getStringExtra(DownloadForegroundService.EXTRA_DOWNLOAD_JOB_ID))
    }

    @Test fun failureRouteOpensExactRecordFromAnotherTab() {
        val rows=(1..30).map { fixture("failure-"+it,QueueStates.FAILED).copy(
            errorCode="folder",stage="save",createdAt=it.toLong()) }.reversed()
        val dao=object: DownloadDao {
            override fun observeAll(): Flow<List<DownloadJobEntity>> = flowOf(rows)
            override fun observeCount()=flowOf(rows.size)
            override suspend fun find(id: String)=rows.firstOrNull { it.id==id }
            override suspend fun findBook(providerId: String,bookId: String)=rows.firstOrNull { it.id==bookId }
            override suspend fun nextQueued(): DownloadJobEntity?=null
            override suspend fun recoverInterrupted()=Unit
            override suspend fun upsert(job: DownloadJobEntity) { error("Unexpected write") }
            override suspend fun delete(job: DownloadJobEntity) { error("Unexpected delete") }
        }
        val queue=DownloadQueue(dao,emptyMap(),deleteOutput={_,_->},clearPartial={},readPartial={0L to null})
        var target by mutableStateOf<String?>(null)
        var consumed=0
        compose.setContent {
            MaterialTheme {
                BookFetchApp(app,AppSettings(),false,{},queue,{},targetDownloadId=target,
                    onTargetOpened={target=null;consumed++})
            }
        }
        compose.onNodeWithTag("nav-SETTINGS").performClick()
        compose.runOnIdle { target="failure-5" }
        compose.waitUntil(10000) { compose.onAllNodesWithTag("download-card-failure-5").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("download-card-failure-5").assertIsDisplayed()
        compose.onNodeWithText("QA failure-5").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1,consumed) }
        compose.runOnIdle { target="failure-20" }
        compose.waitUntil(10000) { compose.onAllNodesWithTag("download-card-failure-20").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("QA failure-20").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2,consumed) }
    }

    @Test fun localLibraryExposesPartialOutputAndOpensItsRecord() {
        val resolver=context.contentResolver
        fun create(): Uri {
            val uri=requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME,"BookFetch-ui082-"+UUID.randomUUID()+".mp3")
                    put(MediaStore.MediaColumns.MIME_TYPE,"audio/mpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH,"Download/BookFetch-QA")
                }))
            try {
                requireNotNull(resolver.openOutputStream(uri)).use { it.write(byteArrayOf(1)) }
                return uri
            } catch(e: Exception) { resolver.delete(uri,null,null);throw e }
        }
        val first=create()
        var second: Uri?=null
        try {
            val other=create()
            second=other
            val row=fixture("partial",QueueStates.COMPLETED).copy(bookKind=BookKind.AUDIO,
                ebookFormat=null,bytesDownloaded=2,outputUri=AudioOutput.encode(listOf(
                    AudioOutputFile(first.toString(),1),AudioOutputFile(other.toString(),1))))
            assertEquals(1,resolver.delete(other,null,null))
            var opened: String?=null
            compose.setContent {
                MaterialTheme {
                    SavedBooksScreen(listOf(row),app.coverLoader,rememberLazyListState(),
                        Modifier.fillMaxSize().testTag("ui082-local"),onDownloads={error("Expected exact row")},
                        onOpenDownload={opened=it})
                }
            }
            compose.onNodeWithTag("ui082-local").performScrollToKey("saved-partial")
            compose.waitUntil(10000) { compose.onAllNodesWithTag("saved-missing-partial").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("saved-missing-partial").assertTextEquals(context.getString(R.string.queue_output_partial))
            compose.onNodeWithTag("saved-view-download-partial").performScrollTo().assertIsEnabled().performClick()
            compose.runOnIdle { assertEquals(row.id,opened) }
            assertNotNull(resolver.query(first,arrayOf(MediaStore.MediaColumns._ID),null,null,null)?.use {
                if(it.moveToFirst()) it.getLong(0) else null
            })
        } finally {
            resolver.delete(first,null,null)
            second?.let { resolver.delete(it,null,null) }
        }
    }
}
