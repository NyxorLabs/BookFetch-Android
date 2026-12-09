package ru.nyxor.bookfetch

import org.json.JSONArray
import org.json.JSONObject

/** Processing parameters only. Source quality is selected independently per job. */
data class AudioSelection(val mode: AudioSaveMode = AudioSaveMode.CHAPTERS,
    val encoding: Mp3Encoding = Mp3Encoding.CBR96)

data class AudioProfile(val id: String, val name: String, val selection: AudioSelection)

data class AudioProfileChoice(val id: String, val selection: AudioSelection)

object AudioProfiles {
    const val DEFAULT = "source"
    const val MAX_CUSTOM = 20
    private val idPattern = Regex("[A-Za-z0-9_-]{1,64}")
    val builtIn = linkedMapOf(
        DEFAULT to AudioSelection(),
        "m4a" to AudioSelection(mode=AudioSaveMode.M4A),
        "m4b" to AudioSelection(mode=AudioSaveMode.M4B),
        "mp3_compact" to AudioSelection(AudioSaveMode.MP3_CHAPTERS,Mp3Encoding.CBR64),
        "mp3_book" to AudioSelection(AudioSaveMode.MP3_BOOK,Mp3Encoding.VBR4))

    fun find(id: String, custom: List<AudioProfile>): AudioSelection? =
        builtIn[id] ?: custom.firstOrNull { it.id == id }?.selection

    fun resolveDefault(id: String, custom: List<AudioProfile>, native: Boolean): AudioProfileChoice {
        val selection = find(id,custom)?.takeIf { native || !it.mode.transcodes }
        return if(selection != null) AudioProfileChoice(id,selection)
        else AudioProfileChoice(DEFAULT,requireNotNull(builtIn[DEFAULT]))
    }

    /** MP3 cannot be losslessly merged into the AAC-only M4A/M4B pipeline. */
    fun mp3SourceSelection(selection: AudioSelection, native: Boolean): AudioSelection? = when (selection.mode) {
        AudioSaveMode.CHAPTERS -> selection
        AudioSaveMode.MP3_CHAPTERS, AudioSaveMode.MP3_BOOK -> if (native) selection else null
        AudioSaveMode.M4A, AudioSaveMode.M4B -> null
    }

    /** A single original M4B can be preserved or encoded as one MP3.
     * Embedded chapter splitting is a separate capability, not a profile promise. */
    fun singleM4bSelection(selection: AudioSelection, native: Boolean): AudioSelection? = when (selection.mode) {
        AudioSaveMode.CHAPTERS, AudioSaveMode.M4B -> selection.copy(mode = AudioSaveMode.M4B)
        AudioSaveMode.MP3_CHAPTERS, AudioSaveMode.MP3_BOOK ->
            if (native) selection.copy(mode = AudioSaveMode.MP3_BOOK) else null
        AudioSaveMode.M4A -> null
    }

    fun defaultSelection(id: String, custom: List<AudioProfile>, native: Boolean): AudioSelection =
        resolveDefault(id,custom,native).selection

    fun validName(name: String): Boolean = name == name.trim() && name.length in 1..64 &&
        name.none { it.isISOControl() }

    private fun valid(profile: AudioProfile) = idPattern.matches(profile.id) &&
        profile.id !in builtIn && validName(profile.name)

    fun upsert(list: List<AudioProfile>, profile: AudioProfile): List<AudioProfile> {
        require(valid(profile))
        require(list.none { it.id != profile.id && it.name.equals(profile.name,true) })
        require(list.size < MAX_CUSTOM || list.any { it.id == profile.id })
        return if (list.any { it.id == profile.id }) list.map { if(it.id==profile.id) profile else it }
            else list+profile
    }

    fun encode(profiles: List<AudioProfile>): String {
        require(profiles.size <= MAX_CUSTOM)
        var accepted = emptyList<AudioProfile>()
        for (profile in profiles) accepted = upsert(accepted,profile)
        require(accepted.size == profiles.size)
        return JSONArray().apply {
            profiles.forEach {
                put(JSONObject().put("id",it.id).put("name",it.name)
                    .put("mode",it.selection.mode.name)
                    .put("encoding",it.selection.encoding.stored))
            }
        }.toString()
    }

    fun decode(raw: String?): List<AudioProfile> {
        if (raw == null || raw.length > 65536) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        var list = emptyList<AudioProfile>()
        for (i in 0 until minOf(arr.length(),MAX_CUSTOM)) {
            val item = arr.optJSONObject(i) ?: continue
            // Legacy profile JSON included a source-quality field. It is
            // deliberately ignored, preserving identity and processing settings.
            val mode = AudioSaveMode.entries.firstOrNull { it.name == item.optString("mode") } ?: continue
            val encoding = Mp3Encoding.fromStored(item.optString("encoding")) ?: continue
            val profile = AudioProfile(item.optString("id"),item.optString("name"),AudioSelection(mode,encoding))
            if (list.any { it.id == profile.id }) continue
            list = runCatching { upsert(list,profile) }.getOrDefault(list)
        }
        return list
    }
}
