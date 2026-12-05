package ru.nyxor.bookfetch

/** Legacy merged jobs without a container remain M4A. */
enum class AudioSaveMode(val merge: Boolean, val container: String?) {
    CHAPTERS(false,null), M4A(true,null), M4B(true,"m4b"),
    MP3_CHAPTERS(false,"mp3"), MP3_BOOK(true,"mp3");

    val transcodes get() = container == "mp3"
    companion object {
        fun fromStored(merge: Boolean, container: String?): AudioSaveMode = when {
            container == "mp3" -> if (merge) MP3_BOOK else MP3_CHAPTERS
            !merge -> CHAPTERS
            container == "m4b" -> M4B
            else -> M4A
        }
        fun available(native: Boolean) = entries.filter { native || !it.transcodes }
    }
}

internal fun audioSaveModeLabel(mode: AudioSaveMode): Int = when(mode) {
    AudioSaveMode.CHAPTERS -> R.string.audio_separate
    AudioSaveMode.M4A -> R.string.audio_merge_option
    AudioSaveMode.M4B -> R.string.audio_merge_m4b
    AudioSaveMode.MP3_CHAPTERS -> R.string.audio_mp3_chapters
    AudioSaveMode.MP3_BOOK -> R.string.audio_mp3_book
}

enum class Mp3Encoding(val stored: String, val kbps: Int, val vbr: Int) {
    CBR64("cbr64",64,-1), CBR96("cbr96",96,-1), CBR128("cbr128",128,-1),
    VBR2("vbr2",0,2), VBR4("vbr4",0,4), VBR6("vbr6",0,6), VBR8("vbr8",0,8);
    companion object {
        fun fromStored(value: String?) = entries.firstOrNull { it.stored == value }
    }
}
