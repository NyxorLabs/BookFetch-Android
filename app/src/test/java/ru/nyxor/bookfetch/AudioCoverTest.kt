package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class AudioCoverTest {
    @Test fun boundedImageGeometry() {
        assertEquals(256 to 512,AudioCover.dimensions(1000,2000))
        assertEquals(512 to 256,AudioCover.dimensions(2000,1000))
        assertEquals(100 to 200,AudioCover.dimensions(100,200))
        assertFalse(AudioCover.fits(5000,5000))
        assertFalse(AudioCover.fits(0,512))
        assertFalse(AudioCover.fits(Int.MAX_VALUE,Int.MAX_VALUE))
    }

    @Test fun outputLedgerAllowsCoverAlongsideFullAudioLimit() {
        val entries = (1..8).map { AudioOutputFile("content://media/external/downloads/$it",536870912L) } +
            AudioOutputFile("content://media/external/downloads/9",1024L)
        assertEquals(entries,AudioOutput.decode(AudioOutput.encode(entries),4294968320L))
        val chapters = (1..500).map { AudioOutputFile("content://media/external/downloads/$it",1L) }
        val book = chapters + AudioOutputFile("content://media/external/downloads/501",1024L)
        assertEquals(book,AudioOutput.decode(AudioOutput.encode(book),1524L))
    }
}
