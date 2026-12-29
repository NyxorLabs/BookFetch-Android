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
    private val names = listOf("01.mp3", "02.mp3", "03.mp3")

    private suspend fun source(root: File) = syntheticM4b(root, UUID.randomUUID().toString(),
        AudioProfileProcessor(AudioChapterCache(File(root, "fixture")), BuildConfig.MP3_NATIVE),
        listOf("Увертюра", "Second chapter", "Финал")).readBytes()

    private fun choose(catalog: BookProvider, book: BookReference): AudioSelection {
        val result = AtomicReference<Pair<String, AudioSelection>>()
        val profile = AudioProfile("split128", "Fixture 128", split)
        compose.setContent {
            MaterialTheme {
                AudioSourceExportDialog(catalog, book, AppSettings(audioProfiles = listOf(profile)),
                    AudioProfileChoice(profile.id, split), onClose = {},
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
        val output = context.getString(R.string.audio_source_m4b_chapters, context.getString(R.string.audio_cbr_value, 128))
        compose.onNodeWithText(context.getString(R.string.audio_source_custom_output, profile.name, output))
            .performClick()
        compose.onNodeWithText(context.getString(R.string.audio_source_m4b_chapters_note)).assertExists()
        compose.onNodeWithTag("audio-source-confirm").performClick()
        assertEquals(variant to split, result.get())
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
        val ready = CompletableDeferred<Unit>()
        lateinit var input: ByteArray
        withSingleAudioQueue(variant, "m4b", "audio/m4b", afterProgress = { event ->
            // The final save is deliberately non-cancellable. Stop with two tracks retagged.
            if (event.stage == "audio_metadata" && event.currentChapter == 3 && ready.complete(Unit))
                awaitCancellation()
        }, createSources = { root ->
            input = source(root)
            mapOf("10" to input)
        }) { catalog, queue, dao, book, cache ->
            val selected = choose(catalog, book)
            assertTrue(queue.enqueue(book, true, audioOutput = selected, audioSourceVariant = variant))
            val queued = dao.observeAll().first().single()
            assertEquals(split, queued.audioOutput())
            assertFalse(queued.mergeAudio)
            assertEquals("cbr128", queued.audioEncoding)
            val work = requireNotNull(cache.partialFile(queued.id).parentFile)
            coroutineScope {
                val worker = launch(Dispatchers.IO) { finish(queue) }
                withTimeout(30_000) { ready.await() }
                assertTrue(QueueStates.canCancel(requireNotNull(dao.find(queued.id))))
                assertEquals(names, File(work, "merged").list()?.sorted())
                assertEquals(names.take(2), File(work, "tagged").list()?.sorted())
                queue.cancel(queued.id)
                withTimeout(30_000) { worker.join() }
            }
            val canceled = requireNotNull(dao.find(queued.id))
            assertEquals(QueueStates.CANCELED, canceled.state)
            assertNull(canceled.outputUri)
            assertFalse(work.exists())
            assertTrue(published(book.title).isEmpty())
            queue.retry(queued.id, exportAuthorized = true)
            finish(queue)
            val saved = dao.observeAll().first().single()
            assertEquals(saved.errorCode, QueueStates.COMPLETED, saved.state)
            assertEquals(queued.id, saved.id)
            assertEquals(queued.audioSnapshot, saved.audioSnapshot)
            assertFalse(work.exists())
            val files = SavedBookAccess.inspect(context, saved).files
            assertEquals(names, files.map { it.name })
            val evidence = File(context.filesDir, "queue-split-m4b").apply { check(isDirectory || mkdir()) }
            File(evidence, "book.m4b").writeBytes(input)
            files.forEach { member ->
                assertEquals("audio/mpeg", member.mime)
                assertEquals(member.mime, context.contentResolver.getType(member.uri))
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
                assertTrue(queue.enqueue(bad, true, audioOutput = split, audioSourceVariant = variant))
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
                    for (choice in listOf(AudioSelection(AudioSaveMode.M4B),
                        AudioSelection(AudioSaveMode.MP3_BOOK, Mp3Encoding.VBR4))) {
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
