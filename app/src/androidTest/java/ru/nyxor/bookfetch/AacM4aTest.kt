package ru.nyxor.bookfetch

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AacM4aTest {
    @Test fun singleMp3UsesSnapshotBitrateAndRejectsUnsupportedOutput() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val work = File(context.cacheDir, "aac-" + UUID.randomUUID()).apply { check(mkdir()) }
        try {
            val mp3 = File(work, "source.mp3")
            instrumentation.context.assets.open("aac-tail-marker.mp3").use { input ->
                mp3.outputStream().use { input.copyTo(it) }
            }
            val original = mp3.readBytes()
            val processor = AudioProfileProcessor(AudioChapterCache(File(work, "cache")), mp3Native = false)
            suspend fun encode(bitrate: Int, dir: File): File {
                val snapshot = AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.BOOK, bitrate))
                return processor.process("job", "test", listOf(mp3), listOf("source"),
                    AudioSelection.fromJson(snapshot.toJson()), dir, {}, { _, _ -> error("unexpected MP3 output") })
                    .files.single()
            }

            val results = listOf(64_000, 128_000).map { bitrate ->
                val result = encode(bitrate, File(work, "out-$bitrate"))
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(result.absolutePath)
                    assertEquals(1, extractor.trackCount)
                    val stream = extractor.getTrackFormat(0)
                    assertEquals(MediaFormat.MIMETYPE_AUDIO_AAC, stream.getString(MediaFormat.KEY_MIME))
                    assertEquals(44100, stream.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                    assertEquals(2, stream.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                } finally {
                    extractor.release()
                }
                result
            }
            assertTrue("explicit bitrate changes the encoded stream", results[1].length() > results[0].length() * 1.4)
            val bad = File(work, "unsupported")
            try {
                encode(Int.MAX_VALUE, bad)
                fail("Unsupported bitrate produced a result")
            } catch (e: EpubFailure) {
                assertEquals("audio_transcode_unsupported", e.code)
            }
            assertFalse("partial output after failure", bad.exists())
            assertArrayEquals(original, mp3.readBytes())

            val evidence = requireNotNull(context.getExternalFilesDir("aac-003c"))
            results.forEachIndexed { index, file ->
                file.copyTo(File(evidence, if (index == 0) "64k.m4a" else "128k.m4a"), overwrite = true)
            }
        } finally {
            work.deleteRecursively()
        }
        Unit
    }
}
