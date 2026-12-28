// Access provider internals only from the test APK, to replace authorization and HTTP with fixtures.
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package ru.nyxor.bookfetch

import android.provider.MediaStore
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.*
import ru.nyxor.bookfetch.provider.litres.*

class LitresAacQueueTest {
    @Test fun savesAacThroughQueueAndKeepsOriginalAvailable() = runBlocking {
        scenario { queue, dao, book, payload, _ ->
            val evidence = requireNotNull(context.getExternalFilesDir("aac-queue"))
            for (kbps in listOf(64, 128)) {
                enqueue(queue, book, aac(kbps * 1000))
                finish(queue)
                val job = dao.observeAll().first().single { it.audioOutput() == aac(kbps * 1000) }
                assertEquals(QueueStates.COMPLETED, job.state)
                val output = member(job, "m4a", "audio/mp4")
                context.contentResolver.openInputStream(output.uri)!!.use { input ->
                    File(evidence, "${kbps}k.m4a").outputStream().use { input.copyTo(it) }
                }
            }

            val original = book.copy(id = "11")
            enqueue(queue, original, AudioSelection())
            finish(queue)
            val row = requireNotNull(dao.findBook(original.providerId, original.id))
            assertEquals(QueueStates.COMPLETED, row.state)
            val output = member(row, "mp3", "audio/mpeg")
            val actual = context.contentResolver.openInputStream(output.uri)!!.use { it.readBytes() }
            val sourceFrames = mp3Frames(payload)
            assertArrayEquals(sourceFrames, mp3Frames(actual))
        }
    }

    @Test fun rejectsUnsupportedEncoderOrChangedManifestAndDiscardsCanceledOutput() = runBlocking {
        scenario { queue, dao, book, _, requests ->
            enqueue(queue, book, aac(Int.MAX_VALUE))
            finish(queue)
            val failure = requireNotNull(dao.findBook(book.providerId, book.id))
            assertEquals(QueueStates.FAILED, failure.state)
            assertEquals("audio_transcode_unsupported", failure.errorCode)
            assertNull(failure.outputUri)
            assertNoPublication(book.title)

            val changed = book.copy(id = "12", title = book.title + " changed")
            val before = requests.get()
            enqueue(queue, changed, aac(64000))
            finish(queue)
            val rejected = requireNotNull(dao.findBook(book.providerId, changed.id))
            assertEquals(QueueStates.FAILED, rejected.state)
            assertEquals("audio_transcode_unsupported", rejected.errorCode)
            assertEquals(before, requests.get())
            assertNull(rejected.outputUri)
            assertNoPublication(changed.title)
        }
        val encodingFinished = CompletableDeferred<Unit>()
        scenario(beforeProgressReturns = { event ->
            if (event.transcodeChapterPermille == 1000) {
                encodingFinished.complete(Unit)
                awaitCancellation()
            }
        }) { queue, dao, book, _, _ ->
            enqueue(queue, book, aac(128000))
            coroutineScope {
                val worker = launch(Dispatchers.IO) { finish(queue) }
                withTimeout(30_000) { encodingFinished.await() }
                val job = requireNotNull(dao.findBook(book.providerId, book.id))
                assertEquals("audio_transcode", job.stage)
                queue.cancel(job.id)
                withTimeout(30_000) { worker.join() }
            }
            val canceled = requireNotNull(dao.findBook(book.providerId, book.id))
            assertEquals(QueueStates.CANCELED, canceled.state)
            assertNull(canceled.outputUri)
            assertNoPublication(book.title)
        }
    }

    @Test fun savesChapteredM4bAndRejectsUnnamedOrIncompatibleSources() = runBlocking {
        withChapterFixtures { titled, untitled, mismatched ->
            scenario(chapterFixtures = mapOf("10" to titled, "12" to untitled, "13" to mismatched)) {
                    queue, dao, book, _, requests ->
                val snapshot = aacBook(128000)
                enqueue(queue, book, snapshot)
                // No second job is created for the same immutable output choice.
                assertFalse(queue.enqueue(book, true, audioOutput = snapshot, audioSourceVariant = variant))
                finish(queue)
                val job = requireNotNull(dao.findBook(book.providerId, book.id))
                assertEquals(job.errorCode, QueueStates.COMPLETED, job.state)
                assertEquals(snapshot, job.audioOutput())
                assertEquals(3, requests.get())
                val output = member(job, "m4b", "audio/mp4")
                val evidence = File(context.filesDir, "aac-m4b-queue").apply { check(isDirectory || mkdir()) }
                context.contentResolver.openInputStream(output.uri)!!.use { input ->
                    File(evidence, "book.m4b").outputStream().use { input.copyTo(it) }
                }

                for ((id, error) in listOf("12" to "audio_chapter_title", "13" to "audio_transcode_unsupported")) {
                    val variantBook = book.copy(id = id, title = book.title + " " + id)
                    enqueue(queue, variantBook, snapshot)
                    finish(queue)
                    val failed = requireNotNull(dao.findBook(book.providerId, id))
                    assertEquals(QueueStates.FAILED, failed.state)
                    assertEquals(error, failed.errorCode)
                    assertNull(failed.outputUri)
                    assertNoPublication(variantBook.title)
                }
            }
        }
    }

    @Test fun cancelChapteredM4bAfterEncodingDoesNotPublish() = runBlocking {
        val encoded = CompletableDeferred<Unit>()
        withChapterFixtures { titled, _, _ ->
            scenario(chapterFixtures = mapOf("10" to titled), beforeProgressReturns = { event ->
                if (event.stage == "audio_metadata") {
                    encoded.complete(Unit)
                    awaitCancellation()
                }
            }) { queue, dao, book, _, _ ->
                enqueue(queue, book, aacBook(64000))
                coroutineScope {
                    val worker = launch(Dispatchers.IO) { finish(queue) }
                    withTimeout(30_000) { encoded.await() }
                    queue.cancel(requireNotNull(dao.findBook(book.providerId, book.id)).id)
                    withTimeout(30_000) { worker.join() }
                }
                val job = requireNotNull(dao.findBook(book.providerId, book.id))
                assertEquals(QueueStates.CANCELED, job.state)
                assertNull(job.outputUri)
                assertNoPublication(book.title)
            }
        }
    }

    private fun aacBook(bitrate: Int) =
        AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4B, AudioLayout.BOOK, bitrate))

    private suspend fun withChapterFixtures(verify: suspend (List<ByteArray>, List<ByteArray>, List<ByteArray>) -> Unit) {
        val dir = File(context.cacheDir, "chapter-tags-" + UUID.randomUUID()).apply { check(mkdir()) }
        fun fixture(name: String) = instrumentation.context.assets.open("m4b-chapters/$name.mp3").use { it.readBytes() }
        fun tagged(name: String, title: String): ByteArray {
            val source = File(dir, "$name.mp3").apply { writeBytes(fixture(name)) }
            val tagged = File(dir, "$name-tagged.mp3")
            val fields = AudioTags.fields(org.json.JSONObject(), title, 1, 1)
            assertTrue(AudioTags.write(source, tagged, fields) {})
            return tagged.readBytes()
        }
        try {
            val titled = listOf(tagged("01", "Увертюра"), tagged("02", "Second chapter"), tagged("03", "Финал"))
            verify(titled, listOf(titled[0], fixture("02")), listOf(titled[0], tagged("rate", "Other rate")))
        } finally {
            dir.deleteRecursively()
        }
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val variant = "standard_quality_mp3"

    private fun aac(bitrate: Int) = AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.BOOK, bitrate))

    private suspend fun enqueue(queue: DownloadQueue, book: BookReference, selection: AudioSelection) {
        assertTrue(queue.enqueue(book, true, audioOutput = selection, audioSourceVariant = variant))
    }

    private suspend fun finish(queue: DownloadQueue) = withTimeout(30_000) { queue.runUntilIdle() }

    // Audio metadata may be rewritten for Original. Compare all MP3 frames after the optional ID3 header.
    private fun mp3Frames(bytes: ByteArray): ByteArray {
        var offset = 0
        if (bytes.copyOf(3).contentEquals("ID3".toByteArray())) {
            offset = 10 + (6..9).fold(0) { size, i -> (size shl 7) or (bytes[i].toInt() and 127) }
        }
        val end = if (bytes.copyOfRange(bytes.size - 128, bytes.size - 125).contentEquals("TAG".toByteArray()))
            bytes.size - 128 else bytes.size
        return bytes.copyOfRange(offset, end)
    }

    private suspend fun member(job: DownloadJobEntity, extension: String, mime: String): SavedBookMember {
        val members = SavedBookAccess.inspect(context, job)
        assertFalse(members.missing)
        return members.files.single().also {
            assertTrue(it.name.endsWith(".$extension"))
            assertEquals(mime, it.mime)
            val reported = context.contentResolver.query(it.uri, arrayOf(MediaStore.MediaColumns.MIME_TYPE),
                null, null, null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getString(0)
            }
            val mapped = if (extension == "m4b") android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(extension) else mime
            // API 29 has no M4B mapping. The real open action still advertises audio/mp4.
            assertEquals(if (mapped == null && android.os.Build.VERSION.SDK_INT == 29) "application/octet-stream" else mime,
                reported)
            assertEquals(mime, SavedBookAccess.viewIntent(it).type)
        }
    }

    private fun assertNoPublication(title: String) {
        context.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("%/$title/%"), null)!!.use { assertFalse(it.moveToFirst()) }
    }

    private suspend fun scenario(chapterFixtures: Map<String, List<ByteArray>> = emptyMap(),
        beforeProgressReturns: suspend (EpubProgress) -> Unit = {},
        verify: suspend (DownloadQueue, DownloadDao, BookReference, ByteArray, AtomicInteger) -> Unit) {
        val root = File(context.cacheDir, "aac-queue-" + UUID.randomUUID()).apply { check(mkdir()) }
        val db = Room.inMemoryDatabaseBuilder(context, BookFetchDatabase::class.java).build()
        val dao = db.downloads()
        val cache = AudioChapterCache(File(root, "chapters"))
        val journal = PublicationJournal(File(root, "receipts"))
        val storage = DownloadStorage(context, SettingsRepository(context), journal)
        val payload = instrumentation.context.assets.open("aac-tail-marker.mp3").use { it.readBytes() }
        fun bookPayloads(id: String) = chapterFixtures[id] ?: if (id == "12") listOf(payload, payload) else listOf(payload)
        val fileIds = listOf("98", "91", "104")
        val session = FoundationSession("1", "", "", 1, emptyList())
        val requests = AtomicInteger()
        val network = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/download_book", request.url.encodedPath)
            assertNull(request.header("Cookie"))
            requests.incrementAndGet()
            val id = requireNotNull(request.url.queryParameter("art_id"))
            val index = fileIds.indexOf(request.url.queryParameter("file_id"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(bookPayloads(id)[index].toResponseBody("audio/mpeg".toMediaType())).build()
        }.build()
        val resolver = LitresAudioResolver { id, chapter, requested ->
            assertEquals(variant, requested)
            val chapters: List<FoundationAudioChapter> = bookPayloads(id).mapIndexed { index, bytes ->
                FoundationAudioChapter(fileIds[index], index + 1, "fixture.mp3", bytes.size.toLong())
            }
            val url = chapter?.let {
                "https://content.litres.ru/download_book?art_id=$id&file_id=$it&mimetype=audio%2Fmpeg&fname=fixture.mp3".toHttpUrl()
            }
            FoundationAudioResult(session, chapters, url)
        }
        val transfer = LitresAudioFileTransfer(cache, network)
        val fetcher = LitresChapterFetcher { job, id, chapter, grant, name, key, report ->
            transfer.fetch(job, id, chapter, grant, name, key, report)
        }
        val downloader = LitresAudioDownloader(LitresAudioChapters(cache, resolver, fetcher), storage, cache, mp3Native = false)
        val catalog = object : BookProvider {
            override val id = "litres"
            override val downloadKinds = setOf(BookKind.AUDIO)
            override val supportsAudioSourceVariants = true
            override fun acceptsAudioSourceVariant(id: String) = id == variant
            override suspend fun search(query: String, cursor: String?) = SearchPage(emptyList())
            override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
        }
        val modules = ProviderModuleRegistry(listOf(ProviderModule(catalog, transfer = downloader)))
        val queue = DownloadQueue(dao, mapOf(catalog.id to DownloadHandler { job, report ->
            modules.download(job.toProviderDownloadRequest(), null) { event ->
                report(event)
                beforeProgressReturns(event)
            }
        }), deleteOutput = storage::deleteSavedOutput, clearPartial = { cache.clear(it) },
            readPartial = { 0L to null }, publicationJournal = journal, providers = modules.catalogs)
        val book = BookReference("litres", "10", "BookFetch AAC " + UUID.randomUUID(), kind = BookKind.AUDIO)
        try {
            verify(queue, dao, book, payload, requests)
            assertFalse(queue.engineError.value)
        } finally {
            withContext(NonCancellable) {
                for (row in dao.observeAll().first()) {
                    row.outputUri?.let { storage.deleteSavedOutput(it, row.bytesDownloaded) }
                    assertEquals(PublicationJournal.State.None, journal.read(row.id))
                }
                db.close()
                root.deleteRecursively()
            }
        }
    }
}
