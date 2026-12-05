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

    @Test fun ledgerSupportsSingleLargeMergedBookButNotMultipleLargeFiles() {
        val merged = AudioOutputFile("content://fixture/1", 3L*1024*1024*1024)
        val cover = AudioOutputFile("content://fixture/2", 1000)
        assertEquals(listOf(merged,cover),AudioOutput.decode(AudioOutput.encode(listOf(merged,cover)),merged.bytes+cover.bytes))
        assertThrows(IllegalArgumentException::class.java) { AudioOutput.encode(listOf(merged,merged.copy(reference="content://fixture/3"))) }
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
