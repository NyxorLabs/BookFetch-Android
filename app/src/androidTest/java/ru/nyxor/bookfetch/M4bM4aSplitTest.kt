package ru.nyxor.bookfetch

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class M4bM4aSplitTest {
    @Test fun splitAacChaptersFromSnapshotAndDiscardIncompleteSets() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val work = File(context.cacheDir, id).apply { check(mkdir()) }
        val processor = AudioProfileProcessor(AudioChapterCache(File(work, "cache")), mp3Native = false)
        val titles = listOf("Увертюра", "Second chapter", "Финал")
        val dir = File(work, "split")
        fun snapshot(rate: Int?) = AudioSelection.fromJson(AudioSelection(
            AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.CHAPTERS, rate)).toJson())
        suspend fun split(book: File, selection: AudioSelection = snapshot(96000),
            progress: suspend (EpubProgress) -> Unit = {}) =
            processor.process(id, "fixture", listOf(book), listOf(book.name), selection, dir,
                progress, { _, _ -> error("unexpected MP3 validation") })
        try {
            val book = syntheticM4b(work, id, processor, titles)
            val original = book.readBytes()
            val type = original.toString(Charsets.ISO_8859_1).lastIndexOf("chpl")
            check(type > 0)
            val second = type + 13 + 9 + titles.first().toByteArray().size
            val invalid = File(work, "invalid.m4b")
            for (mutate in listOf<(ByteBuffer) -> Unit>(
                { it.putInt(type, 0x66726565) }, { it.put(type + 4, 2) },
                { it.putLong(second, 0) }, { it.putLong(second, 10) },
                { it.putLong(second + 9 + titles[1].toByteArray().size, 90000000) }
            )) {
                val data = ByteBuffer.wrap(original.clone())
                mutate(data)
                invalid.writeBytes(data.array())
                try {
                    split(invalid)
                    fail("Accepted untrusted chapters")
                } catch (e: EpubFailure) { assertEquals("audio_chapters_missing_or_invalid", e.code) }
                assertFalse(dir.exists())
            }
            for (rate in listOf(null, Int.MAX_VALUE)) {
                try {
                    split(book, snapshot(rate))
                    fail("Accepted missing or unsupported AAC bitrate")
                } catch (e: EpubFailure) { assertEquals("audio_transcode_unsupported", e.code) }
                assertFalse(dir.exists())
            }
            for (cancel in listOf(false, true)) {
                var visited = false
                try {
                    split(book) { event ->
                        if (!visited && event.chaptersDone == 1) {
                            assertTrue(File(dir, "01.m4a").length() > 0)
                            visited = true
                            if (cancel) throw CancellationException("fixture")
                            throw EpubFailure("audio_metadata")
                        }
                    }
                    fail("Partial book returned")
                } catch (e: CancellationException) { assertTrue(cancel) }
                catch (e: EpubFailure) { assertFalse(cancel); assertEquals("audio_metadata", e.code) }
                assertTrue(visited)
                assertFalse(dir.exists())
            }
            val lowRateBytes = split(book, snapshot(64000)).files.map { it.length() }
            assertTrue(dir.deleteRecursively())
            val result = split(book)
            assertTrue(result.files.zip(lowRateBytes).all { (file, low) -> file.length() > low * 1.25 })
            assertFalse(result.merged)
            assertEquals(titles, result.chapterTitles)
            assertEquals(listOf("01.m4a", "02.m4a", "03.m4a"), result.files.map { it.name })
            assertEquals(result.files.toSet(), dir.listFiles()!!.toSet())
            assertArrayEquals(original, book.readBytes())
            val evidence = File(context.filesDir, "split-m4a").apply { mkdirs() }
            book.copyTo(File(evidence, "book.m4b"), overwrite = true)
            result.files.forEach { it.copyTo(File(evidence, it.name), overwrite = true) }
        } finally { work.deleteRecursively() }
        Unit
    }
}
