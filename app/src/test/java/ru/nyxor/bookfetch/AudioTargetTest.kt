package ru.nyxor.bookfetch

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AudioTargetTest {
    @Test fun profilesUpgradeWithoutChangingOutputOrTheRememberedMp3Preset() {
        for (mode in AudioSaveMode.entries) {
            val old = """[{"id":"my","name":"My profile","mode":"${mode.name}","encoding":"vbr2"}]"""
            val profile = AudioProfiles.decode(old).single()
            assertEquals(AudioSelection(mode, Mp3Encoding.VBR2), profile.selection)
            val encoded = AudioProfiles.encode(listOf(profile))
            assertTrue(encoded.contains("\"output\""))
            assertEquals(listOf(profile), AudioProfiles.decode(encoded))
            assertEquals(profile.selection.forJob(), AudioSelection.fromJson(profile.selection.toJson()))
        }
    }

    @Test fun explicitAacTargetsRemainSourceSpecificAndNeverBecomeGlobalDefaults() {
        val target = AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.CHAPTERS, 96000)
        val outputs = listOf(target, target.copy(layout = AudioLayout.BOOK),
            target.copy(aacBitrateBps = 128000), target.copy(container = AudioContainer.M4B, layout = AudioLayout.BOOK))
        for (output in outputs) {
            val profile = AudioProfile("custom", "Custom", AudioSelection(output))
            val profiles = AudioProfiles.decode(AudioProfiles.encode(listOf(profile)))
            assertEquals(profile, profiles.single())
            assertFalse(profile.selection.available(true))
            assertEquals(AudioProfiles.DEFAULT, AudioProfiles.resolveDefault("custom", profiles, true).id)
            assertNull(AudioProfiles.mp3SourceSelection(profile.selection, true))
            val expected = profile.selection.takeIf { output.layout == AudioLayout.CHAPTERS }
            assertEquals(expected, AudioProfiles.singleM4bSelection(profile.selection, true))
            assertEquals(expected, AudioProfiles.singleM4bSelection(profile.selection, false))
        }
        assertEquals(outputs.size, outputs.map { AudioSelection.fromJson(AudioSelection(it).toJson()) }.toSet().size)
        assertThrows(IllegalArgumentException::class.java) {
            AudioSelection.fromJson(JSONObject(AudioSelection().toJson().toString()).put("version", 2))
        }
    }
}
