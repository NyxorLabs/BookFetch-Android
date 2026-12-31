package ru.nyxor.bookfetch

import org.json.JSONObject

enum class AudioCodec { SOURCE, MP3, AAC }
enum class AudioContainer { SOURCE, MP3, M4A, M4B }
enum class AudioLayout { SOURCE_FILES, CHAPTERS, BOOK }

/** Null AAC bitrate requests copy of compatible AAC packets. A positive bitrate
 * describes AAC-LC encoding for a supported source and layout. */
data class AudioTarget(val codec: AudioCodec, val container: AudioContainer, val layout: AudioLayout,
    val aacBitrateBps: Int? = null) {
    init {
        require(aacBitrateBps == null || (codec == AudioCodec.AAC && aacBitrateBps > 0))
        require(when (codec) {
            AudioCodec.SOURCE -> container == AudioContainer.SOURCE && layout == AudioLayout.SOURCE_FILES
            AudioCodec.MP3 -> container == AudioContainer.MP3 && layout != AudioLayout.SOURCE_FILES
            AudioCodec.AAC -> (container == AudioContainer.M4A && layout != AudioLayout.SOURCE_FILES) ||
                (container == AudioContainer.M4B && layout == AudioLayout.BOOK)
        })
    }
}

/** The editor remembers the last MP3 preset even when another codec is selected.
 * A queue snapshot contains only settings which affect the selected output. */
data class AudioSelection(val target: AudioTarget, val encoding: Mp3Encoding = Mp3Encoding.CBR96,
    val splitId3: Boolean = false, val splitNero: Boolean = false) {
    init {
        require(!splitId3 || target == AudioSaveMode.MP3_CHAPTERS.target || m4aChapterBitrate != null)
        require(!splitNero || (!splitId3 && (target == AudioSaveMode.MP3_CHAPTERS.target ||
            target in AudioProfiles.m4aChapterTargets)))
    }

    constructor(mode: AudioSaveMode = AudioSaveMode.CHAPTERS, encoding: Mp3Encoding = Mp3Encoding.CBR96)
        : this(mode.target, encoding)

    val m4aChapterBitrate: Int? get() = target.aacBitrateBps?.takeIf {
        target.container == AudioContainer.M4A && target.layout == AudioLayout.CHAPTERS
    }

    val mp3ToAacBookMode: AudioSaveMode? get() =
        if (target.layout != AudioLayout.BOOK || target.aacBitrateBps == null) null
        else when (target.container) {
            AudioContainer.M4A -> AudioSaveMode.M4A
            AudioContainer.M4B -> AudioSaveMode.M4B
            else -> null
        }

    val supportedMode: AudioSaveMode? get() = AudioSaveMode.entries.find { it.target == target }
    val mode: AudioSaveMode get() = requireNotNull(supportedMode) { "Unsupported audio output" }

    fun available(native: Boolean) = supportedMode?.let { !it.transcodes || native } == true

    fun forJob() = if (target.codec == AudioCodec.MP3) this else AudioSelection(target, splitId3 = splitId3, splitNero = splitNero)

    fun toJson(): JSONObject = JSONObject().apply {
        // Old readers must not silently process a book as a single pre-split chapter.
        put("version", if (splitNero) 3 else if (splitId3) 2 else 1)
        if (splitNero) put("chapterSource", "NERO")
        if (splitId3) put("chapterSource", "ID3")
        put("codec", target.codec.name)
        put("container", target.container.name)
        put("layout", target.layout.name)
        if (target.codec == AudioCodec.MP3) put("mp3Encoding", encoding.stored)
        target.aacBitrateBps?.let { put("aacBitrateBps", it) }
    }

    companion object {
        fun fromJson(json: JSONObject): AudioSelection {
            val version = json.get("version")
            when (version) {
                1 -> require(!json.has("chapterSource"))
                2 -> require(json.opt("chapterSource") == "ID3")
                3 -> require(json.opt("chapterSource") == "NERO")
                else -> throw IllegalArgumentException("Invalid audio snapshot")
            }
            val splitId3 = version == 2
            val splitNero = version == 3
            val codec = AudioCodec.valueOf(json.getString("codec"))
            require(json.has("mp3Encoding") == (codec == AudioCodec.MP3))
            val bitrate = if (json.has("aacBitrateBps")) json.get("aacBitrateBps") as? Int
                ?: throw IllegalArgumentException("Invalid AAC bitrate") else null
            val target = AudioTarget(codec, AudioContainer.valueOf(json.getString("container")),
                AudioLayout.valueOf(json.getString("layout")), bitrate)
            return if (codec == AudioCodec.MP3)
                AudioSelection(target, requireNotNull(Mp3Encoding.fromStored(json.getString("mp3Encoding"))), splitId3, splitNero)
            else AudioSelection(target, splitId3 = splitId3, splitNero = splitNero)
        }

        fun fromLegacyJob(merge: Boolean, container: String?, encoding: String?): AudioSelection? {
            val mode = AudioSaveMode.fromStored(merge, container)
            if (!mode.transcodes) return AudioSelection(mode)
            return Mp3Encoding.fromStored(encoding)?.let { AudioSelection(mode, it) }
        }
    }
}
