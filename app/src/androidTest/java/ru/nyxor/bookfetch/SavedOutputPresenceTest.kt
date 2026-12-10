package ru.nyxor.bookfetch

import android.content.ComponentName
import android.content.ContentValues
import android.content.pm.ActivityInfo
import android.os.Build
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import ru.nyxor.bookfetch.provider.BookKind
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SavedOutputPresenceTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun metadataPresenceIgnoresRecordedSizeAndDetectsMissingGroupMembers()=runBlocking {
        org.junit.Assume.assumeTrue(Build.VERSION.SDK_INT>=29)
        val resolver=context.contentResolver
        fun create(): android.net.Uri {
            val uri=requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME,"BookFetch-presence-"+UUID.randomUUID()+".mp3")
                    put(MediaStore.MediaColumns.MIME_TYPE,"audio/mpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH,"Download/BookFetch-QA")
                }))
            try {
                requireNotNull(resolver.openOutputStream(uri)).use { it.write(byteArrayOf(1)) }
                return uri
            } catch(e: Exception) { resolver.delete(uri,null,null);throw e }
        }
        val first=create()
        var second: android.net.Uri?=null
        try {
            val other=create()
            second=other
            val row=DownloadJobEntity("presence","fixture","book","Fixture",createdAt=1,
                state=QueueStates.COMPLETED,bookKind=BookKind.AUDIO,outputUri=first.toString(),bytesDownloaded=999)
            assertEquals(SavedOutputPresence.PRESENT,SavedBookAccess.presence(context,row))
            val group=row.copy(bytesDownloaded=1998,outputUri=AudioOutput.encode(listOf(
                AudioOutputFile(first.toString(),999),AudioOutputFile(other.toString(),999))))
            assertEquals(SavedOutputPresence.PRESENT,SavedBookAccess.presence(context,group))
            assertEquals(1,resolver.delete(other,null,null))
            assertEquals(SavedOutputPresence.PARTIAL,SavedBookAccess.presence(context,group))
            assertEquals(SavedOutputPresence.MISSING,SavedBookAccess.presence(context,row.copy(outputUri=other.toString())))
            assertEquals(SavedOutputPresence.UNKNOWN,SavedBookAccess.presence(context,row.copy(outputUri="https://invalid.invalid/book")))
        } finally {
            resolver.delete(first,null,null)
            second?.let { resolver.delete(it,null,null) }
        }
    }

    @Test fun completedRetryRechecksPresenceAndNeverDeletesPublishedOutput()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,BookFetchDatabase::class.java).build()
        try {
            val row=DownloadJobEntity("retry-fixture","fixture","book","Fixture",createdAt=1,
                state=QueueStates.COMPLETED,bookKind=BookKind.TEXT,ebookFormat="fb2",
                exportAuthorized=true,outputUri="content://media/external/downloads/42",bytesDownloaded=999)
            val dao=db.downloads()
            dao.upsert(row)
            val queue=DownloadQueue(dao,mapOf("fixture" to DownloadHandler { _,_-> error("Unexpected download") }),
                deleteOutput={_,_->error("Unexpected published file delete")},clearPartial={},
                readPartial={0L to null})
            for(presence in listOf(SavedOutputPresence.PRESENT,SavedOutputPresence.UNKNOWN)) {
                assertFalse(queue.retryMissing(row.id,row.outputUri,true){presence})
                assertEquals(row,dao.find(row.id))
            }
            assertFalse(queue.retryMissing(row.id,"different",true){SavedOutputPresence.MISSING})
            assertTrue(queue.retryMissing(row.id,row.outputUri,true){SavedOutputPresence.PARTIAL})
            val retried=requireNotNull(dao.find(row.id))
            assertEquals(QueueStates.QUEUED,retried.state)
            assertNull(retried.outputUri)
            assertEquals("fb2",retried.ebookFormat)
            assertTrue(retried.exportAuthorized)
        } finally { db.close() }
    }

    @Test fun mainActivityHandlesSizeConfigurationChanges() {
        @Suppress("DEPRECATION")
        val info=context.packageManager.getActivityInfo(ComponentName(context,MainActivity::class.java),0)
        val required=ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_SCREEN_SIZE or
            ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or ActivityInfo.CONFIG_SCREEN_LAYOUT
        assertEquals(required,info.configChanges and required)
        assertEquals(0,info.configChanges and (ActivityInfo.CONFIG_LOCALE or ActivityInfo.CONFIG_UI_MODE))
    }
}
