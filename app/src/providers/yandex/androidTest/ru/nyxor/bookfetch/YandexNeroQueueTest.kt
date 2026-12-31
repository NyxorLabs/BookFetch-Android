// The synthetic transport is supplied only by the instrumentation APK.
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package ru.nyxor.bookfetch

import android.provider.MediaStore
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class YandexNeroQueueTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val input = instrumentation.context.assets.open("nero-chapters.m4a").use { it.readBytes() }
    private val resolver = context.contentResolver
    private val requests = AtomicInteger()
    private val files = AtomicInteger()
    private val title = "Nero " + UUID.randomUUID()
    private val ordinary = AudioSelection(AudioSaveMode.MP3_CHAPTERS, Mp3Encoding.CBR96)
    private val titles = listOf("Увертюра", "Second chapter", "Финал")
    private fun book(uid: String) = BookReference("yandex", "AudioBook:$uid", "$title $uid", kind = BookKind.AUDIO)

    // Intercept before DNS. The actual metadata parser, access policy, quality choice,
    // cache, media validation and publication run unchanged.
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        val path = req.url.pathSegments
        val body = if (req.url.host == AudioExport.API_HOST) {
            assertEquals("synthetic", req.header("auth-token"))
            val uid = path[3]
            val data = if (path.last() == "playlists.json") {
                val tracks = JSONArray()
                repeat(if (uid == "multiple") 2 else 1) { index ->
                    val offline = JSONObject()
                    for (tier in listOf("min", "max")) {
                        val ext = if (uid == "wrong") "mp3" else "m4a"
                        offline.put(tier + "_bit_rate", JSONObject().put("url",
                            "https://audio.example.org/$uid/$tier/$index.$ext"))
                    }
                    tracks.put(JSONObject().put("number", index + 1).put("title", "Source").put("offline", offline))
                }
                JSONObject().put("tracks", tracks)
            } else {
                requests.incrementAndGet()
                JSONObject().put("audiobook", JSONObject().put("uuid", uid).put("title", "Nero book")
                    .put("authors", "Test Author").put("can_be_listened", uid != "denied")
                    .put("drm", uid == "protected"))
            }
            data.toString().toResponseBody("application/json".toMediaType())
        } else {
            assertEquals("audio.example.org", req.url.host)
            assertNull(req.header("auth-token"))
            assertEquals("min", path[1])
            files.incrementAndGet()
            val chpl = input.toString(Charsets.ISO_8859_1).lastIndexOf("chpl")
            val bytes = when (path.first()) {
                "missing" -> input.clone().apply { "free".toByteArray().copyInto(this, chpl) }
                "broken" -> input.clone().apply { this[chpl + 12] = 4 }
                "disguised" -> instrumentation.context.assets.open("id3-chapters.mp3").use { it.readBytes() }
                else -> input
            }
            bytes.toResponseBody("audio/mp4".toMediaType())
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
    }.build()

    private suspend fun fixture(after: suspend (EpubProgress) -> Unit = {},
        block: suspend (DownloadQueue, DownloadDao, AudioChapterCache) -> Unit) {
        val root = File(context.cacheDir, title).apply { check(mkdir()) }
        val cache = AudioChapterCache(File(root, "chapters"))
        val journal = PublicationJournal(File(root, "receipts"))
        val storage = DownloadStorage(context, SettingsRepository(context), journal)
        val db = Room.inMemoryDatabaseBuilder(context, BookFetchDatabase::class.java).build()
        val dao = db.downloads()
        try {
            val catalog = YandexCatalogProvider(http)
            assertTrue(catalog.supportsNeroChapterExport && BuildConfig.MP3_NATIVE)
            val downloader = YandexAudioDownloader(context, { "synthetic" }, storage, cache, BuildConfig.MP3_NATIVE, http)
            val modules = ProviderModuleRegistry(listOf(ProviderModule(catalog, transfer = ProviderTransfer { job, folder, progress ->
                downloader.download(job, folder, progress)
            })))
            val queue = DownloadQueue(dao, mapOf(catalog.id to DownloadHandler { row, report ->
                val snapshot = ExportJobSnapshot.decode(requireNotNull(row.exportSnapshot))
                storage.withExportSnapshot(row.id, snapshot) {
                    modules.download(row.toProviderDownloadRequest(), snapshot.root) {
                        report(it)
                        after(it)
                    }
                }
            }), deleteOutput = storage::deleteSavedOutput, clearPartial = { cache.clear(it) },
                readPartial = { 0L to null }, publicationJournal = journal, providers = modules.catalogs,
                captureExportSnapshot = { book ->
                    ExportJobSnapshot(null, ExportRule(custom = true, folders = "{title}",
                        chapterName = "{chapter_number} - {chapter_title}"), mapOf("title" to book.title)).encode()
                })
            block(queue, dao, cache)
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

    private fun choose(book: BookReference, profile: AudioProfile): Pair<AudioSelection, AudioQuality> {
        val result = AtomicReference<Pair<AudioSelection, AudioQuality>>()
        compose.setContent {
            MaterialTheme {
                SingleAudioExportDialog(book, listOf(profile), AudioProfileChoice(AudioProfiles.DEFAULT, AudioSelection()),
                    AudioQuality.MAX, emptyList(), {}) { output, quality -> result.set(output to quality) }
            }
        }
        val confirm = compose.onNodeWithTag("export-confirm")
        confirm.performClick()
        assertEquals(AudioSelection() to AudioQuality.MAX, result.get())
        compose.onNodeWithText(context.getString(R.string.audio_nero_note)).assertExists()
        compose.onNodeWithText(context.getString(R.string.audio_quality_min)).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.audio_profile_original)).performScrollTo().performClick()
        val value = profile.selection
        val label = value.m4aChapterBitrate?.let { context.getString(R.string.audio_nero_m4a, it / 1000) }
            ?: context.getString(R.string.audio_nero_mp3) + " · " + with(value.encoding) {
                if (vbr < 0) context.getString(R.string.audio_cbr_value, kbps) else context.getString(R.string.audio_vbr_value, vbr)
            }
        compose.onNodeWithText(context.getString(R.string.audio_source_custom_output, profile.name, label))
            .performScrollTo().performClick()
        confirm.performClick()
        assertEquals(value.copy(splitNero = true).forJob() to AudioQuality.MIN, result.get())
        return result.get()
    }

    @Suppress("DEPRECATION")
    private fun published(book: BookReference): List<String> = resolver.query(
        MediaStore.setIncludePending(MediaStore.Downloads.EXTERNAL_CONTENT_URI),
        arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_PENDING),
        "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("%/${book.title}%/"), null)!!.use { rows ->
        buildList {
            while (rows.moveToNext()) {
                assertEquals(0, rows.getInt(1))
                add(rows.getString(0))
            }
        }.sorted()
    }

    @Test fun cbrRetry() = runBlocking { retry(ordinary) }
    @Test fun vbrRetry() = runBlocking { retry(ordinary.copy(encoding = Mp3Encoding.VBR4)) }
    @Test fun aac64Retry() = runBlocking { retry(AudioSelection(AudioProfiles.m4aChapterTargets[0])) }
    @Test fun aac96Retry() = runBlocking { retry(AudioSelection(AudioProfiles.m4aChapterTargets[1])) }
    @Test fun aac128Retry() = runBlocking { retry(AudioSelection(AudioProfiles.m4aChapterTargets[2])) }

    private suspend fun retry(output: AudioSelection) {
        val ready = CompletableDeferred<Unit>()
        val book = book("valid")
        val settings = SettingsRepository(context)
        val profile = AudioProfile(UUID.randomUUID().toString(), "Fixture", output)
        suspend fun stored() = settings.settings.first().audioProfiles.single { it.id == profile.id }
        settings.upsertAudioProfile(profile)
        try {
            fixture(after = {
                if (it.stage == "audio_metadata" && it.currentChapter == 3 && ready.complete(Unit)) awaitCancellation()
            }) { queue, dao, cache ->
                val (selection, quality) = choose(book, stored())
                assertTrue(queue.enqueue(book, true, quality, selection))
                val row = dao.observeAll().first().single()
                assertEquals(selection, row.audioOutput())
                assertEquals("min", row.audioQuality)
                val work = requireNotNull(cache.partialFile(row.id).parentFile)
                coroutineScope {
                    val worker = launch(Dispatchers.IO) { queue.runUntilIdle() }
                    withTimeout(60_000) { ready.await() }
                    assertEquals(3, File(work, "merged").list()!!.size)
                    assertTrue(published(book).isEmpty())
                    queue.cancel(row.id)
                    withTimeout(30_000) { worker.join() }
                }
                val canceled = requireNotNull(dao.find(row.id))
                assertEquals(QueueStates.CANCELED, canceled.state)
                assertNull(canceled.outputUri)
                assertFalse(work.exists())
                assertTrue(published(book).isEmpty())
                val edited = if (output == ordinary) ordinary.copy(encoding = Mp3Encoding.CBR64) else ordinary
                settings.upsertAudioProfile(profile.copy(selection = edited))
                assertEquals(edited, stored().selection)
                queue.retry(row.id, true)
                val retried = requireNotNull(dao.find(row.id))
                assertEquals(row.audioSnapshot, retried.audioSnapshot)
                assertEquals(row.exportSnapshot, retried.exportSnapshot)
                assertEquals(selection, retried.toProviderDownloadRequest().audioOutput)
                withTimeout(60_000) { queue.runUntilIdle() }
                val saved = dao.observeAll().first().single()
                assertEquals(saved.errorCode, QueueStates.COMPLETED, saved.state)
                assertEquals(row.id, saved.id)
                assertFalse(work.exists())
                val ext = if (output.m4aChapterBitrate == null) "mp3" else "m4a"
                val mime = if (ext == "mp3") "audio/mpeg" else "audio/mp4"
                val names = titles.mapIndexed { i, name -> "0${i + 1} - $name.$ext" }
                val members = SavedBookAccess.inspect(context, saved).files
                assertEquals(names, members.map { it.name })
                val mode = output.m4aChapterBitrate?.let { "aac$it" } ?: output.encoding.stored
                val evidence = File(context.filesDir, "yandex-nero/$mode").apply { check(mkdirs() || isDirectory) }
                File(evidence.parentFile, "book.m4a").writeBytes(input)
                for (member in members) {
                    assertEquals("media", member.uri.authority)
                    assertEquals(mime, member.mime)
                    assertEquals(mime, resolver.getType(member.uri))
                    resolver.query(member.uri, arrayOf(MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.IS_PENDING),
                        null, null, null)!!.use {
                        assertTrue(it.moveToFirst())
                        assertEquals(mime, it.getString(0))
                        assertEquals(0, it.getInt(1))
                    }
                    resolver.openInputStream(member.uri)!!.use { stream ->
                        File(evidence, member.name).outputStream().use { stream.copyTo(it) }
                    }
                }
                assertFalse(queue.enqueue(book, true, quality, selection))
                queue.retry(saved.id, true)
                queue.runUntilIdle()
                assertEquals(2, requests.get())
                assertEquals(2, files.get())
                assertEquals(saved.outputUri, dao.observeAll().first().single().outputUri)
                assertEquals(names + "metadata.json", published(book))
            }
        } finally { settings.deleteAudioProfile(profile.id) }
    }

    @Test fun invalidInputsNeverPublish() = runBlocking {
        fixture { queue, dao, cache ->
            for ((uid, error) in mapOf("missing" to "audio_chapters_missing_or_invalid",
                "broken" to "audio_chapters_missing_or_invalid", "multiple" to "audio_nero_source",
                "wrong" to "audio_nero_source", "denied" to "denied", "protected" to "protected",
                "disguised" to "audio_invalid")) {
                val book = book(uid)
                val output = if (uid == "missing") ordinary.copy(splitNero = true)
                    else AudioSelection(AudioProfiles.m4aChapterTargets.first(), splitNero = true)
                assertTrue(queue.enqueue(book, true, AudioQuality.MIN, output))
                queue.runUntilIdle()
                val row = requireNotNull(dao.findBook("yandex", book.id))
                assertEquals(uid, QueueStates.FAILED, row.state)
                assertEquals(uid, error, row.errorCode)
                assertNull(row.outputUri)
                assertTrue(published(book).isEmpty())
                assertFalse(File(cache.partialFile(row.id).parentFile, "merged").exists())
                if (uid == "missing") {
                    compose.setContent { MaterialTheme { DownloadJobSummary(row, queueCard = true) } }
                    compose.onNodeWithText(context.getString(R.string.audio_nero_invalid)).assertExists()
                }
            }
            assertEquals(3, files.get())
        }
    }

    @Test fun ordinaryFilesKeepTheirLayout() = runBlocking {
        fixture { queue, dao, _ ->
            for ((uid, output) in listOf("source" to AudioSelection(), "chapters" to ordinary,
                "whole" to AudioSelection(AudioSaveMode.MP3_BOOK), "multiple" to ordinary)) {
                val book = book(uid)
                assertTrue(queue.enqueue(book, true, AudioQuality.MIN, output))
                queue.runUntilIdle()
                val row = requireNotNull(dao.findBook("yandex", book.id))
                assertEquals(row.errorCode, QueueStates.COMPLETED, row.state)
                val members = SavedBookAccess.inspect(context, row).files
                assertEquals(if (uid == "multiple") 2 else 1, members.size)
                assertTrue(members.all { it.name.endsWith(if (uid == "source") ".m4a" else ".mp3") })
            }
        }
    }
}
