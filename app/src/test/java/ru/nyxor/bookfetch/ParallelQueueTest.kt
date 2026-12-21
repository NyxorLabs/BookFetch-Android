package ru.nyxor.bookfetch

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookReference

class ParallelQueueTest {
    private class FakeDao : DownloadDao {
        private val rows = MutableStateFlow<List<DownloadJobEntity>>(emptyList())
        override fun observeAll(): Flow<List<DownloadJobEntity>> = rows
        override fun observeCount(): Flow<Int> = rows.map { it.size }
        override suspend fun find(id: String) = rows.value.firstOrNull { it.id == id }
        override suspend fun findBook(providerId: String, bookId: String) =
            rows.value.firstOrNull { it.providerId == providerId && it.bookId == bookId }
        override suspend fun nextQueued() = rows.value.filter { it.state == QueueStates.QUEUED }
            .minWithOrNull(compareBy<DownloadJobEntity> { it.createdAt }.thenBy { it.id })
        override suspend fun recoverInterrupted() = Unit
        override suspend fun upsert(job: DownloadJobEntity) {
            rows.update { old -> old.filterNot { it.id == job.id } + job }
        }
        override suspend fun delete(job: DownloadJobEntity) {
            rows.update { old -> old.filterNot { it.id == job.id } }
        }
    }

    @Test fun enqueueAndRetryUseTheFrozenOutputAcrossProfileEdits() = runBlocking {
        val dao = FakeDao()
        val queue = DownloadQueue(dao, mapOf("yandex" to DownloadHandler { _, _ -> error("unexpected transfer") }),
            deleteOutput={ _, _ -> }, clearPartial={}, readPartial={ 0L to null })
        val book = BookReference("yandex", "AudioBook:fixture", "Fixture", kind="AudioBook")
        val profile = AudioProfile("custom", "Custom", AudioSelection(AudioSaveMode.M4A))
        assertTrue(queue.enqueue(book, true, audioOutput=profile.selection))
        val queued = dao.observeAll().first().single()
        assertNotNull(queued.audioSnapshot)
        val legacy = queued.copy(audioSnapshot=null)
        assertEquals(DownloadVariant.of(legacy), DownloadVariant.of(queued))
        val profiles = AudioProfiles.upsert(listOf(profile), profile.copy(selection=AudioSelection(AudioSaveMode.M4B)))
        val edited = AudioProfiles.resolveDefault("custom", profiles, true)
        assertTrue(queue.enqueue(book, true, audioOutput=edited.selection))
        assertFalse(queue.enqueue(book, true, audioOutput=edited.selection))
        for (row in listOf(queued, legacy)) {
            dao.upsert(row.copy(state=QueueStates.FAILED))
            queue.retry(row.id, true)
            val retried = requireNotNull(dao.find(row.id))
            assertEquals(QueueStates.QUEUED, retried.state)
            assertEquals(row.audioSnapshot, retried.audioSnapshot)
            assertEquals(profile.selection, retried.toProviderDownloadRequest().audioOutput)
        }
        val oldMp3 = legacy.copy(id="legacy-mp3", state=QueueStates.FAILED, mergeAudio=false,
            audioContainer="mp3", audioEncoding="vbr6")
        dao.upsert(oldMp3)
        queue.retry(oldMp3.id, true)
        val restored = requireNotNull(dao.find(oldMp3.id)).toProviderDownloadRequest()
        assertEquals(AudioSelection(AudioSaveMode.MP3_CHAPTERS, Mp3Encoding.VBR6), restored.audioOutput)
        assertEquals("vbr6", restored.audioEncoding)
    }

    @Test fun futureOutputVariantsKeepTheirIdentityWithoutRunningAsLegacyModes() {
        val legacy = DownloadJobEntity("job","yandex","AudioBook:1","Title",createdAt=1,mergeAudio=true)
        val remux = AudioSelection(AudioSaveMode.M4A)
        fun saved(output: AudioSelection) = legacy.copy(audioSnapshot=output.toJson().toString())
        assertEquals(DownloadVariant.of(legacy), DownloadVariant.of(saved(remux)))
        val outputs = listOf(remux, AudioSelection(AudioSaveMode.M4B), AudioSelection(),
            AudioSelection(AudioSaveMode.MP3_CHAPTERS, Mp3Encoding.CBR64),
            AudioSelection(AudioSaveMode.MP3_BOOK, Mp3Encoding.CBR64),
            AudioSelection(AudioSaveMode.MP3_BOOK, Mp3Encoding.VBR4),
            AudioSelection(remux.target.copy(aacBitrateBps=96000)),
            AudioSelection(remux.target.copy(aacBitrateBps=128000)))
        assertEquals(outputs.size, outputs.map { DownloadVariant.of(saved(it)) }.toSet().size)
        assertThrows(EpubFailure::class.java) { saved(outputs.last()).toProviderDownloadRequest() }
        val mp3 = saved(outputs[4]).toProviderDownloadRequest()
        assertEquals("mp3", mp3.audioContainer)
        assertEquals("cbr64", mp3.audioEncoding)
        assertTrue(mp3.mergeAudio)
    }

    @Test fun yandexSingleFileNetworkFailureKeepsVerifiedPartialAndSnapshot() = runBlocking {
        withTimeout(10000) {
            val root = java.nio.file.Files.createTempDirectory("queue-partial-resume").toFile()
            try {
                val cache = EpubPartialCache(root)
                for ((kind,format) in listOf("TextBook" to null,"ComicBook" to "cbz","ComicBook" to "pdf")) {
                    val dao = FakeDao()
                    var attempts = 0
                    val queue = DownloadQueue(dao,mapOf("yandex" to DownloadHandler { job, progress ->
                        attempts++
                        val binding=cache.identity(job.bookId,"synthetic-account")
                        assertEquals("fixture-export-snapshot",job.exportSnapshot)
                        if (attempts == 1) {
                            cache.begin(job.id,binding,"\"fixture-v1\"",6)
                            cache.file(job.id).writeBytes(byteArrayOf(1,2,3))
                            // Persisted UI progress can lag the actual private file.
                            progress(EpubProgress("download",1,6))
                            throw EpubFailure("network")
                        }
                        assertEquals(PartialTransfer(3,6,"\"fixture-v1\""),cache.load(job.id,binding))
                        assertArrayEquals(byteArrayOf(1,2,3),cache.file(job.id).readBytes())
                        assertEquals(3L,job.bytesDownloaded)
                        SavedEpub("content://fixture/"+job.id,6)
                    }),deleteOutput={_,_->error("Unexpected published output deletion")},
                        clearPartial={ cache.clear(it) },
                        readPartial={ id ->
                            val partial=cache.load(id)
                            if(partial==null) { cache.clear(id); 0L to null } else partial.bytes to partial.total
                        },captureExportSnapshot={ "fixture-export-snapshot" })
                    val book=BookReference("yandex","$kind:fixture","Fixture",kind=kind)
                    assertTrue(queue.enqueue(book,true,comicFormat=format))
                    queue.runUntilIdle()
                    val failed=dao.observeAll().first().single()
                    assertEquals(QueueStates.FAILED,failed.state)
                    assertEquals("network",failed.errorCode)
                    assertEquals(3L,failed.bytesDownloaded)
                    assertEquals(6L,failed.totalBytes)
                    assertTrue(QueueStates.canResume(failed))
                    assertNotNull(cache.load(failed.id))
                    queue.resume(failed.id)
                    queue.runUntilIdle()
                    val completed=dao.observeAll().first().single()
                    assertEquals(failed.id,completed.id)
                    assertEquals(failed.exportSnapshot,completed.exportSnapshot)
                    assertEquals(QueueStates.COMPLETED,completed.state)
                    assertEquals(2,attempts)
                    assertFalse(cache.file(failed.id).exists())
                }
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun startupReconcilesSingleFilePartialInventoryWithoutChangingCompletedHistory() = runBlocking {
        withTimeout(10000) {
            val root=java.nio.file.Files.createTempDirectory("queue-partial-recovery").toFile()
            try {
                val dao=FakeDao()
                val cache=EpubPartialCache(root)
                val interrupted=DownloadJobEntity(java.util.UUID.randomUUID().toString(),"yandex",
                    "TextBook:interrupted","Fixture",createdAt=1,state=QueueStates.INTERRUPTED,
                    bytesDownloaded=1,totalBytes=8,exportAuthorized=true,exportSnapshot="fixture-snapshot")
                val failed=interrupted.copy(id=java.util.UUID.randomUUID().toString(),
                    bookId="TextBook:failed",state=QueueStates.FAILED,stage="download",errorCode="network",
                    bytesDownloaded=5)
                val ready=interrupted.copy(id=java.util.UUID.randomUUID().toString(),
                    state=QueueStates.COMPLETED,bytesDownloaded=8,outputUri="content://fixture/already-saved")
                for(row in listOf(interrupted,failed,ready)) dao.upsert(row)
                cache.begin(interrupted.id,cache.identity(interrupted.bookId,"synthetic-account"),"\"v1\"",8)
                cache.file(interrupted.id).writeBytes(byteArrayOf(1,2,3,4))
                val queue=DownloadQueue(dao,mapOf("yandex" to DownloadHandler { _,_->error("Unexpected transfer") }),
                    deleteOutput={_,_->error("Unexpected published output deletion")},
                    clearPartial={cache.clear(it)},readPartial={ id ->
                        val partial=cache.load(id)
                        if(partial==null) { cache.clear(id); 0L to null } else partial.bytes to partial.total
                    })
                queue.runUntilIdle()
                assertEquals(interrupted.copy(bytesDownloaded=4),dao.find(interrupted.id))
                assertEquals(failed.copy(bytesDownloaded=0,totalBytes=null),dao.find(failed.id))
                assertFalse(QueueStates.canResume(requireNotNull(dao.find(failed.id))))
                assertEquals(ready,dao.find(ready.id))
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun alternateEbookFormatsPreserveOriginalCompletedJobAndRejectExactDuplicates()=runBlocking {
        withTimeout(10000) {
            val dao=FakeDao()
            val provider=object: ru.nyxor.bookfetch.provider.BookProvider {
                override val id="litres"
                override val supportsEbookFormats=true
                override suspend fun search(query: String,cursor: String?)=error("Unexpected search")
                override suspend fun acquisitions(bookId: String): List<ru.nyxor.bookfetch.provider.Acquisition> = error("Unexpected acquisition")
            }
            val queue=DownloadQueue(dao,mapOf("litres" to DownloadHandler { job,_ ->
                SavedEpub("content://fixture/"+job.id,100)
            }),deleteOutput={_,_->error("Unexpected deletion")},clearPartial={},readPartial={0L to null},
                providers=ru.nyxor.bookfetch.provider.ProviderRegistry(listOf(provider)))
            val book=BookReference("litres","42","Fixture",kind="TextBook")
            assertTrue(queue.enqueue(book,true,ebookFormat="epub"))
            queue.runUntilIdle()
            val old=dao.observeAll().first().single()
            assertTrue(queue.enqueue(book,true,ebookFormat="fb2"))
            assertTrue(queue.enqueue(book,true,ebookFormat="fb2.zip"))
            assertFalse(queue.enqueue(book,true,ebookFormat="epub"))
            assertFalse(queue.enqueue(book,true,ebookFormat="fb2"))
            queue.runUntilIdle()
            val rows=dao.observeAll().first()
            assertEquals(3,rows.size)
            assertEquals(3,rows.map { it.outputUri }.distinct().size)
            assertEquals(old,dao.find(old.id))
            assertTrue(rows.all { it.state==QueueStates.COMPLETED })
        }
    }

    @Test fun variantIdentityNormalizesLegacyDefaultsAndDistinguishesOutputProfiles() {
        val text=DownloadJobEntity("x","yandex","TextBook:b","Book",createdAt=1)
        assertEquals(DownloadVariant.of(text),DownloadVariant.of(text.copy(ebookFormat="epub")))
        val comic=text.copy(bookKind="ComicBook",bookId="ComicBook:b")
        assertEquals(DownloadVariant.of(comic),DownloadVariant.of(comic.copy(comicFormat="cbz")))
        assertNotEquals(DownloadVariant.of(comic),DownloadVariant.of(comic.copy(comicFormat="pdf")))
        val audio=text.copy(bookKind="AudioBook",bookId="AudioBook:b",audioQuality="max")
        assertEquals(DownloadVariant.of(audio),DownloadVariant.of(audio.copy(audioQuality=null)))
        assertNotEquals(DownloadVariant.of(audio),DownloadVariant.of(audio.copy(mergeAudio=true,audioContainer="m4b")))
        val mp3=audio.copy(audioContainer="mp3",audioEncoding="cbr96")
        assertNotEquals(DownloadVariant.of(mp3),DownloadVariant.of(mp3.copy(audioEncoding="vbr4")))
        assertNotEquals(DownloadVariant.of(mp3),DownloadVariant.of(mp3.copy(mergeAudio=true)))
        assertEquals(DownloadVariant.of(audio),DownloadVariant.of(audio.copy(audioEncoding="cbr96")))
    }

    @Test fun opaqueIdsAndDifferentSourcesKeepIndependentKindsAndIdentity() = runBlocking {
        withTimeout(10000) {
            val dao = FakeDao()
            val received = mutableMapOf<String, String>()
            val handler = DownloadHandler { job, _ ->
                received[job.providerId] = job.bookKind
                SavedEpub("content://fixture/" + job.id, 100)
            }
            val queue = DownloadQueue(dao, mapOf("a" to handler, "b" to handler),
                deleteOutput = { _, _ -> }, clearPartial = {}, readPartial = { 0L to null })
            val id = "opaque-42"
            val audio = BookReference("a", id, "Audio", kind = "AudioBook")
            val text = BookReference("b", id, "Text", kind = "TextBook")
            assertTrue(queue.enqueue(audio, true))
            assertTrue(queue.enqueue(text, true))
            assertFalse(queue.enqueue(audio, true))
            assertTrue(QueueStates.usesChapterCache(requireNotNull(dao.findBook("a", id))))
            assertFalse(QueueStates.usesChapterCache(requireNotNull(dao.findBook("b", id))))
            queue.runUntilIdle()
            assertEquals(mapOf("a" to "AudioBook", "b" to "TextBook"), received)
            assertEquals(QueueStates.COMPLETED, dao.findBook("a", id)?.state)
            assertEquals(QueueStates.COMPLETED, dao.findBook("b", id)?.state)
        }
    }

    @Test fun absentSourcePreservesJobsAndNeverBlocksAnotherSource() = runBlocking {
        withTimeout(10000) {
            val dao = FakeDao()
            val old = DownloadJobEntity("old","missing","opaque","Old audio",createdAt=1,
                state=QueueStates.QUEUED,bytesDownloaded=321,chaptersDone=2,chaptersTotal=4,
                exportAuthorized=true,audioQuality="min",audioContainer="mp3",audioEncoding="vbr4",
                bookKind="AudioBook")
            val paused = old.copy(id="paused",bookId="paused-id",state=QueueStates.PAUSED)
            val failed = old.copy(id="failed",bookId="failed-id",state=QueueStates.FAILED,errorCode="denied")
            val ready = old.copy(id="ready",bookId="ready-id",state=QueueStates.COMPLETED,
                outputUri="content://fixture/ready",totalBytes=321)
            for (row in listOf(old,paused,failed,ready)) dao.upsert(row)
            val cleared = mutableListOf<String>()
            val queue = DownloadQueue(dao,mapOf("other" to DownloadHandler { job,_ ->
                assertEquals("other",job.providerId)
                SavedEpub("content://fixture/new",50)
            }),deleteOutput={_,_->error("Unexpected output deletion")},
                clearPartial={cleared.add(it)},readPartial={0L to null},
                readAudioCache={id->error("Unexpected cache inspection: "+id)})
            assertFalse(queue.hasHandler("missing"))
            assertTrue(queue.hasHandler("other"))
            assertTrue(queue.enqueue(BookReference("other","opaque","New",kind="TextBook"),true))
            queue.runUntilIdle()
            assertEquals(old.copy(state=QueueStates.PAUSED),dao.find("old"))
            assertEquals(paused,dao.find("paused"))
            assertEquals(failed,dao.find("failed"))
            assertEquals(ready,dao.find("ready"))
            assertEquals(QueueStates.COMPLETED,dao.findBook("other","opaque")?.state)
            queue.resume("old")
            queue.retry("failed",true)
            assertEquals(old.copy(state=QueueStates.PAUSED),dao.find("old"))
            assertEquals(failed,dao.find("failed"))
            assertEquals(listOf(dao.findBook("other","opaque")?.id),cleared)
            // Even a job appearing after initialization is parked without transfer.
            val late=old.copy(id="late",bookId="late-id")
            dao.upsert(late)
            queue.runUntilIdle()
            assertEquals(late.copy(state=QueueStates.PAUSED),dao.find("late"))
            // A compatible build with the source can resume from retained inventory.
            var transferred=false
            val restored=DownloadQueue(dao,mapOf("missing" to DownloadHandler { job,_ ->
                assertEquals(old.id,job.id)
                assertEquals(321L,job.bytesDownloaded)
                assertEquals("vbr4",job.audioEncoding)
                transferred=true
                SavedEpub("content://fixture/restored",500)
            }),deleteOutput={_,_->error("Unexpected output deletion")},clearPartial={},
                readPartial={0L to null},readAudioCache={AudioCacheProgress(321,2,4)})
            restored.runUntilIdle()
            assertFalse(transferred)
            restored.resume("old")
            restored.runUntilIdle()
            assertTrue(transferred)
            assertEquals(QueueStates.COMPLETED,dao.find("old")?.state)
            assertEquals(ready,dao.find("ready"))
        }
    }

    @Test fun changingLimitAndPausingOneJobDoNotCancelOthers() = runBlocking {
        withTimeout(10000) {
            val dao = FakeDao()
            val limit = MutableStateFlow(2)
            val started = Channel<String>(Channel.UNLIMITED)
            val gates = (1..3).associate { "TextBook:b$it" to CompletableDeferred<Unit>() }
            val queue = DownloadQueue(dao, mapOf("yandex" to DownloadHandler { job, progress ->
                progress(EpubProgress("download", 100, 1000))
                started.send(job.bookId)
                gates.getValue(job.bookId).await()
                SavedEpub("content://fixture/" + job.id, 1000)
            }), deleteOutput = { _, _ -> }, clearPartial = {}, readPartial = { 100L to 1000L }, parallelism = limit)
            for (i in 1..3) {
                assertTrue(queue.enqueue(BookReference("yandex","TextBook:b$i","Book $i",kind = "TextBook"), true))
            }
            val runner = launch { queue.runUntilIdle() }
            val first = started.receive()
            val second = started.receive()
            assertNotEquals(first, second)
            val third = gates.keys.single { it != first && it != second }
            assertEquals(2, dao.observeAll().first().count { it.state == QueueStates.RUNNING })
            limit.value = 1
            yield()
            val firstRow = requireNotNull(dao.findBook("yandex", first))
            queue.pause(firstRow.id)
            dao.observeAll().first { rows -> rows.any { it.id == firstRow.id && it.state == QueueStates.PAUSED } }
            assertEquals(QueueStates.RUNNING, dao.findBook("yandex", second)?.state)
            assertEquals(QueueStates.QUEUED, dao.findBook("yandex", third)?.state)
            gates.getValue(second).complete(Unit)
            assertEquals(third, started.receive())
            gates.getValue(third).complete(Unit)
            runner.join()
            assertEquals(2, dao.observeAll().first().count { it.state == QueueStates.COMPLETED })
            assertEquals(QueueStates.PAUSED, dao.find(firstRow.id)?.state)
        }
    }

    @Test fun pausingAndResumingMp3ConversionRetainsCheckpointAndJobSettings() = runBlocking {
        withTimeout(15000) {
            val root = java.nio.file.Files.createTempDirectory("queue-mp3-resume").toFile()
            try {
                val dao = FakeDao()
                val cache = AudioChapterCache(root)
                val id = java.util.UUID.randomUUID().toString()
                val owner = cache.prepare(id,"b".repeat(64),2)
                val inputKey = "a".repeat(64)
                val input = cache.temporary(id).apply { writeBytes(byteArrayOf(1,2,3)) }
                val source = cache.commit(id,"01.m4a",inputKey,input) {}
                val key = cache.transcodeIdentity(id,owner,AudioSaveMode.MP3_CHAPTERS,
                    Mp3Encoding.VBR4,2,0,listOf(source),listOf(inputKey)) {}
                val initial = DownloadJobEntity(id,"yandex","AudioBook:fixture","Fixture",createdAt=1,
                    state=QueueStates.QUEUED,exportAuthorized=true,audioQuality="min",
                    audioContainer="mp3",audioEncoding="vbr4")
                dao.upsert(initial)
                val entered = CompletableDeferred<Unit>()
                var attempts = 0
                var restored = false
                val queue = DownloadQueue(dao,mapOf("yandex" to DownloadHandler { job, progress ->
                    assertEquals("min",job.audioQuality)
                    assertEquals("mp3",job.audioContainer)
                    assertEquals("vbr4",job.audioEncoding)
                    attempts++
                    if (attempts == 1) {
                        val temp=cache.transcodeTemporary(id,"01.mp3").apply { writeBytes(byteArrayOf(4,5,6)) }
                        cache.commitTranscoded(id,"01.mp3",key,temp,100) {}
                        progress(EpubProgress("audio_transcode",3,chaptersDone=2,chaptersTotal=2,
                            currentChapter=2,chapterBytes=1200,chapterTotalBytes=2000,
                            transcodeChapterPermille=200,transcodeReusedChapters=0))
                        entered.complete(Unit)
                        awaitCancellation()
                    } else {
                        restored=cache.loadTranscoded(id,"01.mp3",key,100) {} != null
                        progress(EpubProgress("audio_transcode",3,chaptersDone=2,chaptersTotal=2,
                            currentChapter=2,chapterBytes=1000,chapterTotalBytes=2000,
                            transcodeReusedChapters=1))
                        SavedEpub("content://fixture/output",6)
                    }
                }),deleteOutput={ _,_ -> },clearPartial={ cache.clear(it) },
                    readPartial={ 0L to null },readAudioCache={ cache.snapshot(it) })
                val first = launch { queue.runUntilIdle() }
                entered.await()
                assertTrue(QueueStates.canPause(requireNotNull(dao.find(id))))
                queue.pause(id)
                first.join()
                assertEquals(QueueStates.PAUSED,dao.find(id)?.state)
                assertNotNull(cache.loadTranscoded(id,"01.mp3",key,100) {})
                queue.resume(id)
                queue.runUntilIdle()
                assertEquals(2,attempts)
                assertTrue(restored)
                assertEquals(QueueStates.COMPLETED,dao.find(id)?.state)
                assertEquals("min",dao.find(id)?.audioQuality)
                assertEquals("vbr4",dao.find(id)?.audioEncoding)
                assertFalse(root.resolve(id).exists())
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun deletingOneJobDoesNotBlockOtherJobControls() = runBlocking {
        withTimeout(10000) {
            val dao = FakeDao()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val queue = DownloadQueue(dao, mapOf("yandex" to DownloadHandler { _, _ ->
                error("not used")
            }), deleteOutput = { _, _ -> entered.complete(Unit); release.await() },
                clearPartial = {}, readPartial = { 0L to null })
            val first = DownloadJobEntity("a","yandex","TextBook:a","A",QueueStates.COMPLETED,100,100,1,outputUri="content://fixture/a")
            val second = DownloadJobEntity("b","yandex","TextBook:b","B",QueueStates.PAUSED,createdAt=2,exportAuthorized=true)
            dao.upsert(first)
            dao.upsert(second)
            try {
                queue.requestRemove(first.id, true)
                entered.await()
                assertEquals(mapOf(first.id to true), queue.removing.value)
                queue.resume(second.id)
                assertEquals(QueueStates.QUEUED, dao.find(second.id)?.state)
                queue.remove(first.id, false)
                assertNotNull(dao.find(first.id))
            } finally { release.complete(Unit) }
            queue.removing.first { it.isEmpty() }
            assertNull(dao.find(first.id))
            assertNotNull(dao.find(second.id))
        }
    }

    @Test fun failedDeletionKeepsRecordAndReleasesReservation() = runBlocking {
        withTimeout(10000) {
            val dao = FakeDao()
            val queue = DownloadQueue(dao, emptyMap(),
                deleteOutput = { _, _ -> throw EpubFailure("delete_file") },
                clearPartial = {}, readPartial = { 0L to null })
            val row = DownloadJobEntity("a","yandex","TextBook:a","A",QueueStates.COMPLETED,100,100,1,outputUri="content://fixture/a")
            dao.upsert(row)
            queue.requestRemove(row.id, true)
            queue.removalErrors.first { row.id in it }
            queue.removing.first { it.isEmpty() }
            assertEquals(row, dao.find(row.id))
            assertEquals("delete_file", queue.removalErrors.value[row.id])
            queue.remove(row.id)
            assertNull(dao.find(row.id))
            assertTrue(queue.removalErrors.value.isEmpty())
        }
    }

    @Test fun boundsAndWeightedNotification() {
        assertEquals(1, normalizeParallelism(0))
        assertEquals(4, normalizeParallelism(99))
        val one = DownloadJobEntity("a","yandex","a","A",QueueStates.RUNNING,50,100,1,"download")
        val two = DownloadJobEntity("b","yandex","b","B",QueueStates.RUNNING,100,300,2,"download")
        assertEquals(37, aggregateNotificationPercent(listOf(one,two)))
        assertNull(aggregateNotificationPercent(listOf(one,two.copy(totalBytes = null))))
    }
}
