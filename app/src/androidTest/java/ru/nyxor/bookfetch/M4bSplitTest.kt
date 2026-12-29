package ru.nyxor.bookfetch

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

internal suspend fun syntheticM4b(work: File, id: String, processor: AudioProfileProcessor, titles: List<String>): File {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val sources = (1..3).map { number ->
        File(work, "0$number.mp3").also { file ->
            instrumentation.context.assets.open("m4b-chapters/${file.name}").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
        }
    }
    return processor.process(id, "fixture", sources, sources.map { it.name }, titles,
        AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4B, AudioLayout.BOOK, 128000)),
        File(work, "input"), {}, { _, _ -> error("unexpected MP3") }).files.single()
}

class M4bSplitTest {
    @Test fun splitContinuousBookAndRejectUntrustedTables() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val id = UUID.randomUUID().toString()
        val work = File(context.cacheDir, id).apply { check(mkdir()) }
        val processor = AudioProfileProcessor(AudioChapterCache(File(work, "cache")), BuildConfig.MP3_NATIVE)
        val titles = listOf("Увертюра", "Second chapter", "Финал")
        val snapshot = AudioSelection.fromJson(AudioSelection(AudioSaveMode.MP3_CHAPTERS, Mp3Encoding.CBR128).toJson())
        val dir = File(work, "split")
        suspend fun split(book: File, selection: AudioSelection = snapshot,
            validate: (File, () -> Unit) -> Unit = { file, check -> check(); assertTrue(file.length() > 0) }) =
            processor.process(id, "a".repeat(64), listOf(book), listOf("b".repeat(64)), selection, dir, {}, validate)
        try {
            val book = syntheticM4b(work, id, processor, titles)
            assertEquals(titles, AudioTags.neroChapters(book) {}.map { it.title })
            val original = book.readBytes()
            val type = original.toString(Charsets.ISO_8859_1).lastIndexOf("chpl")
            check(type > 0)
            val first = type + 13
            val second = first + 9 + titles.first().toByteArray().size
            val third = second + 9 + titles[1].toByteArray().size
            val invalid = File(work, "cache/$id/01.m4b").apply { parentFile!!.mkdirs() }
            val mutations = listOf<(ByteBuffer) -> Unit>(
                { it.putInt(type, 0x66726565) }, // free, no chpl
                { it.put(type + 4, 2) }, { it.put(type + 12, 4) },
                { it.putLong(first, 1) }, { it.putLong(second, 0) },
                { it.putLong(third, 100000) }, { it.putLong(third, 90000000) },
                { it.putLong(second, 10) }, { it.put(third + 8, 127) },
                { it.put(first + 9, (-1).toByte()) }
            )
            for (mutate in mutations) {
                val data = ByteBuffer.wrap(original.clone())
                mutate(data)
                invalid.writeBytes(data.array())
                try {
                    split(invalid)
                    fail("Accepted untrusted chapter table")
                } catch (e: EpubFailure) {
                    assertEquals("audio_chapters_missing_or_invalid", e.code)
                }
                assertFalse(dir.exists())
            }
            assertEquals(listOf(invalid), split(invalid, AudioSelection()).files)
            assertTrue(split(invalid, AudioSelection(AudioSaveMode.MP3_BOOK, Mp3Encoding.VBR4)).merged)
            for (cancel in listOf(false, true)) {
                var visited = 0
                try {
                    split(book) { _, _ ->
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
            val result = split(book)
            assertEquals(listOf("01.mp3", "02.mp3", "03.mp3"), result.files.map { it.name })
            assertEquals(result.files.toSet(), dir.listFiles()!!.toSet())
            assertArrayEquals(original, book.readBytes())
            val evidence = File(context.filesDir, "split-m4b").apply { mkdirs() }
            book.copyTo(File(evidence, "book.m4b"), overwrite = true)
            result.files.forEach { it.copyTo(File(evidence, it.name), overwrite = true) }
        } finally { work.deleteRecursively() }
        Unit
    }
}
