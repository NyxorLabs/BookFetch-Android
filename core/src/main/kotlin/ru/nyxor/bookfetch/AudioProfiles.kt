package ru.nyxor.bookfetch

import org.json.JSONArray
import org.json.JSONObject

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
        val selection = find(id,custom)?.takeIf { it.available(native) }
        return if(selection != null) AudioProfileChoice(id,selection)
        else AudioProfileChoice(DEFAULT,requireNotNull(builtIn[DEFAULT]))
    }

    fun isLitresMp3(providerId: String, variant: String?): Boolean =
        providerId == "litres" && variant in setOf("standard_quality_mp3", "standard_quality_mp3_64kbps")

    val m4aChapterTargets = listOf(64000, 96000, 128000).map {
        AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.CHAPTERS, it)
    }

    fun allowsM4aChapters(providerId: String, variant: String?) =
        providerId == "litres" && variant == "mobile_version_mp4"

    fun allowsZipToM4b(providerId: String, variant: String?): Boolean =
        providerId == "litres" && variant == "zip_with_mp3"

    fun allowsAacBook(providerId: String, variant: String?, mode: AudioSaveMode): Boolean =
        isLitresMp3(providerId, variant) || (mode == AudioSaveMode.M4B && allowsZipToM4b(providerId, variant))

    /** MP3 cannot be losslessly merged into the AAC-only M4A/M4B pipeline. */
    fun mp3SourceSelection(selection: AudioSelection, native: Boolean): AudioSelection? = when (selection.supportedMode) {
        AudioSaveMode.CHAPTERS -> selection
        AudioSaveMode.MP3_CHAPTERS, AudioSaveMode.MP3_BOOK -> if (native) selection else null
        AudioSaveMode.M4A, AudioSaveMode.M4B, null -> null
    }

    /** Preserve explicit layout. Embedded chapters are validated after the authorized download. */
    fun singleM4bSelection(selection: AudioSelection, native: Boolean): AudioSelection? = when (selection.supportedMode) {
        AudioSaveMode.CHAPTERS, AudioSaveMode.M4B -> AudioSelection(AudioSaveMode.M4B, selection.encoding)
        AudioSaveMode.MP3_CHAPTERS, AudioSaveMode.MP3_BOOK ->
            if (native) selection else null
        AudioSaveMode.M4A -> null
        null -> selection.takeIf { it.target in m4aChapterTargets }
    }

    fun defaultSelection(id: String, custom: List<AudioProfile>, native: Boolean): AudioSelection =
        resolveDefault(id,custom,native).selection

    fun validName(name: String): Boolean = name == name.trim() && name.length in 1..64 &&
        name.none { it.isISOControl() }

    private fun valid(profile: AudioProfile) = idPattern.matches(profile.id) &&
        !profile.selection.splitId3 && !profile.selection.splitNero && profile.id !in builtIn && validName(profile.name)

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
                    .put("output",it.selection.toJson())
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
            val selection = if (item.has("output")) {
                val output = runCatching { AudioSelection.fromJson(item.getJSONObject("output")) }.getOrNull() ?: continue
                if (output.target.codec == AudioCodec.MP3) output
                else output.copy(encoding = Mp3Encoding.fromStored(item.optString("encoding")) ?: Mp3Encoding.CBR96)
            } else {
                val mode = AudioSaveMode.entries.find { it.name == item.optString("mode") } ?: continue
                val encoding = Mp3Encoding.fromStored(item.optString("encoding")) ?: continue
                AudioSelection(mode, encoding)
            }
            val profile = AudioProfile(item.optString("id"),item.optString("name"),selection)
            if (list.any { it.id == profile.id }) continue
            list = runCatching { upsert(list,profile) }.getOrDefault(list)
        }
        return list
    }
}
