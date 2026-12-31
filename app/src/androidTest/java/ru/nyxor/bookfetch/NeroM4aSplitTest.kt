package ru.nyxor.bookfetch

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NeroM4aSplitTest {
    @Test fun splitAacFromNeroM4a() = runBlocking {
        exercise(mp3 = false)
    }

    @Test fun splitCbrAndVbrFromNeroM4a() = runBlocking {
        assertTrue(BuildConfig.MP3_NATIVE)
        exercise(mp3 = true)
    }

    private suspend fun exercise(mp3: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val id = UUID.randomUUID().toString()
        val work = File(context.cacheDir, id).apply { check(mkdir()) }
        val cache = AudioChapterCache(File(work, "cache"))
        val processor = AudioProfileProcessor(cache, mp3Native = mp3)
        val titles = listOf("Увертюра", "Second chapter", "Финал")
        val dir = File(work, "output")
        val source = File(work, "book.m4a")
        val original = instrumentation.context.assets.open("nero-chapters.m4a").use { it.readBytes() }
        val profiles = if (mp3) Mp3Encoding.entries.map { AudioSelection(AudioSaveMode.MP3_CHAPTERS, it) }
            else AudioProfiles.m4aChapterTargets.map { AudioSelection(it) }
        val extension = if (mp3) "mp3" else "m4a"
        val names = (1..3).map { "0$it.$extension" }
        val validate: (File, () -> Unit) -> Unit = { file, check ->
            check()
            assertTrue(mp3 && file.isFile && file.length() > 0)
        }
        suspend fun split(file: File, output: AudioSelection) =
            processor.splitNeroChapters(file, AudioSelection.fromJson(output.toJson()), dir, {}, validate)
        suspend fun reject(file: File, output: AudioSelection, vararg codes: String) {
            try {
                split(file, output)
                fail("Unexpected output for an untrusted input or profile")
            } catch (e: EpubFailure) {
                assertTrue(e.code, e.code in codes)
            }
            assertFalse(dir.exists())
        }
        try {
            source.writeBytes(original)
            val requested = profiles.first()
            val unsupported = "audio_transcode_unsupported"
            for (bad in listOf(AudioSelection(), AudioSelection(AudioSaveMode.MP3_BOOK),
                AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.CHAPTERS)),
                requested.copy(splitId3 = true))) reject(source, bad, unsupported)
            if (!mp3) reject(source, AudioSelection(AudioSaveMode.MP3_CHAPTERS), unsupported)

            val invalid = File(work, "invalid.m4a")
            val text = original.toString(Charsets.ISO_8859_1)
            val type = text.lastIndexOf("chpl")
            val first = type + 13
            val second = first + 9 + titles.first().toByteArray().size
            val third = second + 9 + titles[1].toByteArray().size
            val missing = "audio_chapters_missing_or_invalid"
            for (mutate in listOf<(ByteBuffer) -> Unit>(
                { it.putInt(type, 0x66726565) }, // no chpl
                { it.put(type + 4, 2) }, { it.put(type + 12, 4) },
                { it.putLong(first, 1) }, { it.putLong(second, 0) },
                { it.putLong(second, 10) }, // distinct timestamps round to the same PCM frame
                { it.putLong(third, 100000) }, { it.putLong(third, 31000000) },
                { it.put(third + 8, 127) }, { it.put(first + 9, (-1).toByte()) }
            )) {
                val data = ByteBuffer.wrap(original.clone())
                mutate(data)
                invalid.writeBytes(data.array())
                reject(invalid, requested, missing)
            }
            val duplicate = original + original.copyOfRange(type - 4, original.size)
            val boxes = ByteBuffer.wrap(duplicate)
            for (kind in listOf("moov", "udta")) {
                val pos = text.lastIndexOf(kind) - 4
                boxes.putInt(pos, boxes.getInt(pos) + duplicate.size - original.size)
            }
            invalid.writeBytes(duplicate)
            reject(invalid, requested, missing)
            invalid.writeBytes(instrumentation.context.assets.open("id3-chapters.mp3").use { it.readBytes() })
            reject(invalid, requested, missing)
            // Advertise AAC Main in AudioSpecificConfig, keeping a valid chapter table.
            val config = text.lastIndexOf("esds") + 39
            check(original[config].toInt() == 0x12)
            invalid.writeBytes(original.clone().apply { this[config] = 0x0a })
            reject(invalid, requested, unsupported, "audio_transcode")

            for (cancel in listOf(false, true)) {
                var visited = false
                fun interrupt() {
                    assertTrue(File(dir, names.first()).length() > 0)
                    visited = true
                    if (cancel) throw CancellationException("fixture")
                    throw EpubFailure("audio_metadata")
                }
                try {
                    processor.splitNeroChapters(source, requested, dir, { event ->
                        if (!mp3 && event.stage == "audio_metadata" && event.chaptersDone == 1) interrupt()
                    }) { file, _ -> if (file.name == names[1]) interrupt() }
                    fail("Partial book returned")
                } catch (e: CancellationException) { assertTrue(cancel) }
                catch (e: EpubFailure) { assertFalse(cancel); assertEquals("audio_metadata", e.code) }
                assertTrue(visited)
                assertFalse(dir.exists())
            }

            val evidence = File(context.filesDir, "nero-m4a").apply { check(isDirectory || mkdir()) }
            source.copyTo(File(evidence, source.name), overwrite = true)
            val neutral = source.copyTo(File(work, "verified.bin"))
            for (output in profiles) {
                val result = split(source, output)
                assertFalse(result.merged || result.mergeSkipped)
                assertEquals(titles, result.chapterTitles)
                assertEquals(names, result.files.map { it.name })
                assertEquals(result.files.toSet(), dir.listFiles()!!.toSet())
                val profile = output.m4aChapterBitrate?.let { "aac$it" } ?: output.encoding.stored
                val folder = File(evidence, profile).apply { check(isDirectory || mkdir()) }
                result.files.forEach { it.copyTo(File(folder, it.name), overwrite = true) }
                check(dir.deleteRecursively())
            }
            assertEquals(titles, split(neutral, requested).chapterTitles)
            check(dir.deleteRecursively())

            // The very same file is not split unless the caller explicitly requests its table.
            val owner = "a".repeat(64)
            cache.prepare(id, owner, 1)
            val staged = source.copyTo(File(cache.partialFile(id).parentFile, "01.m4a"))
            suspend fun ordinary(mode: AudioSaveMode) = processor.process(id, owner, listOf(staged),
                listOf("b".repeat(64)), AudioSelection(mode), dir, {}, validate)
            assertEquals(listOf(staged), ordinary(AudioSaveMode.CHAPTERS).files)
            if (mp3) {
                assertEquals(1, ordinary(AudioSaveMode.MP3_CHAPTERS).files.size)
                assertTrue(ordinary(AudioSaveMode.MP3_BOOK).merged)
            }
            assertArrayEquals(original, staged.readBytes())
            assertArrayEquals(original, source.readBytes())
        } finally { work.deleteRecursively() }
    }
}
