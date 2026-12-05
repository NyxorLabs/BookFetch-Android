package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class AudioProfilesTest {
    @Test fun defaultsAndCustomProfilesRoundTrip() {
        val a = AudioProfile("id-1","Мой MP3",AudioSelection(AudioQuality.MIN,AudioSaveMode.MP3_BOOK,Mp3Encoding.VBR6))
        val b = AudioProfile("id-2","M4B",AudioSelection(mode=AudioSaveMode.M4B))
        val profiles = AudioProfiles.upsert(AudioProfiles.upsert(emptyList(),a),b)
        assertEquals(profiles,AudioProfiles.decode(AudioProfiles.encode(profiles)))
        assertEquals(a.selection,AudioProfiles.defaultSelection(a.id,profiles,true))
        assertEquals(AudioSelection(),AudioProfiles.defaultSelection(a.id,profiles,false))
        assertEquals(AudioSelection(),AudioProfiles.defaultSelection("missing",profiles,true))
        assertEquals(b.selection,AudioProfiles.defaultSelection(b.id,profiles,true))
        val edited = a.copy(selection=a.selection.copy(encoding=Mp3Encoding.CBR128))
        val changed = AudioProfiles.upsert(profiles,edited)
        assertEquals(2,changed.size)
        assertEquals(edited,changed.first())
        assertEquals(Mp3Encoding.VBR6,a.selection.encoding)
    }
    @Test fun dialogDefaultKeepsProfileIdAndSnapshotTogether() {
        val custom = AudioProfile("custom","Custom",AudioSelection(AudioQuality.MIN,AudioSaveMode.MP3_CHAPTERS,Mp3Encoding.VBR6))
        val choice = AudioProfiles.resolveDefault(custom.id,listOf(custom),true)
        assertEquals(custom.id,choice.id)
        assertEquals(custom.selection,choice.selection)
        val edited = custom.copy(selection=custom.selection.copy(encoding=Mp3Encoding.CBR128))
        val newer = AudioProfiles.resolveDefault(custom.id,listOf(edited),true)
        assertEquals(Mp3Encoding.CBR128,newer.selection.encoding)
        assertEquals(Mp3Encoding.VBR6,choice.selection.encoding)
        val fallback = AudioProfileChoice(AudioProfiles.DEFAULT,AudioSelection())
        assertEquals(fallback,AudioProfiles.resolveDefault(custom.id,listOf(custom),false))
        assertEquals(fallback,AudioProfiles.resolveDefault(custom.id,emptyList(),true))
        assertEquals(fallback,AudioProfiles.resolveDefault("mp3_book",emptyList(),false))
        assertEquals(AudioProfileChoice("m4b",AudioSelection(mode=AudioSaveMode.M4B)),
            AudioProfiles.resolveDefault("m4b",emptyList(),false))
    }

    @Test fun rejectsBadNamesIdsAndDuplicateNames() {
        val a = AudioProfile("id","Test",AudioSelection())
        assertThrows(IllegalArgumentException::class.java) {
            AudioProfiles.upsert(listOf(a),AudioProfile("other","test",AudioSelection()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AudioProfiles.upsert(emptyList(),a.copy(id=AudioProfiles.DEFAULT))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AudioProfiles.upsert(emptyList(),a.copy(name=""))
        }
        assertEquals(emptyList<AudioProfile>(),AudioProfiles.decode("not json"))
        assertEquals(7,Mp3Encoding.entries.size)
        assertNull(Mp3Encoding.fromStored("garbage"))
    }
}
