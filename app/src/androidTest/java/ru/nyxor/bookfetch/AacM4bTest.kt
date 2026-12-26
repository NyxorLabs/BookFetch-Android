package ru.nyxor.bookfetch

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AacM4bTest {
    @Test fun chapteredBookPreservesOrderAndRejectsIncompatibleInputs() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val work = File(context.cacheDir, "m4b-" + UUID.randomUUID()).apply { check(mkdir()) }
        fun fixture(name: String) = File(work, "$name.mp3").also { file ->
            instrumentation.context.assets.open("m4b-chapters/$name.mp3").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
        }
        try {
            val chapters = listOf("01", "02", "03").map(::fixture)
            val titles = listOf("Увертюра", "Second chapter", "Финал")
            val selection = AudioSelection.fromJson(AudioSelection(
                AudioTarget(AudioCodec.AAC, AudioContainer.M4B, AudioLayout.BOOK, 128000)).toJson())
            val processor = AudioProfileProcessor(AudioChapterCache(File(work, "cache")), mp3Native = false)
            suspend fun encode(input: List<File>, names: List<String>, dir: File,
                progress: suspend (EpubProgress) -> Unit = {}): ProcessedAudio =
                processor.process("job", "test", input, input.map { it.name }, names, selection, dir,
                    progress, { _, _ -> error("unexpected MP3 output") })

            val dir = File(work, "book")
            val book = encode(chapters, titles, dir)
            assertTrue(book.merged)
            assertFalse(book.mergeSkipped)
            val output = book.files.single()
            assertEquals("01.m4b", output.name)
            assertEquals(listOf(output), dir.listFiles()?.toList())
            assertTrue(output.length() > 0)

            val rejected = File(work, "rejected")
            val invalid = listOf(
                (chapters.take(1) + fixture("rate")) to titles.take(2),
                (chapters.take(1) + fixture("mono")) to titles.take(2),
                chapters to titles.dropLast(1)
            )
            for ((input, names) in invalid) {
                try {
                    encode(input, names, rejected)
                    fail("Incompatible input produced a book")
                } catch (e: EpubFailure) {
                    assertEquals("audio_transcode_unsupported", e.code)
                }
                assertFalse(rejected.exists())
            }

            try {
                encode(chapters, titles, rejected) { event ->
                    if (event.stage == "audio_metadata") throw CancellationException("fixture")
                }
                fail("Canceled book was returned")
            } catch (_: CancellationException) {
                assertFalse(rejected.exists())
            }

            val external = requireNotNull(context.getExternalFilesDir("aac-m4b"))
            output.copyTo(File(external, "book.m4b"), overwrite = true)
        } finally {
            work.deleteRecursively()
        }
        Unit
    }
}
