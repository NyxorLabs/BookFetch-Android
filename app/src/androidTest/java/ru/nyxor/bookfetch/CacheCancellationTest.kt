package ru.nyxor.bookfetch

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import ru.nyxor.bookfetch.provider.SerialEpisode
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CacheCancellationTest {
    @Test fun activeCancellationRemovesOnlySelectedPrivateCache()=runBlocking {
        withTimeout(15000) {
            val root=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
                "cancel-qa-"+UUID.randomUUID()).apply { check(mkdir()) }
            try {
                val epubRoot=File(root,"epub")
                val audioRoot=File(root,"audio")
                val serialRoot=File(root,"serial")
                val epub=EpubPartialCache(epubRoot)
                val audio=AudioChapterCache(audioRoot)
                val serial=SerialEpisodeCache(serialRoot)
                val id=UUID.randomUUID().toString()
                val other=UUID.randomUUID().toString()
                fun seed(key: String) {
                    epub.begin(key,epub.identity("fixture","fixture-credential"),"\"fixture\"",100)
                    epub.file(key).writeBytes(byteArrayOf(1,2,3))
                    audio.prepare(key,"fixture","fixture-credential",2)
                    audio.temporary(key).writeBytes(byteArrayOf(4,5,6))
                    serial.prepare(key,"fixture","fixture-credential",listOf(SerialEpisode("episode",1,"Fixture",true)))
                    serial.temporary(key).writeBytes(byteArrayOf(7,8,9))
                }
                seed(other)
                val rows=MutableStateFlow(listOf(DownloadJobEntity(id,"yandex","AudioBook:fixture",
                    "Fixture",createdAt=1,exportAuthorized=true)))
                val dao=object: DownloadDao {
                    override fun observeAll(): Flow<List<DownloadJobEntity>> = rows
                    override fun observeCount()=rows.map { it.size }
                    override suspend fun find(id: String)=rows.value.firstOrNull { it.id==id }
                    override suspend fun findBook(providerId: String,bookId: String)=
                        rows.value.firstOrNull { it.providerId==providerId && it.bookId==bookId }
                    override suspend fun nextQueued()=rows.value.firstOrNull { it.state==QueueStates.QUEUED }
                    override suspend fun recoverInterrupted()=Unit
                    override suspend fun upsert(job: DownloadJobEntity) {
                        rows.update { old -> old.map { if(it.id==job.id) job else it } }
                    }
                    override suspend fun delete(job: DownloadJobEntity) { error("Unexpected delete") }
                }
                val ready=CompletableDeferred<Unit>()
                val queue=DownloadQueue(dao,mapOf("yandex" to DownloadHandler { job,progress ->
                    seed(job.id)
                    progress(EpubProgress("download",3,100))
                    ready.complete(Unit)
                    awaitCancellation()
                }),deleteOutput={_,_->error("Unexpected output delete")},
                    clearPartial={key->clearDownloadCaches(key,epub,audio,serial)},
                    readPartial={key->epub.load(key)?.let { it.bytes to it.total } ?: (0L to null)})
                val worker=launch { queue.runUntilIdle() }
                ready.await()
                assertTrue(epub.file(id).exists())
                assertTrue(File(audioRoot,id).exists())
                assertTrue(File(serialRoot,id).exists())
                queue.cancel(id)
                rows.first { it.single().state==QueueStates.CANCELED }
                worker.join()
                assertFalse(epub.file(id).exists())
                assertFalse(File(epubRoot,id+".json").exists())
                assertFalse(File(audioRoot,id).exists())
                assertFalse(File(serialRoot,id).exists())
                assertEquals(0L,rows.value.single().bytesDownloaded)
                assertTrue(epub.file(other).exists())
                assertTrue(File(audioRoot,other).exists())
                assertTrue(File(serialRoot,other).exists())
            } finally { root.deleteRecursively() }
        }
        Unit
    }
}
