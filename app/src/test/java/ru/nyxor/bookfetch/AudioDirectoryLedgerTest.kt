package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class AudioDirectoryLedgerTest {
    @Test fun recordsOnlyExactDirectoryReferencesAndReadsOldLedger() {
        val members = listOf(AudioOutputFile("content://media/external/downloads/1",123L))
        val dirs = listOf("file:///storage/emulated/0/Download/Author",
            "file:///storage/emulated/0/Download/Author/Book")
        val ref = AudioOutput.encode(members,dirs)
        assertTrue(AudioOutput.isGroup(ref))
        assertEquals(members,AudioOutput.decode(ref,123))
        assertEquals(dirs,AudioOutput.directories(ref))
        val old = AudioOutput.encode(members)
        assertEquals(members,AudioOutput.decode(old,123))
        assertTrue(AudioOutput.directories(old).isEmpty())
    }

    @Test fun rejectsDuplicateAndUnboundedDirectoryRecords() {
        val members = listOf(AudioOutputFile("content://fixture/1",1L))
        assertThrows(IllegalArgumentException::class.java) {
            AudioOutput.encode(members,listOf("file:///a","file:///a"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AudioOutput.encode(members,(1..4).map { "file:///$it" })
        }
    }
}
