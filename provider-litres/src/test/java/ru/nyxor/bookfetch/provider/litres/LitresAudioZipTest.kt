package ru.nyxor.bookfetch.provider.litres

import java.io.File
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.nyxor.bookfetch.EpubFailure

class LitresAudioZipTest {
    @get:Rule val temp = TemporaryFolder()

    private fun archive(vararg names: String): File {
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { out ->
            for (name in names) {
                out.putNextEntry(ZipEntry(name))
                out.write(byteArrayOf(1,2,3,4))
                out.closeEntry()
            }
        }
        return file
    }

    @Test fun extractsNumericOrderAndPreservesBytesWithoutUsingEntryPaths() = runBlocking {
        val zip = temp.newFile()
        ZipOutputStream(zip.outputStream()).use { out ->
            for (index in 10 downTo 1) {
                out.putNextEntry(ZipEntry("book/audiobook_$index.mp3"))
                out.write(byteArrayOf(index.toByte(), 2, 3, 4))
                out.closeEntry()
            }
            out.putNextEntry(ZipEntry("book/sample.mp3"))
            out.write(99)
            out.closeEntry()
        }
        val original = zip.readBytes()
        val job = temp.newFolder()
        LitresAudioZip.withExtractedMp3(zip, job, {}) { work, files ->
            assertEquals((1..10).toList(), files.map { it.readBytes()[0].toInt() })
            assertEquals((1..10).map { "%02d.mp3".format(it) }, files.map { it.name })
            assertTrue(files.all { it.parentFile == work })
            files.forEachIndexed { index, file ->
                assertArrayEquals(byteArrayOf((index + 1).toByte(), 2, 3, 4), file.readBytes())
            }
        }
        assertArrayEquals(original, zip.readBytes())
        assertArrayEquals(emptyArray<String>(), job.list())
    }

    @Test fun ambiguousOrderLeavesRawZipValidAndNoExtractedFiles() = runBlocking {
        val job = temp.newFolder()
        for (names in listOf(
            arrayOf("intro.mp3", "end.mp3"),
            arrayOf("book_01.mp3", "other_02.mp3"),
            arrayOf("book_01.mp3", "book_1.mp3"),
            arrayOf("book_01.mp3", "book_03.mp3"),
            arrayOf("disc1/01.mp3", "disc2/02.mp3")
        )) {
            val file = archive(*names)
            LitresAudioZip.verify(file) {}
            val failure = assertThrows(EpubFailure::class.java) {
                runBlocking { LitresAudioZip.withExtractedMp3(file, job, {}) { _, _ -> error("ambiguous order") } }
            }
            assertEquals("audio_zip_order", failure.code)
            assertArrayEquals(emptyArray<String>(), job.list())
        }
    }

    @Test fun rejectsExpansionAndCleansPartialExtractionOnCancel() = runBlocking {
        val job = temp.newFolder()
        val huge = temp.newFile()
        ZipOutputStream(huge.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("01.mp3"))
            out.write(ByteArray(256 * 1024))
            out.closeEntry()
        }
        assertThrows(EpubFailure::class.java) {
            runBlocking { LitresAudioZip.withExtractedMp3(huge, job, {}) { _, _ -> error("exceeded expansion budget") } }
        }
        assertArrayEquals(emptyArray<String>(), job.list())

        val work = File(job, LitresAudioZip.WORK_DIRECTORY)
        val file = archive("01.mp3", "02.mp3")
        assertThrows(CancellationException::class.java) {
            runBlocking {
                LitresAudioZip.withExtractedMp3(file, job, {
                    if (File(work, "02.mp3").exists()) throw CancellationException("fixture")
                }) { _, _ -> error("canceled extraction returned files") }
            }
        }
        assertArrayEquals(emptyArray<String>(), job.list())
    }

    @Test fun validatesArchiveWithoutExtractingOrChangingBytes() {
        val file = archive("book/01.mp3","book/02.mp3","cover.jpg")
        val original = file.readBytes()
        LitresAudioZip.verify(file) {}
        assertArrayEquals(original,file.readBytes())
        assertEquals(listOf(file.name),temp.root.list()!!.toList())
    }

    @Test fun rejectsUnsafeNamesDuplicatesAndNonAudioArchives() {
        for (names in listOf(arrayOf("../01.mp3"),arrayOf("/01.mp3"),
            arrayOf("C:/01.mp3"),arrayOf("folder\\01.mp3"),
            arrayOf("01.mp3","01.MP3"),arrayOf("cover.jpg"))) {
            assertThrows(EpubFailure::class.java) { LitresAudioZip.verify(archive(*names)) {} }
        }
    }

    @Test fun detectsCorruptedStoredEntry() {
        val file = temp.newFile()
        val content = byteArrayOf(17,29,41,53)
        ZipOutputStream(file.outputStream()).use { out ->
            val entry = ZipEntry("01.mp3")
            entry.method = ZipEntry.STORED
            entry.size = content.size.toLong()
            entry.crc = CRC32().apply { update(content) }.value
            out.putNextEntry(entry)
            out.write(content)
            out.closeEntry()
        }
        val bytes = file.readBytes()
        val offset = (0..bytes.size-content.size).first { i ->
            content.indices.all { j -> bytes[i+j] == content[j] }
        }
        bytes[offset] = 0
        file.writeBytes(bytes)
        assertThrows(EpubFailure::class.java) { LitresAudioZip.verify(file) {} }
        val job = temp.newFolder()
        assertThrows(EpubFailure::class.java) {
            runBlocking { LitresAudioZip.withExtractedMp3(file, job, {}) { _, _ -> error("corrupt payload") } }
        }
        assertArrayEquals(emptyArray<String>(), job.list())
    }
}
