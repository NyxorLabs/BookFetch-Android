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
        // STORAGE-002 introduced custom nested audio paths with a 12-segment
        // maximum. Exercise the approved boundary without weakening the guard.
        val chain = (1..13).map { depth ->
            "file:///fixture/" + (1..depth).joinToString("/") { "dir$it" }
        }
        val allowed = chain.take(12)
        val encoded = AudioOutput.encode(members,allowed)
        assertEquals(members,AudioOutput.decode(encoded,1L))
        assertEquals(allowed,AudioOutput.directories(encoded))
        assertThrows(IllegalArgumentException::class.java) {
            AudioOutput.encode(members,chain)
        }
        // Decode must enforce the same limit for an oversized stored ledger.
        val tampered = org.json.JSONObject(encoded.removePrefix("audio-files:v2:"))
            .put("directories",org.json.JSONArray(chain))
        assertThrows(IllegalArgumentException::class.java) {
            AudioOutput.directories("audio-files:v2:$tampered")
        }
    }
}
