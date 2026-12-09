package ru.nyxor.bookfetch.provider.litres

import java.io.File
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
    }
}
