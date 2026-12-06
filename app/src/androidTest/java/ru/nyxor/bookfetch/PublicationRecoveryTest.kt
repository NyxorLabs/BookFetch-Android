package ru.nyxor.bookfetch

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PublicationRecoveryTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun job(kind: String = "TextBook",stage: String = "save") =
        DownloadJobEntity(UUID.randomUUID().toString(),"yandex","$kind:fixture","Fixture",
            state=QueueStates.RUNNING,createdAt=1,stage=stage,exportAuthorized=true)
    private fun queue(dao: DownloadDao,journal: PublicationJournal,handler: DownloadHandler =
        DownloadHandler { _,_ -> error("Recovery must not download") }) =
        DownloadQueue(dao,mapOf("yandex" to handler),deleteOutput={_,_->error("Unexpected deletion")},
            clearPartial={},readPartial={0L to null},publicationJournal=journal)

    @Test fun receiptRecoversRoomAfterRestartAndBlocksAmbiguousSave() = runBlocking {
        withTimeout(15000) {
            val root=File(context.cacheDir,"publication-qa-"+UUID.randomUUID())
            val db=Room.inMemoryDatabaseBuilder(context,BookFetchDatabase::class.java).build()
            try {
                val dao=db.downloads()
                val epub=job()
                val audio=job("AudioBook")
                val uncertain=job("TextSerial")
                val network=job(stage="download")
                val corrupt=job()
                val existing=job().copy(state=QueueStates.COMPLETED,stage=null,
                    outputUri="content://media/external/downloads/99",bytesDownloaded=13)
                val journal=PublicationJournal(root)
                for(row in listOf(epub,audio,uncertain,network,corrupt,existing)) dao.upsert(row)
                val epubResult=SavedEpub("content://media/external/downloads/100",17)
                val group=AudioOutput.encode(listOf(AudioOutputFile("content://media/external/downloads/101",23)))
                val audioResult=SavedEpub(group,23,"audio_merge_skipped|")
                journal.record(epub.id,epubResult)
                journal.record(audio.id,audioResult)
                journal.record(existing.id,SavedEpub("content://media/external/downloads/999",23))
                File(root,corrupt.id+".json").writeText("broken receipt")
                // Reopen the private journal, simulating death before Room commit.
                val reopened=PublicationJournal(root)
                val queue=queue(dao,reopened)
                queue.runUntilIdle()
                assertEquals(QueueStates.COMPLETED,dao.find(epub.id)?.state)
                assertEquals(epubResult.uri,dao.find(epub.id)?.outputUri)
                assertEquals(epubResult.bytes,dao.find(epub.id)?.bytesDownloaded)
                assertEquals(audioResult.uri,dao.find(audio.id)?.outputUri)
                assertEquals(audioResult.warning,dao.find(audio.id)?.errorCode)
                assertEquals(existing.outputUri,dao.find(existing.id)?.outputUri)
                for(row in listOf(uncertain,corrupt)) {
                    val failed=requireNotNull(dao.find(row.id))
                    assertEquals("publication_uncertain",failed.errorCode)
                    assertFalse(QueueStates.canRetry(failed))
                    assertFalse(QueueStates.canResume(failed))
                    queue.retry(row.id,true)
                    queue.resume(row.id)
                    assertEquals(failed,dao.find(row.id))
                }
                assertEquals(QueueStates.INTERRUPTED,dao.find(network.id)?.state)
                assertEquals(PublicationJournal.State.None,reopened.read(epub.id))
                assertEquals(PublicationJournal.State.None,reopened.read(audio.id))
                assertEquals(PublicationJournal.State.None,reopened.read(existing.id))
                queue.remove(corrupt.id)
                assertNull(dao.find(corrupt.id))
                assertEquals(PublicationJournal.State.None,reopened.read(corrupt.id))
            } finally { db.close(); root.deleteRecursively() }
        }
        Unit
    }

    @Test fun hostCancellationAfterPublicationCommitsExactReceipt() = runBlocking {
        withTimeout(15000) {
            val root=File(context.cacheDir,"publication-qa-"+UUID.randomUUID())
            val db=Room.inMemoryDatabaseBuilder(context,BookFetchDatabase::class.java).build()
            try {
                val dao=db.downloads()
                val row=job().copy(state=QueueStates.QUEUED,stage=null)
                dao.upsert(row)
                val journal=PublicationJournal(root)
                val recorded=CompletableDeferred<Unit>()
                val output=SavedEpub("content://media/external/downloads/105",42)
                val queue=queue(dao,journal,DownloadHandler { job,progress ->
                    progress(EpubProgress("save",42))
                    journal.record(job.id,output)
                    recorded.complete(Unit)
                    awaitCancellation()
                })
                val worker=launch { queue.runUntilIdle() }
                recorded.await()
                worker.cancelAndJoin()
                assertEquals(QueueStates.COMPLETED,dao.find(row.id)?.state)
                assertEquals(output.uri,dao.find(row.id)?.outputUri)
                assertEquals(PublicationJournal.State.None,journal.read(row.id))
            } finally { db.close(); root.deleteRecursively() }
        }
        Unit
    }
}
