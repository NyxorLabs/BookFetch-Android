package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class AudioOutputTest {
    @Test fun serverStylePathAndNumberedChapters() {
        val details = EpubDetails(title = "Срыв", authors = listOf("Дмитрий Рус"),
            series = listOf(EpubSeries("Играть, чтобы жить","1")))
        assertEquals(listOf("Дмитрий Рус","Играть, чтобы жить","01. Срыв"),
            AudioOutput.path(details,"Fallback","Unknown","Untitled"))
        assertEquals(listOf("Дмитрий Рус","Срыв"),
            AudioOutput.path(details.copy(series = emptyList()),"Fallback","Unknown","Untitled"))
        assertEquals("01.m4a",AudioOutput.chapterName(1,30,"m4a"))
        assertEquals("001.mp3",AudioOutput.chapterName(1,120,"mp3"))
        assertEquals("500.mp3",AudioOutput.chapterName(500,500,"mp3"))
    }

    @Test fun outputModesPreserveLegacyJobsAndM4bSelection() {
        assertEquals(AudioSaveMode.CHAPTERS,AudioSaveMode.fromStored(false,null))
        assertEquals(AudioSaveMode.M4A,AudioSaveMode.fromStored(true,null))
        assertEquals(AudioSaveMode.M4B,AudioSaveMode.fromStored(true,"m4b"))
        assertEquals(AudioSaveMode.CHAPTERS,AudioSaveMode.fromStored(false,"m4b"))
        assertEquals(AudioSaveMode.M4A,AudioSaveMode.fromStored(true,"unknown"))
        assertEquals(AudioSaveMode.MP3_BOOK,AudioSaveMode.fromStored(true,"mp3"))
        assertEquals(AudioSaveMode.MP3_CHAPTERS,AudioSaveMode.fromStored(false,"mp3"))
        assertFalse(AudioSaveMode.available(false).any { it.transcodes })
        assertTrue(AudioOutput.isAudioName("01.m4b"))
        assertTrue(AudioOutput.isAudioName("01.m4a"))
        assertTrue(AudioOutput.isAudioName("101.mp3"))
        for (invalid in listOf("02.m4b","../01.m4b","01.M4B","01.m4b.tmp","cover.jpg"))
            assertFalse(invalid,AudioOutput.isAudioName(invalid))
    }

    @Test fun m4bStagingRenamePreservesBytesAndRejectsExistingTarget() {
        val dir = java.nio.file.Files.createTempDirectory("bookfetch-m4b").toFile()
        try {
            val source = java.io.File(dir,"01.m4a").apply { writeBytes(byteArrayOf(1,2,3)) }
            val occupied = java.io.File(dir,"01.m4b").apply { writeBytes(byteArrayOf(9)) }
            assertThrows(EpubFailure::class.java) { AudioOutput.asM4b(source) }
            assertTrue(source.exists())
            assertArrayEquals(byteArrayOf(9),occupied.readBytes())
            assertTrue(occupied.delete())
            val result = AudioOutput.asM4b(source)
            assertFalse(source.exists())
            assertEquals("01.m4b",result.name)
            assertArrayEquals(byteArrayOf(1,2,3),result.readBytes())
        } finally { dir.deleteRecursively() }
    }

    @Test fun ledgerSupportsMultipleLargeChaptersAndRejectsOverflow() {
        val first = AudioOutputFile("content://fixture/1", 6L*1024*1024*1024)
        val second = AudioOutputFile("content://fixture/2", 3L*1024*1024*1024)
        val files = listOf(first,second)
        assertEquals(files,AudioOutput.decode(AudioOutput.encode(files),first.bytes+second.bytes))
        assertThrows(IllegalArgumentException::class.java) {
            AudioOutput.encode(listOf(first.copy(bytes=Long.MAX_VALUE),second))
        }
    }

    @Test fun outputLedgerKeepsExactFilesAndLongSizes() {
        val entries = (1..8).map { AudioOutputFile("content://media/external/downloads/$it",536870912L) }
        val encoded = AudioOutput.encode(entries)
        assertTrue(AudioOutput.isGroup(encoded))
        assertEquals(entries,AudioOutput.decode(encoded,4294967296L))
        assertThrows(IllegalArgumentException::class.java) { AudioOutput.decode(encoded,1L) }
        assertThrows(IllegalArgumentException::class.java) { AudioOutput.encode(listOf(entries.first(),entries.first())) }
    }
}
