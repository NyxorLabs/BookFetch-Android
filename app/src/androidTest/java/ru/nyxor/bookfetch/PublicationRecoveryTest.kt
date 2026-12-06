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

    @Test fun transientRoomFailureDoesNotPoisonInitialization() = runBlocking {
        withTimeout(15000) {
            val root=File(context.cacheDir,"publication-qa-"+UUID.randomUUID())
            val db=Room.inMemoryDatabaseBuilder(context,BookFetchDatabase::class.java).build()
            try {
                val real=db.downloads()
                val row=job()
                val next=job().copy(state=QueueStates.QUEUED,stage=null)
                real.upsert(row)
                real.upsert(next)
                val journal=PublicationJournal(root)
                val output=SavedEpub("content://media/external/downloads/210",42)
                journal.record(row.id,output)
                val failures=java.util.concurrent.atomic.AtomicInteger()
                val dao=object: DownloadDao by real {
                    override suspend fun upsert(job: DownloadJobEntity) {
                        if(job.id==row.id && job.state==QueueStates.COMPLETED &&
                            failures.getAndIncrement()==0) {
                            assertEquals(PublicationJournal.State.Published(output),journal.read(row.id))
                            throw android.database.sqlite.SQLiteException("injected first commit failure")
                        }
                        real.upsert(job)
                    }
                }
                var transfers=0
                val q=queue(dao,journal,DownloadHandler { job,progress ->
                    assertEquals(next.id,job.id)
                    transfers++
                    progress(EpubProgress("save",9))
                    SavedEpub("content://media/external/downloads/211",9).also { journal.record(job.id,it) }
                })
                q.runUntilIdle()
                assertEquals(2,failures.get())
                assertEquals(1,transfers)
                assertFalse(q.engineError.value)
                assertEquals(output.uri,real.find(row.id)?.outputUri)
                assertEquals(QueueStates.COMPLETED,real.find(next.id)?.state)
                assertEquals(PublicationJournal.State.None,journal.read(row.id))
            } finally { db.close(); root.deleteRecursively() }
        }
        Unit
    }

    @Test fun recoveryCannotResurrectConcurrentRemoval() = runBlocking {
        withTimeout(20000) {
            val root=File(context.cacheDir,"publication-race-"+UUID.randomUUID())
            val db=Room.inMemoryDatabaseBuilder(context,BookFetchDatabase::class.java).build()
            val releaseRemove=CompletableDeferred<Unit>()
            val releaseSnapshot=CompletableDeferred<Unit>()
            try {
                val real=db.downloads()
                val victim=job("AudioBook").copy(state=QueueStates.PAUSED,stage=null)
                val transfer=job().copy(state=QueueStates.QUEUED,stage=null)
                real.upsert(victim)
                real.upsert(transfer)
                val journal=PublicationJournal(root)
                val output=SavedEpub("content://media/external/downloads/301",42)
                val removalStarted=CompletableDeferred<Unit>()
                val snapshotTaken=CompletableDeferred<Unit>()
                val deleteCommitted=CompletableDeferred<Unit>()
                val failCommits=java.util.concurrent.atomic.AtomicInteger(2)
                val gateRecovery=java.util.concurrent.atomic.AtomicBoolean(false)
                val recoveryReads=java.util.concurrent.atomic.AtomicInteger()
                val dao=object: DownloadDao by real {
                    override fun observeAll(): kotlinx.coroutines.flow.Flow<List<DownloadJobEntity>> {
                        if(gateRecovery.get() && recoveryReads.incrementAndGet()==2) {
                            return kotlinx.coroutines.flow.flow {
                                val snapshot=real.observeAll().first()
                                check(snapshot.any { it.id==victim.id })
                                snapshotTaken.complete(Unit)
                                releaseSnapshot.await()
                                emit(snapshot)
                            }
                        }
                        return real.observeAll()
                    }
                    override suspend fun upsert(job: DownloadJobEntity) {
                        if(job.id==transfer.id && job.state==QueueStates.COMPLETED &&
                            failCommits.getAndDecrement()>0)
                            throw android.database.sqlite.SQLiteException("injected commit failure")
                        real.upsert(job)
                    }
                    override suspend fun delete(job: DownloadJobEntity) {
                        real.delete(job)
                        if(job.id==victim.id) deleteCommitted.complete(Unit)
                    }
                }
                var transfers=0
                val q=DownloadQueue(dao,mapOf("yandex" to DownloadHandler { job,progress ->
                    assertEquals(transfer.id,job.id)
                    transfers++
                    progress(EpubProgress("save",42))
                    journal.record(job.id,output)
                    output
                }),deleteOutput={_,_->error("Unexpected file deletion")},
                    clearPartial={id ->
                        if(id==victim.id) {
                            removalStarted.complete(Unit)
                            releaseRemove.await()
                        }
                    },readPartial={0L to null},publicationJournal=journal)
                q.rememberCovers(emptyList())
                val removing=async { q.remove(victim.id) }
                removalStarted.await()
                q.runUntilIdle()
                assertTrue(q.engineError.value)
                assertEquals(PublicationJournal.State.Published(output),journal.read(transfer.id))
                gateRecovery.set(true)
                val recovering=async { q.runUntilIdle() }
                snapshotTaken.await()
                releaseRemove.complete(Unit)
                // RC.7 could commit deletion while recovery held a stale snapshot.
                val premature=try {
                    withTimeoutOrNull(500) { deleteCommitted.await(); true } ?: false
                } finally { releaseSnapshot.complete(Unit) }
                recovering.await()
                removing.await()
                assertFalse("Removal committed during recovery snapshot",premature)
                assertNull(real.find(victim.id))
                assertEquals(QueueStates.COMPLETED,real.find(transfer.id)?.state)
                assertEquals(output.uri,real.find(transfer.id)?.outputUri)
                assertEquals(1,transfers)
                assertEquals(PublicationJournal.State.None,journal.read(transfer.id))
                q.runUntilIdle()
                assertNull(real.find(victim.id))
            } finally {
                releaseRemove.complete(Unit)
                releaseSnapshot.complete(Unit)
                db.close()
                root.deleteRecursively()
            }
        }
        Unit
    }

    @Test fun failedRollbackPreventsDuplicatePublication() = runBlocking {
        withTimeout(15000) {
            val root=File(context.cacheDir,"publication-qa-"+UUID.randomUUID()).apply { check(mkdir()) }
            val db=Room.inMemoryDatabaseBuilder(context,BookFetchDatabase::class.java).build()
            try {
                val dao=db.downloads()
                val uncertain=job().copy(state=QueueStates.QUEUED,stage=null)
                val retryable=job("AudioBook").copy(state=QueueStates.QUEUED,stage=null)
                dao.upsert(uncertain)
                dao.upsert(retryable)
                val journal=PublicationJournal(File(root,"receipts"))
                val leftover=File(root,"leftover.epub")
                val removable=File(root,"removable")
                val unrelated=File(root,"unrelated").apply { writeText("keep") }
                var attempted=0
                val q=queue(dao,journal,DownloadHandler { job,progress ->
                    progress(EpubProgress("save",3))
                    if(job.id==uncertain.id) {
                        attempted++
                        leftover.writeText("one")
                        removable.writeText("two")
                        try { throw EpubFailure("folder") }
                        finally {
                            rollbackPublication(listOf(removable,leftover)) {
                                if(it==leftover) false else it.delete()
                            }
                        }
                    } else {
                        val temp=File(root,"rolled-back").apply { writeText("temp") }
                        try { throw EpubFailure("folder") }
                        finally { rollbackPublication(listOf(temp)) { it.delete() } }
                    }
                })
                q.runUntilIdle()
                val row=requireNotNull(dao.find(uncertain.id))
                assertEquals("publication_uncertain",row.errorCode)
                assertFalse(QueueStates.canRetry(row))
                assertFalse(QueueStates.canResume(row))
                assertTrue(leftover.isFile)
                assertFalse(removable.exists())
                assertTrue(QueueStates.canRetry(requireNotNull(dao.find(retryable.id))))
                q.retry(row.id,true)
                q.resume(row.id)
                q.runUntilIdle()
                assertEquals(1,attempted)
                q.remove(row.id)
                assertNull(dao.find(row.id))
                assertEquals("one",leftover.readText())
                assertEquals("keep",unrelated.readText())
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
