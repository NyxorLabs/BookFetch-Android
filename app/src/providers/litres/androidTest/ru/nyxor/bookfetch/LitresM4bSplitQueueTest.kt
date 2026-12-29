package ru.nyxor.bookfetch

import android.provider.MediaStore
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class LitresM4bSplitQueueTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val variant = "mobile_version_mp4"
    private val split = AudioSelection(AudioSaveMode.MP3_CHAPTERS, Mp3Encoding.CBR128)
    private val aac = AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.CHAPTERS, 96000))

    private suspend fun source(root: File) = syntheticM4b(root, UUID.randomUUID().toString(),
        AudioProfileProcessor(AudioChapterCache(File(root, "fixture")), BuildConfig.MP3_NATIVE),
        listOf("Увертюра", "Second chapter", "Финал")).readBytes()

    private fun choose(catalog: BookProvider, book: BookReference, profile: AudioProfile): AudioSelection {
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
        compose.onNodeWithTag("audio-source-confirm").performClick()
        assertEquals(variant to AudioSelection(AudioSaveMode.M4B), result.get())
        compose.onNodeWithText(context.getString(R.string.audio_source_m4b_keep)).performScrollTo().performClick()
        val m4a = profile.selection == aac
        val output = if (m4a) context.getString(R.string.audio_m4a_chapters_bitrate, 96)
            else context.getString(R.string.audio_source_m4b_chapters, context.getString(R.string.audio_cbr_value, 128))
        compose.onNodeWithText(context.getString(R.string.audio_source_custom_output, profile.name, output))
            .performScrollTo().performClick()
        compose.onNodeWithText(context.getString(if (m4a) R.string.audio_m4a_chapters_note
            else R.string.audio_source_m4b_chapters_note)).assertExists()
        compose.onNodeWithTag("audio-source-confirm").performClick()
        assertEquals(variant to profile.selection, result.get())
        return result.get().second
    }

    private fun published(title: String): List<String> =
        context.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("%/$title%/"), null)!!.use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }.sorted()
        }

    private suspend fun finish(queue: DownloadQueue) = withTimeout(30_000) { queue.runUntilIdle() }

    @Test fun explicitSplitSurvivesCancelAndRetryWithoutDuplicates() = runBlocking {
        checkRetry(AudioProfile("split128", "Fixture 128", split)) {}
    }

    @Test fun m4aChaptersKeepSnapshotAcrossProfileEditAndRetry() = runBlocking {
        val settings = SettingsRepository(context)
        val id = UUID.randomUUID().toString()
        val profile = AudioProfile(id, "Fixture ${id.take(8)}", aac)
        suspend fun stored() = settings.settings.first().audioProfiles.single { it.id == id }
        settings.upsertAudioProfile(profile)
        try {
            checkRetry(stored()) {
                val edited = profile.copy(selection = AudioSelection(aac.target.copy(aacBitrateBps = 64000)))
                settings.upsertAudioProfile(edited)
                assertEquals(edited, stored())
            }
        } finally {
            settings.deleteAudioProfile(id)
        }
    }

    private suspend fun checkRetry(profile: AudioProfile, edit: suspend () -> Unit) {
        val m4a = profile.selection == aac
        val names = if (m4a) listOf("01.m4a", "02.m4a", "03.m4a") else listOf("01.mp3", "02.mp3", "03.mp3")
        val ready = CompletableDeferred<Unit>()
        lateinit var input: ByteArray
        withSingleAudioQueue(variant, "m4b", "audio/m4b", afterProgress = { event ->
            // Stop after two complete private files, before entering the non-cancellable save.
            val twoReady = if (m4a) event.chaptersDone == 2 else event.currentChapter == 3
            if (event.stage == "audio_metadata" && twoReady && ready.complete(Unit))
                awaitCancellation()
        }, createSources = { root ->
            input = source(root)
            mapOf("10" to input)
        }) { catalog, queue, dao, book, cache ->
            val selected = choose(catalog, book, profile)
            assertTrue(queue.enqueue(book, true, audioOutput = selected, audioSourceVariant = variant))
            val queued = dao.observeAll().first().single()
            assertEquals(profile.selection, queued.audioOutput())
            assertFalse(queued.mergeAudio)
            assertEquals(if (m4a) "m4a" else "mp3", queued.audioContainer)
            assertEquals(if (m4a) null else "cbr128", queued.audioEncoding)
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
            edit()
            queue.retry(queued.id, exportAuthorized = true)
            assertEquals(profile.selection, requireNotNull(dao.find(queued.id)).toProviderDownloadRequest().audioOutput)
            finish(queue)
            val saved = dao.observeAll().first().single()
            assertEquals(saved.errorCode, QueueStates.COMPLETED, saved.state)
            assertEquals(queued.id, saved.id)
            assertEquals(queued.audioSnapshot, saved.audioSnapshot)
            assertFalse(work.exists())
            val files = SavedBookAccess.inspect(context, saved).files
            assertEquals(names, files.map { it.name })
            val evidence = File(context.filesDir, if (m4a) "queue-split-m4a" else "queue-split-m4b").apply { check(isDirectory || mkdir()) }
            File(evidence, "book.m4b").writeBytes(input)
            files.forEach { member ->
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
            assertEquals(saved.outputUri, dao.observeAll().first().single().outputUri)
            assertEquals(names + "metadata.json", published(book.title))
        }
    }

    @Test fun invalidChaptersExplainFailureAndAllowWholeBook() = runBlocking {
        checkInvalid(split)
    }

    @Test fun untrustedM4aChaptersLeaveOriginalAvailable() = runBlocking {
        checkInvalid(aac)
    }

    private suspend fun checkInvalid(selection: AudioSelection) {
        lateinit var missing: ByteArray
        withSingleAudioQueue(variant, "m4b", "audio/m4b", createSources = { root ->
            val bytes = source(root)
            val type = bytes.toString(Charsets.ISO_8859_1).lastIndexOf("chpl")
            check(type > 0)
            missing = bytes.clone().apply { ByteBuffer.wrap(this).putInt(type, 0x66726565) }
            mapOf("10" to missing, "11" to bytes.clone().apply { this[type + 12] = 4 },
                "12" to bytes.clone().apply { this[type + 4] = 2 })
        }) { catalog, queue, dao, book, cache ->
            for (id in listOf("10", "11", "12")) {
                val bad = book.copy(id = id, title = book.title + " " + id)
                assertTrue(queue.enqueue(bad, true, audioOutput = selection, audioSourceVariant = variant))
                finish(queue)
                val failed = requireNotNull(dao.findBook("litres", id))
                assertEquals(QueueStates.FAILED, failed.state)
                assertEquals("audio_chapters_missing_or_invalid", failed.errorCode)
                assertNull(failed.outputUri)
                assertFalse(cache.partialFile(failed.id).parentFile!!.exists())
                assertTrue(published(bad.title).isEmpty())
                if (id == "10") {
                    compose.setContent { MaterialTheme { DownloadJobSummary(failed, queueCard = true) } }
                    compose.onNodeWithText(context.getString(R.string.audio_m4b_chapters_invalid)).assertExists()
                    assertTrue(DownloadVariant.canChooseAnother(catalog, bad))
                    val choices = mutableListOf(AudioSelection(AudioSaveMode.M4B))
                    if (BuildConfig.MP3_NATIVE) choices.add(AudioSelection(AudioSaveMode.MP3_BOOK, Mp3Encoding.VBR4))
                    for (choice in choices) {
                        assertTrue(queue.enqueue(bad, true, audioOutput = choice, audioSourceVariant = variant))
                        finish(queue)
                        val saved = dao.observeAll().first().single { it.bookId == id && it.audioOutput() == choice }
                        assertEquals(saved.errorCode, QueueStates.COMPLETED, saved.state)
                        val member = SavedBookAccess.inspect(context, saved).files.single()
                        if (choice.mode == AudioSaveMode.M4B) {
                            assertTrue(member.name.endsWith(".m4b"))
                            assertArrayEquals(missing, context.contentResolver.openInputStream(member.uri)!!.use { it.readBytes() })
                        } else assertEquals("01.mp3", member.name)
                    }
                }
            }
        }
    }
}
