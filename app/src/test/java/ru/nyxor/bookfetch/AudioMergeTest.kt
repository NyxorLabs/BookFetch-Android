package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class AudioMergeTest {
    @Test fun aacClockUsesCumulativeSamplesWithoutRoundingDrift() {
        assertEquals(0L,AudioMerge.timeUs(0,22050))
        assertEquals(46439L,AudioMerge.timeUs(1,22050))
        assertEquals(1024000000L,AudioMerge.timeUs(22050,22050))
        assertEquals(1024000000L,AudioMerge.timeUs(44100,44100))
        assertTrue(AudioMerge.nearTime(46440,46439))
        assertFalse(AudioMerge.nearTime(50000,46439))
        assertFalse(AudioMerge.nearTime(-1,0))
    }
}
