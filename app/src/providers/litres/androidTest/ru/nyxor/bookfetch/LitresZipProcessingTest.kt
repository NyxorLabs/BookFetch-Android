// Access the provider's internal staging bridge only from the test APK.
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package ru.nyxor.bookfetch

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.litres.LitresAudioProcessing
import ru.nyxor.bookfetch.provider.litres.LitresStagedAudio

class LitresZipProcessingTest {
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

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun media(index: Int) = instrumentation.context.assets.open("m4b-chapters/0$index.mp3")
        .use { it.readBytes() }

    private fun tag(root: File, index: Int, title: String): ByteArray {
        val input = File(root, "fixture-$index.mp3").apply { writeBytes(media(index)) }
        val output = File(root, "titled-$index.mp3")
        assertTrue(AudioTags.write(input, output, AudioTags.fields(JSONObject(), title, 1, 1)) {})
        return output.readBytes()
    }

    private fun writeZip(target: File, payload: List<ByteArray>) {
        ZipOutputStream(target.outputStream()).use { zip ->
            for (index in payload.indices.reversed()) {
                zip.putNextEntry(ZipEntry("audio/book_0${index + 1}.mp3"))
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
