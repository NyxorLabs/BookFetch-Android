// Access the provider's internal staging bridge only from the test APK.
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package ru.nyxor.bookfetch

import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.json.JSONObject
import ru.nyxor.bookfetch.provider.*
import ru.nyxor.bookfetch.provider.litres.*

class LitresZipProcessingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun explicitZipM4bChoiceCanBeCanceledAndRetriedWithoutDuplicate() = runBlocking {
        val encoded = CompletableDeferred<Unit>()
        val hold = AtomicBoolean(true)
        queueFixture(afterProgress = { event ->
            if (event.stage == "audio_metadata" && hold.compareAndSet(true, false)) {
                encoded.complete(Unit)
                awaitCancellation()
            }
        }) { catalog, queue, dao, book, cache, _ ->
            val selected = chooseZipOutput(catalog, book, encode = true)
            assertEquals(AudioTarget(AudioCodec.AAC, AudioContainer.M4B, AudioLayout.BOOK, 128000), selected.target)
            assertTrue(queue.enqueue(book, true, audioOutput = selected, audioSourceVariant = ZIP))
            coroutineScope {
                val worker = launch(Dispatchers.IO) { finish(queue) }
                withTimeout(30_000) { encoded.await() }
                val job = requireNotNull(dao.findBook("litres", book.id))
                assertEquals(selected, job.audioOutput())
                assertTrue(File(cache.partialFile(job.id).parentFile, "zip-chapters").isDirectory)
                queue.cancel(job.id)
                withTimeout(30_000) { worker.join() }
            }
            val canceled = requireNotNull(dao.findBook("litres", book.id))
            assertEquals(QueueStates.CANCELED, canceled.state)
            assertNull(canceled.outputUri)
            assertFalse(File(cache.partialFile(canceled.id).parentFile, "zip-chapters").exists())
            assertEquals(emptyList<String>(), publishedNames(book.title))

            queue.retry(canceled.id, exportAuthorized = true)
            finish(queue)
            val saved = requireNotNull(dao.find(canceled.id))
            assertEquals(saved.errorCode, QueueStates.COMPLETED, saved.state)
            assertEquals(selected, saved.audioOutput())
            assertFalse(File(cache.partialFile(saved.id).parentFile, "zip-chapters").exists())
            val member = SavedBookAccess.inspect(context, saved).files.single()
            assertTrue(member.name.endsWith(".m4b"))
            assertEquals("audio/mp4", member.mime)
            assertEquals("audio/mp4", SavedBookAccess.viewIntent(member).type)
            val storedMime = context.contentResolver.query(member.uri, arrayOf(MediaStore.MediaColumns.MIME_TYPE),
                null, null, null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getString(0)
            }
            assertEquals(MimeTypeMap.getSingleton().getMimeTypeFromExtension("m4b") ?: "application/octet-stream",
                storedMime)
            assertEquals(listOf(member.name), publishedNames(book.title))
            assertFalse(queue.enqueue(book, true, audioOutput = selected, audioSourceVariant = ZIP))
            queue.retry(saved.id, exportAuthorized = true)
            finish(queue)
            assertEquals(saved.outputUri, requireNotNull(dao.find(saved.id)).outputUri)
            assertEquals(listOf(member.name), publishedNames(book.title))
            val evidence = File(context.filesDir, "zip-queue-m4b").apply { check(mkdir() || isDirectory) }
            context.contentResolver.openInputStream(member.uri)!!.use { input ->
                File(evidence, "book.m4b").outputStream().use { input.copyTo(it) }
            }
        }
    }

    @Test fun originalZipIsDefaultAndSavedByteForByte() = runBlocking {
        queueFixture { catalog, queue, dao, book, cache, rawZip ->
            val selected = chooseZipOutput(catalog, book, encode = false)
            assertEquals(AudioSelection(), selected)
            assertTrue(queue.enqueue(book, true, audioOutput = selected, audioSourceVariant = ZIP))
            finish(queue)
            val saved = requireNotNull(dao.findBook("litres", book.id))
            assertEquals(saved.errorCode, QueueStates.COMPLETED, saved.state)
            assertTrue(saved.isOriginalAudioZip)
            val member = SavedBookAccess.inspect(context, saved).files.single()
            assertTrue(member.name.endsWith(".zip"))
            assertEquals("application/zip", member.mime)
            val actual = context.contentResolver.openInputStream(member.uri)!!.use { it.readBytes() }
            assertArrayEquals(rawZip, actual)
            assertFalse(File(cache.partialFile(saved.id).parentFile, "zip-chapters").exists())
        }
    }

    @Test fun ambiguousZipOrderAndMissingTitlesFailWithoutPublishing() = runBlocking {
        queueFixture { _, queue, dao, book, cache, _ ->
            val selection = AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4B, AudioLayout.BOOK, 128000))
            for ((id, error) in listOf("11" to "audio_zip_order", "12" to "audio_chapter_title")) {
                val invalid = book.copy(id = id, title = book.title + " " + id)
                assertTrue(queue.enqueue(invalid, true, audioOutput = selection, audioSourceVariant = ZIP))
                finish(queue)
                val job = requireNotNull(dao.findBook("litres", id))
                assertEquals(QueueStates.FAILED, job.state)
                assertEquals(error, job.errorCode)
                assertNull(job.outputUri)
                assertFalse(File(cache.partialFile(job.id).parentFile, "zip-chapters").exists())
                assertEquals(emptyList<String>(), publishedNames(invalid.title))
            }
        }
    }

    @Test fun extractsVerifiedBytesWithOptionalTitlesAndProcessesChapteredM4b() = runBlocking {
        fixture { root, archive, job, cache, owner ->
            val titles = listOf("Увертюра", "Second chapter", "Финал")
            val tagged = titles.mapIndexed { i, title -> tag(root, i + 1, title) }
            val mixed = listOf(tagged[0], media(2), tagged[2])
            writeZip(archive, mixed)
            val snapshot = archive.readBytes()
            val processing = LitresAudioProcessing(cache, mp3Native = false)
            processing.withProcessedZip(job.copy(audioOutput = AudioSelection()),
                staged(archive, owner), {}, { output, names ->
                    assertEquals(listOf(titles[0], null, titles[2]), names)
                    assertEquals(listOf("01.mp3", "02.mp3", "03.mp3"), output.files.map { it.name })
                    output.files.forEachIndexed { i, file ->
                        assertArrayEquals(mixed[i], file.readBytes())
                    }
                })
            assertArrayEquals(snapshot, archive.readBytes())
            assertClean(archive)

            try {
                processing.withProcessedZip(job, staged(archive, owner), {}) { _, _ ->
                    fail("Missing title must not be invented for a chaptered M4B")
                }
                fail("Expected chapter title error")
            } catch (e: EpubFailure) {
                assertEquals("audio_chapter_title", e.code)
            }
            assertClean(archive)

            writeZip(archive, tagged)
            processing.withProcessedZip(job, staged(archive, owner), {}) { output, names ->
                assertEquals(titles, names)
                assertTrue(output.merged)
                val book = output.files.single()
                assertEquals("01.m4b", book.name)
                val evidence = File(instrumentation.targetContext.filesDir, "zip-m4b").apply { check(mkdir() || isDirectory) }
                book.copyTo(File(evidence, "book.m4b"), overwrite = true)
            }
            assertClean(archive)
        }
    }

    @Test fun invalidMediaAndCancellationDoNotExposeTemporaryFiles() = runBlocking {
        fixture { root, archive, job, cache, owner ->
            val processing = LitresAudioProcessing(cache, mp3Native = false)
            writeZip(archive, listOf(media(1), "not MP3".toByteArray()))
            try {
                processing.withProcessedZip(job.copy(audioOutput = AudioSelection()), staged(archive, owner), {}) { _, _ ->
                    fail("Invalid MP3 reached the processor result")
                }
                fail("Expected media validation error")
            } catch (e: EpubFailure) {
                assertEquals("audio_invalid", e.code)
            }
            assertClean(archive)

            writeZip(archive, listOf(tag(root, 1, "First"), tag(root, 2, "Second")))
            try {
                processing.withProcessedZip(job, staged(archive, owner), { event ->
                    if (event.stage == "audio_metadata") throw CancellationException("fixture")
                }) { _, _ -> fail("Canceled result was returned") }
                fail("Expected cancellation")
            } catch (_: CancellationException) {
                assertClean(archive)
            }
            try {
                processing.withProcessedZip(job.copy(exportAuthorized = false), staged(archive, owner), {}) { _, _ ->
                    fail("Unauthorized ZIP was processed")
                }
                fail("Expected consent error")
            } catch (e: EpubFailure) {
                assertEquals("consent", e.code)
            }
            assertClean(archive)
        }
    }

    private fun chooseZipOutput(catalog: BookProvider, book: BookReference, encode: Boolean): AudioSelection {
        val selection = AtomicReference<Pair<String, AudioSelection>>()
        compose.setContent {
            MaterialTheme {
                AudioSourceExportDialog(catalog, book, AppSettings(),
                    AudioProfileChoice(AudioProfiles.DEFAULT, AudioSelection()), onClose = {},
                    onConfirm = { variant, output -> selection.set(variant to output) })
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("audio-source-confirm").fetchSemanticsNodes()
                .any { !it.config.contains(SemanticsProperties.Disabled) }
        }
        compose.onNodeWithTag("audio-zip-original").assertIsSelected()
        val m4b = compose.onNodeWithTag("audio-aac-m4b-128").assertIsNotSelected()
        if (encode) m4b.performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("audio-source-confirm").performClick()
        val result = requireNotNull(selection.get())
        assertEquals(ZIP, result.first)
        return result.second
    }

    private suspend fun finish(queue: DownloadQueue) = withTimeout(30_000) { queue.runUntilIdle() }

    private fun publishedNames(title: String): List<String> =
        context.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("%/$title/%"), null)!!.use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }

    private suspend fun queueFixture(afterProgress: suspend (EpubProgress) -> Unit = {},
        verify: suspend (BookProvider, DownloadQueue, DownloadDao, BookReference, AudioChapterCache, ByteArray) -> Unit) {
        val root = File(context.cacheDir, "zip-queue-" + UUID.randomUUID()).apply { check(mkdir()) }
        val cache = AudioChapterCache(File(root, "chapters"))
        val journal = PublicationJournal(File(root, "receipts"))
        val storage = DownloadStorage(context, SettingsRepository(context), journal)
        val db = Room.inMemoryDatabaseBuilder(context, BookFetchDatabase::class.java).build()
        val dao = db.downloads()
        try {
            val titles = listOf("Увертюра", "Second chapter", "Финал")
            val tagged = titles.mapIndexed { i, title -> tag(root, i + 1, title) }
            val zip = File(root, "source.zip")
            writeZip(zip, tagged)
            val rawZip = zip.readBytes()
            writeZip(zip, tagged, names = listOf("first.mp3", "second.mp3", "third.mp3"))
            val ambiguous = zip.readBytes()
            writeZip(zip, listOf(tagged[0], media(2), tagged[2]))
            val archives = mapOf("10" to rawZip, "11" to ambiguous, "12" to zip.readBytes())
            val session = FoundationSession("1", "", "", 1, emptyList())
            val network = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                assertNull(request.header("Cookie"))
                val bytes = archives.getValue(requireNotNull(request.url.queryParameter("art_id")))
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                    .body(bytes.toResponseBody("application/zip".toMediaType())).build()
            }.build()
            val resolver = LitresAudioResolver { id, chapter, variant ->
                assertEquals(ZIP, variant)
                val entry = FoundationAudioChapter("98", 1, "fixture.zip", archives.getValue(id).size.toLong(),
                    "application/zip")
                val url = chapter?.let {
                    "https://content.litres.ru/download_book?art_id=$id&file_id=$it&mimetype=application%2Fzip&fname=fixture.zip"
                        .toHttpUrl()
                }
                FoundationAudioResult(session, listOf(entry), url)
            }
            val transfer = LitresAudioFileTransfer(cache, network)
            val fetcher = LitresChapterFetcher { job, id, chapter, grant, name, key, report ->
                transfer.fetch(job, id, chapter, grant, name, key, report)
            }
            val downloader = LitresAudioDownloader(LitresAudioChapters(cache, resolver, fetcher), storage, cache,
                mp3Native = false)
            val catalog = object : BookProvider {
                override val id = "litres"
                override val downloadKinds = setOf(BookKind.AUDIO)
                override val supportsAudioSourceVariants = true
                override fun acceptsAudioSourceVariant(id: String) = id == ZIP
                override suspend fun audioSourceVariants(bookId: String) =
                    listOf(AudioSourceVariant(ZIP, 1, archives.getValue(bookId).size.toLong()))
                override suspend fun search(query: String, cursor: String?) = SearchPage(emptyList())
                override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
            }
            val modules = ProviderModuleRegistry(listOf(ProviderModule(catalog, transfer = downloader)))
            val queue = DownloadQueue(dao, mapOf(catalog.id to DownloadHandler { job, report ->
                modules.download(job.toProviderDownloadRequest(), null) { event ->
                    report(event)
                    afterProgress(event)
                }
            }), deleteOutput = storage::deleteSavedOutput, clearPartial = { cache.clear(it) },
                readPartial = { 0L to null }, publicationJournal = journal, providers = modules.catalogs)
            val book = BookReference("litres", "10", "BookFetch ZIP " + UUID.randomUUID(), kind = BookKind.AUDIO)
            verify(catalog, queue, dao, book, cache, rawZip)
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

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private companion object { const val ZIP = "zip_with_mp3" }

    private fun media(index: Int) = instrumentation.context.assets.open("m4b-chapters/0$index.mp3")
        .use { it.readBytes() }

    private fun tag(root: File, index: Int, title: String): ByteArray {
        val input = File(root, "fixture-$index.mp3").apply { writeBytes(media(index)) }
        val output = File(root, "titled-$index.mp3")
        assertTrue(AudioTags.write(input, output, AudioTags.fields(JSONObject(), title, 1, 1)) {})
        return output.readBytes()
    }

    private fun writeZip(target: File, payload: List<ByteArray>,
        names: List<String> = payload.indices.map { "book_0${it + 1}.mp3" }) {
        ZipOutputStream(target.outputStream()).use { zip ->
            for (index in payload.indices.reversed()) {
                zip.putNextEntry(ZipEntry("audio/${names[index]}"))
                zip.write(payload[index])
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("audio/sample.mp3"))
            zip.write(media(1))
            zip.closeEntry()
        }
    }

    private fun staged(archive: File, owner: String): LitresStagedAudio =
        LitresStagedAudio(listOf(archive), listOf("fixture"), owner, archive.length())

    private fun assertClean(archive: File) {
        assertEquals(setOf("01.zip", "plan.json"), archive.parentFile!!.list()!!.toSet())
    }

    private suspend fun fixture(verify: suspend (File, File, ProviderDownloadRequest, AudioChapterCache, String) -> Unit) {
        val root = File(instrumentation.targetContext.cacheDir, "zip-mp3-" + UUID.randomUUID()).apply { check(mkdir()) }
        val cache = AudioChapterCache(File(root, "cache"))
        val owner = "a".repeat(64)
        val id = UUID.randomUUID().toString()
        try {
            cache.prepare(id, owner, 1)
            val archive = File(cache.partialFile(id).parentFile, "01.zip")
            val output = AudioSelection.fromJson(AudioSelection(
                AudioTarget(AudioCodec.AAC, AudioContainer.M4B, AudioLayout.BOOK, 128000)).toJson())
            val job = ProviderDownloadRequest(id = id, providerId = "litres", bookId = "10", title = "Fixture",
                bookKind = BookKind.AUDIO, exportAuthorized = true, coverUrl = null, bytesDownloaded = 0,
                chaptersDone = null, chaptersTotal = null, audioQuality = "zip_with_mp3", mergeAudio = false,
                audioContainer = null, audioEncoding = null, comicFormat = null, audioOutput = output)
            verify(root, archive, job, cache, owner)
        } finally {
            root.deleteRecursively()
        }
    }
}
