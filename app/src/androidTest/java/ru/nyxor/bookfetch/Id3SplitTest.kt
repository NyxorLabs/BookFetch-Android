package ru.nyxor.bookfetch

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class Id3SplitTest {
    @Test fun splitOrderedMp3AndDiscardIncompleteSets() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        // Synthetic stereo 44100 Hz, 400/700/1100 Hz at 0/777/1696 ms, FFmpeg libmp3lame 128k, ID3v2.4.
        val original = instrumentation.context.assets.open("id3-chapters.mp3").use { it.readBytes() }
        val id = UUID.randomUUID().toString()
        val owner = "a".repeat(64)
        val work = File(context.cacheDir, id).apply { check(mkdir()) }
        val cache = AudioChapterCache(File(work, "cache"))
        val processor = AudioProfileProcessor(cache, BuildConfig.MP3_NATIVE)
        val dir = File(work, "split")
        val source = File(work, "cache/$id/01.mp3")
        val snapshot = AudioSelection.fromJson(AudioSelection(AudioSaveMode.MP3_CHAPTERS, Mp3Encoding.CBR96).toJson())
        val validate: (File, () -> Unit) -> Unit = { file, check -> check(); assertTrue(file.length() > 0) }
        suspend fun split(selection: AudioSelection = snapshot, verify: (File, () -> Unit) -> Unit = validate) =
            processor.splitId3Chapters(source, selection, dir, {}, verify)
        suspend fun whole(selection: AudioSelection) = processor.process(id, owner, listOf(source),
            listOf("b".repeat(64)), selection, File(work, "whole"), {}, validate)
        try {
            cache.prepare(id, owner, 1)
            val tag = original.toString(Charsets.ISO_8859_1)
            val toc = tag.indexOf("CTOC")
            val last = tag.lastIndexOf("CHAP")
            check(toc > 0 && last > toc)
            val lastEnd = last + 10 + 4 + 4 // frame header, "ch2\0", start
            assertEquals(3000, ByteBuffer.wrap(original).getInt(lastEnd))
            val audioStart = 10 + (6..9).fold(0) { n, i -> n * 128 + original[i].toInt() }
            val untagged = original.copyOfRange(audioStart, original.size)
            for (bad in listOf(original.clone().apply { this[toc + 14] = 2 },
                original.clone().apply { ByteBuffer.wrap(this).putInt(lastEnd, 2850) },
                original.clone().apply { ByteBuffer.wrap(this).putInt(lastEnd, 3300) }, untagged)) {
                source.writeBytes(bad)
                try {
                    split()
                    fail("Accepted untrusted ID3 chapters")
                } catch (e: EpubFailure) { assertEquals("audio_chapters_missing_or_invalid", e.code) }
                assertFalse(dir.exists())
                assertArrayEquals(bad, source.readBytes())
            }
            assertEquals(listOf(source), whole(AudioSelection()).files)
            assertTrue(whole(AudioSelection(AudioSaveMode.MP3_BOOK, Mp3Encoding.VBR4)).merged)
            assertArrayEquals(untagged, source.readBytes())
            source.writeBytes(original)
            for (cancel in listOf(false, true)) {
                var visited = 0
                try {
                    split { _, _ ->
                        if (++visited == 2) {
                            assertTrue(File(dir, "01.mp3").isFile)
                            if (cancel) throw CancellationException("fixture")
                            throw EpubFailure("audio_metadata")
                        }
                    }
                    fail("Partial book returned")
                } catch (e: CancellationException) { assertTrue(cancel) }
                catch (e: EpubFailure) { assertFalse(cancel); assertEquals("audio_metadata", e.code) }
                assertEquals(2, visited)
                assertFalse(dir.exists())
            }
            val vbr = split(snapshot.copy(encoding = Mp3Encoding.VBR4))
            assertTrue(vbr.files.all { it.readBytes().toString(Charsets.ISO_8859_1).contains("Xing") })
            check(dir.deleteRecursively())
            val result = split()
            assertEquals(listOf("Увертюра", "Second chapter", "Финал"), result.chapterTitles)
            assertEquals(listOf("01.mp3", "02.mp3", "03.mp3"), result.files.map { it.name })
            assertEquals(result.files.toSet(), dir.listFiles()!!.toSet())
            assertArrayEquals(original, source.readBytes())
            val evidence = File(context.filesDir, "split-id3").apply { mkdirs() }
            source.copyTo(File(evidence, "book.mp3"), overwrite = true)
            result.files.forEach { it.copyTo(File(evidence, it.name), overwrite = true) }
        } finally { work.deleteRecursively() }
        Unit
    }
}
