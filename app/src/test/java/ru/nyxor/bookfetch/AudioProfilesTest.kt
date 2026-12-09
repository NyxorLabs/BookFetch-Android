package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class AudioProfilesTest {
    @Test fun defaultsAndCustomProfilesRoundTrip() {
        val a = AudioProfile("id-1","Мой MP3",AudioSelection(AudioSaveMode.MP3_BOOK,Mp3Encoding.VBR6))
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
        val custom = AudioProfile("custom","Custom",AudioSelection(AudioSaveMode.MP3_CHAPTERS,Mp3Encoding.VBR6))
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

    @Test fun mp3SourceRejectsUnsupportedAacMergeProfiles() {
        for (native in listOf(false,true)) {
            for (mode in AudioSaveMode.entries) {
                val selection = AudioSelection(mode,Mp3Encoding.CBR64)
                val permitted = mode == AudioSaveMode.CHAPTERS || (native && mode.transcodes)
                if (permitted) assertEquals(selection,AudioProfiles.mp3SourceSelection(selection,native))
                else assertNull(AudioProfiles.mp3SourceSelection(selection,native))
            }
        }
    }

    @Test fun originalM4bUsesCommonEncodingProfilesButAlwaysOneOutput() {
        for (encoding in Mp3Encoding.entries) {
            for (mode in listOf(AudioSaveMode.MP3_CHAPTERS,AudioSaveMode.MP3_BOOK)) {
                val input = AudioSelection(mode,encoding)
                assertEquals(AudioSelection(AudioSaveMode.MP3_BOOK,encoding),
                    AudioProfiles.singleM4bSelection(input,true))
                assertNull(AudioProfiles.singleM4bSelection(input,false))
                assertEquals(mode,input.mode)
            }
        }
        for (mode in listOf(AudioSaveMode.CHAPTERS,AudioSaveMode.M4B)) {
            assertEquals(AudioSaveMode.M4B,AudioProfiles.singleM4bSelection(AudioSelection(mode),false)?.mode)
        }
        assertNull(AudioProfiles.singleM4bSelection(AudioSelection(AudioSaveMode.M4A),true))
    }

    @Test fun legacyQualityDoesNotAffectProcessingProfilesOrExistingJobs() {
        val raw="""[{"id":"old","name":"Old MP3","quality":"min","mode":"MP3_CHAPTERS","encoding":"vbr4"},
            {"id":"old2","name":"Old M4B","quality":"max","mode":"M4B","encoding":"cbr96"}]"""
        val profiles=AudioProfiles.decode(raw)
        assertEquals(2,profiles.size)
        assertEquals(AudioSelection(AudioSaveMode.MP3_CHAPTERS,Mp3Encoding.VBR4),profiles[0].selection)
        assertEquals(AudioSelection(AudioSaveMode.M4B),profiles[1].selection)
        val saved=AudioProfiles.encode(profiles)
        assertFalse(saved.contains("\"quality\""))
        assertEquals(profiles,AudioProfiles.decode(saved))
        assertEquals("old",AudioProfiles.resolveDefault("old",profiles,true).id)
        val oldJob=DownloadJobEntity("job","yandex","AudioBook:book","Book",createdAt=1,
            audioQuality="min",audioContainer="mp3",audioEncoding="vbr4")
        assertEquals(AudioQuality.MIN,AudioQuality.fromStored(QueueStates.reset(oldJob).audioQuality))
        assertEquals(AudioQuality.MAX,AudioQuality.fromStored(null))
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
