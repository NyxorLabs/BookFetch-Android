package ru.nyxor.bookfetch

import android.provider.MediaStore
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class LitresId3QueueTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val variant = "standard_quality_mp3"
    private val input = instrumentation.context.assets.open("id3-chapters.mp3").use { it.readBytes() }
    private val ordinary = AudioSelection(AudioSaveMode.MP3_CHAPTERS, Mp3Encoding.CBR96)
    private val split = ordinary.copy(splitId3 = true)

    private fun choose(catalog: BookProvider, book: BookReference, profile: AudioProfile, multiple: Boolean = false): AudioSelection {
        val result = AtomicReference<Pair<String, AudioSelection>>()
        compose.setContent {
            MaterialTheme {
                AudioSourceExportDialog(catalog, book, AppSettings(audioProfiles = listOf(profile)),
                    AudioProfileChoice(profile.id, profile.selection), onClose = {},
                    onConfirm = { id, output -> result.set(id to output) })
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("audio-source-confirm").fetchSemanticsNodes()
                .any { !it.config.contains(SemanticsProperties.Disabled) }
        }
        compose.onNodeWithTag("audio-source-$variant").assertIsSelected()
        val confirm = compose.onNodeWithTag("audio-source-confirm")
        confirm.performClick()
        assertEquals(variant to ordinary, result.get())
        compose.onNodeWithText(profile.name).performScrollTo().performClick()
        val label = context.getString(R.string.audio_id3_chapters)
        if (multiple) {
            compose.onAllNodesWithText(label, substring = true).assertCountEquals(0)
            return result.get().second
        }
        val rate = context.getString(R.string.audio_cbr_value, 96)
        compose.onNodeWithText(context.getString(R.string.audio_source_custom_output, profile.name, "$label · $rate"))
            .performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.audio_id3_chapters_note)).assertExists()
        confirm.performClick()
        assertEquals(variant to split, result.get())
        return result.get().second
    }

    private fun published(title: String) = context.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
        arrayOf("%/$title%/"), null)!!.use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }.sorted()
    }

    private suspend fun finish(queue: DownloadQueue) = withTimeout(30_000) { queue.runUntilIdle() }

    @Test fun explicitId3ChaptersKeepSnapshotAcrossCancelEditAndRetry() = runBlocking {
        val settings = SettingsRepository(context)
        val id = UUID.randomUUID().toString()
        val profile = AudioProfile(id, "Fixture ${id.take(8)}", ordinary)
        suspend fun stored() = settings.settings.first().audioProfiles.single { it.id == id }
        val ready = CompletableDeferred<Unit>()
        val grants = AtomicInteger()
        val names = listOf("01.mp3", "02.mp3", "03.mp3")
        settings.upsertAudioProfile(profile)
        try {
            withSingleAudioQueue(variant, "mp3", "audio/mpeg", afterProgress = { event ->
                if (event.stage == "audio_metadata" && event.currentChapter == 3 && ready.complete(Unit))
                    awaitCancellation()
            }, grantAllowed = { grants.incrementAndGet(); true }, createSources = { mapOf("10" to input) }) {
                    catalog, queue, dao, book, cache ->
                val selected = choose(catalog, book, stored())
                assertTrue(queue.enqueue(book, true, audioOutput = selected, audioSourceVariant = variant))
                val queued = dao.observeAll().first().single()
                assertEquals(split, queued.audioOutput())
                val work = requireNotNull(cache.partialFile(queued.id).parentFile)
                coroutineScope {
                    val worker = launch(Dispatchers.IO) { finish(queue) }
                    withTimeout(30_000) { ready.await() }
                    assertTrue(QueueStates.canCancel(requireNotNull(dao.find(queued.id))))
                    assertEquals(names, File(work, "merged").list()?.sorted())
                    assertEquals(names.take(2), File(work, "tagged").list()?.sorted())
                    assertTrue(published(book.title).isEmpty())
                    queue.cancel(queued.id)
                    withTimeout(30_000) { worker.join() }
                }
                val canceled = requireNotNull(dao.find(queued.id))
                assertEquals(QueueStates.CANCELED, canceled.state)
                assertNull(canceled.outputUri)
                assertFalse(work.exists())
                assertTrue(published(book.title).isEmpty())
                settings.upsertAudioProfile(profile.copy(selection = ordinary.copy(encoding = Mp3Encoding.CBR64)))
                assertEquals(Mp3Encoding.CBR64, stored().selection.encoding)
                queue.retry(queued.id, exportAuthorized = true)
                val retry = requireNotNull(dao.find(queued.id)).toProviderDownloadRequest()
                assertEquals(split, retry.audioOutput)
                assertEquals("cbr96", retry.audioEncoding)
                finish(queue)
                val saved = dao.observeAll().first().single()
                assertEquals(saved.errorCode, QueueStates.COMPLETED, saved.state)
                assertEquals(queued.id, saved.id)
                assertEquals(queued.audioSnapshot, saved.audioSnapshot)
                assertFalse(work.exists())
                val files = SavedBookAccess.inspect(context, saved).files
                assertEquals(names, files.map { it.name })
                val evidence = File(context.filesDir, "queue-split-id3").apply { check(isDirectory || mkdir()) }
                File(evidence, "book.mp3").writeBytes(input)
                for (member in files) {
                    assertEquals("media", member.uri.authority)
                    assertEquals("audio/mpeg", member.mime)
                    assertEquals(member.mime, context.contentResolver.getType(member.uri))
                    context.contentResolver.query(member.uri, arrayOf(MediaStore.MediaColumns.IS_PENDING,
                        MediaStore.MediaColumns.MIME_TYPE), null, null, null)!!.use { row ->
                        assertTrue(row.moveToFirst())
                        assertEquals(0, row.getInt(0))
                        assertEquals(member.mime, row.getString(1))
                    }
                    context.contentResolver.openInputStream(member.uri)!!.use { stream ->
                        File(evidence, member.name).outputStream().use { stream.copyTo(it) }
                    }
                }
                assertFalse(queue.enqueue(book, true, audioOutput = selected, audioSourceVariant = variant))
                queue.retry(saved.id, exportAuthorized = true)
                finish(queue)
                assertEquals(2, grants.get())
                assertEquals(saved.outputUri, dao.observeAll().first().single().outputUri)
                assertEquals(names + "metadata.json", published(book.title))
            }
        } finally { settings.deleteAudioProfile(id) }
    }

    @Test fun invalidId3AllowsOriginalWholeAndOrdinaryChapter() = runBlocking {
        val toc = input.toString(Charsets.ISO_8859_1).indexOf("CTOC")
        check(toc > 0)
        fun frames(bytes: ByteArray): ByteArray {
            val offset = 10 + (6..9).fold(0) { n, i -> n * 128 + (bytes[i].toInt() and 127) }
            return bytes.copyOfRange(offset, bytes.size)
        }
        val missing = frames(input)
        withSingleAudioQueue(variant, "mp3", "audio/mpeg", grantAllowed = { it != "13" }, createSources = {
            mapOf("10" to missing, "11" to input.clone().apply { this[toc + 14] = 2 },
                "12" to input.clone().apply { this[toc + 15] = 4 }, "13" to input, "14" to ByteArray(input.size))
        }) { catalog, queue, dao, book, cache ->
            for (id in listOf("10", "11", "12", "13", "14")) {
                val bad = book.copy(id = id, title = book.title + " " + id)
                assertTrue(queue.enqueue(bad, true, audioOutput = split, audioSourceVariant = variant))
                finish(queue)
                val failed = requireNotNull(dao.findBook("litres", id))
                assertEquals(QueueStates.FAILED, failed.state)
                assertEquals(when (id) {
                    "13" -> "audio_link"
                    "14" -> "audio_invalid"
                    else -> "audio_id3_chapters_invalid"
                }, failed.errorCode)
                assertNull(failed.outputUri)
                assertTrue(published(bad.title).isEmpty())
                if (id != "14") assertFalse(cache.partialFile(failed.id).parentFile!!.exists())
                if (id == "10") {
                    compose.setContent { MaterialTheme { DownloadJobSummary(failed, queueCard = true) } }
                    compose.onNodeWithText(context.getString(R.string.audio_id3_chapters_invalid)).assertExists()
                    assertTrue(DownloadVariant.canChooseAnother(catalog, bad))
                    for (choice in listOf(AudioSelection(), AudioSelection(AudioSaveMode.MP3_BOOK, Mp3Encoding.VBR4), ordinary)) {
                        assertTrue(queue.enqueue(bad, true, audioOutput = choice, audioSourceVariant = variant))
                        finish(queue)
                        val saved = dao.observeAll().first().single { it.bookId == id && it.audioOutput() == choice }
                        assertEquals(saved.errorCode, QueueStates.COMPLETED, saved.state)
                        val member = SavedBookAccess.inspect(context, saved).files.single()
                        assertEquals("01.mp3", member.name)
                        if (choice == AudioSelection()) {
                            val actual = context.contentResolver.openInputStream(member.uri)!!.use { it.readBytes() }
                            assertArrayEquals(missing, frames(actual))
                        }
                    }
                }
            }
        }
    }

    @Test fun multipleMp3InputsKeepTheirOwnChaptersAndRejectId3Request() = runBlocking {
        val grants = AtomicInteger()
        withSingleAudioQueue(variant, "mp3", "audio/mpeg", fileCount = 2,
            grantAllowed = { grants.incrementAndGet(); true }, createSources = { mapOf("10" to input) }) {
                catalog, queue, dao, book, _ ->
            val selected = choose(catalog, book, AudioProfile("fixture", "Fixture 96", ordinary), multiple = true)
            assertTrue(queue.enqueue(book, true, audioOutput = split, audioSourceVariant = variant))
            finish(queue)
            assertEquals("audio_transcode_unsupported", dao.observeAll().first().single().errorCode)
            assertEquals(0, grants.get())
            assertTrue(published(book.title).isEmpty())
            assertTrue(queue.enqueue(book, true, audioOutput = selected, audioSourceVariant = variant))
            finish(queue)
            val saved = dao.observeAll().first().single { it.audioOutput() == ordinary }
            assertEquals(saved.errorCode, QueueStates.COMPLETED, saved.state)
            assertEquals(2, grants.get())
            assertEquals(listOf("01.mp3", "02.mp3"), SavedBookAccess.inspect(context, saved).files.map { it.name })
        }
    }
}
