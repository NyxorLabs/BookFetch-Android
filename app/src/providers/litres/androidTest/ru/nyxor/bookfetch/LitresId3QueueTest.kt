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
    private val aac = AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.CHAPTERS, 96000))

    private fun choose(catalog: BookProvider, book: BookReference, profile: AudioProfile, multiple: Boolean = false): AudioSelection {
        val m4a = profile.selection == aac
        val initial = if (m4a) AudioProfileChoice(AudioProfiles.DEFAULT, AudioSelection())
            else AudioProfileChoice(profile.id, profile.selection)
        val result = AtomicReference<Pair<String, AudioSelection>>()
        compose.setContent {
            MaterialTheme {
                AudioSourceExportDialog(catalog, book, AppSettings(audioProfiles = listOf(profile)),
                    initial, onClose = {},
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
        assertEquals(variant to initial.selection, result.get())
        val initialLabel = if (m4a) context.getString(R.string.audio_profile_original) else profile.name
        compose.onNodeWithText(initialLabel).performScrollTo().performClick()
        val label = if (m4a) context.getString(R.string.audio_id3_m4a_chapters, 96)
            else context.getString(R.string.audio_id3_chapters)
        if (multiple) {
            compose.onAllNodesWithText(label, substring = true).assertCountEquals(0)
            for (kbps in listOf(64, 96, 128))
                compose.onAllNodesWithText(context.getString(R.string.audio_id3_m4a_chapters, kbps),
                    substring = true).assertCountEquals(0)
            return result.get().second
        }
        val output = if (m4a) label else "$label · " + context.getString(R.string.audio_cbr_value, 96)
        compose.onNodeWithText(context.getString(R.string.audio_source_custom_output, profile.name, output))
            .performScrollTo().performClick()
        compose.onNodeWithText(context.getString(if (m4a) R.string.audio_id3_m4a_note
            else R.string.audio_id3_chapters_note)).assertExists()
        confirm.performClick()
        assertEquals(variant to profile.selection.copy(splitId3 = true), result.get())
        return result.get().second
    }

    private fun published(title: String) = context.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
        arrayOf("%/$title%/"), null)!!.use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }.sorted()
    }

    private suspend fun finish(queue: DownloadQueue) = withTimeout(30_000) { queue.runUntilIdle() }

    @Test fun explicitId3ChaptersKeepSnapshotAcrossCancelEditAndRetry() = runBlocking {
        checkRetry(ordinary)
    }

    @Test fun id3M4aRetainsBitrateAcrossCancelEditAndRetry() = runBlocking {
        checkRetry(aac)
    }

    private suspend fun checkRetry(selection: AudioSelection) {
        val m4a = selection == aac
        val expected = selection.copy(splitId3 = true)
        val settings = SettingsRepository(context)
        val id = UUID.randomUUID().toString()
        val profile = AudioProfile(id, "Fixture ${id.take(8)}", selection)
        suspend fun stored() = settings.settings.first().audioProfiles.single { it.id == id }
        val ready = CompletableDeferred<Unit>()
        val grants = AtomicInteger()
        val names = if (m4a) listOf("01.m4a", "02.m4a", "03.m4a") else listOf("01.mp3", "02.mp3", "03.mp3")
        settings.upsertAudioProfile(profile)
        try {
            withSingleAudioQueue(variant, "mp3", "audio/mpeg", afterProgress = { event ->
                val twoReady = if (m4a) event.chaptersDone == 2 else event.currentChapter == 3
                if (event.stage == "audio_metadata" && twoReady && ready.complete(Unit))
                    awaitCancellation()
            }, grantAllowed = { grants.incrementAndGet(); true }, createSources = { mapOf("10" to input) }) {
                    catalog, queue, dao, book, cache ->
                val selected = choose(catalog, book, stored())
                assertTrue(queue.enqueue(book, true, audioOutput = selected, audioSourceVariant = variant))
                val queued = dao.observeAll().first().single()
                assertEquals(expected, queued.audioOutput())
                assertFalse(queued.mergeAudio)
                assertEquals(if (m4a) "m4a" else "mp3", queued.audioContainer)
                val work = requireNotNull(cache.partialFile(queued.id).parentFile)
                coroutineScope {
                    val worker = launch(Dispatchers.IO) { finish(queue) }
                    withTimeout(30_000) { ready.await() }
                    assertTrue(QueueStates.canCancel(requireNotNull(dao.find(queued.id))))
                    assertEquals(if (m4a) names.take(2) else names, File(work, "merged").list()?.sorted())
                    if (!m4a) assertEquals(names.take(2), File(work, "tagged").list()?.sorted())
                    assertTrue(published(book.title).isEmpty())
                    queue.cancel(queued.id)
                    withTimeout(30_000) { worker.join() }
                }
                val canceled = requireNotNull(dao.find(queued.id))
                assertEquals(QueueStates.CANCELED, canceled.state)
                assertNull(canceled.outputUri)
                assertFalse(work.exists())
                assertTrue(published(book.title).isEmpty())
                val edited = if (m4a) AudioSelection(aac.target.copy(aacBitrateBps = 64000))
                    else ordinary.copy(encoding = Mp3Encoding.CBR64)
                settings.upsertAudioProfile(profile.copy(selection = edited))
                assertEquals(edited, stored().selection)
                queue.retry(queued.id, exportAuthorized = true)
                val retry = requireNotNull(dao.find(queued.id)).toProviderDownloadRequest()
                assertEquals(expected, retry.audioOutput)
                assertEquals(if (m4a) null else "cbr96", retry.audioEncoding)
                finish(queue)
                val saved = dao.observeAll().first().single()
                assertEquals(saved.errorCode, QueueStates.COMPLETED, saved.state)
                assertEquals(queued.id, saved.id)
                assertEquals(queued.audioSnapshot, saved.audioSnapshot)
                assertFalse(work.exists())
                val files = SavedBookAccess.inspect(context, saved).files
                assertEquals(names, files.map { it.name })
                val evidence = File(context.filesDir, if (m4a) "queue-split-id3-m4a" else "queue-split-id3").apply { check(isDirectory || mkdir()) }
                File(evidence, "book.mp3").writeBytes(input)
                for (member in files) {
                    assertEquals("media", member.uri.authority)
                    assertEquals(if (m4a) "audio/mp4" else "audio/mpeg", member.mime)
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
        checkInvalid(split)
    }

    @Test fun untrustedId3M4aRejectsBeforePublication() = runBlocking {
        checkInvalid(aac.copy(splitId3 = true))
    }

    private suspend fun checkInvalid(output: AudioSelection) {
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
                assertTrue(queue.enqueue(bad, true, audioOutput = output, audioSourceVariant = variant))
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
                    if (output.m4aChapterBitrate != null)
                        compose.onNodeWithText(context.getString(R.string.audio_id3_m4a_chapters, 96), substring = true).assertExists()
                    val alternatives = if (output.m4aChapterBitrate != null) listOf(AudioSelection())
                        else listOf(AudioSelection(), AudioSelection(AudioSaveMode.MP3_BOOK, Mp3Encoding.VBR4), ordinary)
                    for (choice in alternatives) {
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
            for (output in listOf(split, aac.copy(splitId3 = true))) {
                assertTrue(queue.enqueue(book, true, audioOutput = output, audioSourceVariant = variant))
                finish(queue)
                val failed = dao.observeAll().first().single { it.audioOutput() == output }
                assertEquals("audio_transcode_unsupported", failed.errorCode)
            }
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
