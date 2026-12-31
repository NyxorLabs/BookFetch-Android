package ru.nyxor.bookfetch

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class Id3M4aSplitTest {
    @Test fun splitMp3IntoAacChaptersAndDiscardIncompleteSets() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val id = UUID.randomUUID().toString()
        val work = File(context.cacheDir, id).apply { check(mkdir()) }
        val processor = AudioProfileProcessor(AudioChapterCache(File(work, "cache")), mp3Native = false)
        val book = File(work, "book.mp3")
        val dir = File(work, "split")
        fun snapshot(rate: Int?) = AudioSelection.fromJson(AudioSelection(
            AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.CHAPTERS, rate)).toJson())
        val validate: (File, () -> Unit) -> Unit = { _, _ -> error("unexpected MP3 output") }
        suspend fun split(selection: AudioSelection = snapshot(96000), progress: suspend (EpubProgress) -> Unit = {}) =
            processor.process(id, "fixture", listOf(book), listOf(book.name), selection, dir, progress, validate)
        try {
            val original = instrumentation.context.assets.open("id3-chapters.mp3").use { it.readBytes() }
            val tag = original.toString(Charsets.ISO_8859_1)
            val toc = tag.indexOf("CTOC")
            val last = tag.lastIndexOf("CHAP")
            check(toc > 0 && last > toc)
            val audioStart = 10 + (6..9).fold(0) { n, i -> n * 128 + original[i].toInt() }
            val lastEnd = last + 10 + 4 + 4 // frame header, element ID, start
            assertEquals(3000, ByteBuffer.wrap(original).getInt(lastEnd))
            for (bad in listOf(original.copyOfRange(audioStart, original.size),
                original.clone().apply { this[toc + 14] = 2 }, // unordered
                original.clone().apply { this[toc + 15] = 4 }, // missing reference
                original.clone().apply { ByteBuffer.wrap(this).putInt(lastEnd - 4, 1695) }, // overlap
                original.clone().apply { ByteBuffer.wrap(this).putInt(lastEnd, 2850) },
                original.clone().apply { ByteBuffer.wrap(this).putInt(lastEnd, 3300) })) {
                book.writeBytes(bad)
                var completed = 0
                try {
                    split { if (it.stage == "audio_metadata") completed++ }
                    fail("Accepted untrusted ID3 chapters")
                } catch (e: EpubFailure) { assertEquals("audio_chapters_missing_or_invalid", e.code) }
                if (bad.size == original.size && ByteBuffer.wrap(bad).getInt(lastEnd) != 3000)
                    assertEquals(2, completed) // end mismatch is detected at decoder EOS
                assertFalse(dir.exists())
                assertArrayEquals(bad, book.readBytes())
            }
            book.writeBytes(original)
            for (rate in listOf(null, Int.MAX_VALUE)) {
                try {
                    split(snapshot(rate))
                    fail("Accepted missing or unsupported AAC bitrate")
                } catch (e: EpubFailure) { assertEquals("audio_transcode_unsupported", e.code) }
                assertFalse(dir.exists())
            }
            for (cancel in listOf(false, true)) {
                var visited = false
                try {
                    split { event ->
                        if (event.stage == "audio_metadata" && event.chaptersDone == 1) {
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
            val low = processor.splitId3Chapters(book, snapshot(64000), dir, {}, validate).files.map { it.length() }
            assertEquals(3, low.size)
            check(dir.deleteRecursively())
            val result = split()
            assertFalse(result.merged)
            assertEquals(listOf("Увертюра", "Second chapter", "Финал"), result.chapterTitles)
            assertEquals(listOf("01.m4a", "02.m4a", "03.m4a"), result.files.map { it.name })
            assertTrue(result.files.zip(low).all { (file, bytes) -> file.length() > bytes * 1.25 })
            assertEquals(result.files.toSet(), dir.listFiles()!!.toSet())
            assertArrayEquals(original, book.readBytes())
            val evidence = File(context.filesDir, "split-id3-m4a").apply { mkdirs() }
            book.copyTo(File(evidence, book.name), overwrite = true)
            result.files.forEach { it.copyTo(File(evidence, it.name), overwrite = true) }
        } finally { work.deleteRecursively() }
        Unit
    }
}
