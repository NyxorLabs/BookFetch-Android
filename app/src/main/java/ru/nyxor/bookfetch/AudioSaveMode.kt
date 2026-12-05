package ru.nyxor.bookfetch

/** Legacy jobs with mergeAudio=true and no container still mean M4A. */
enum class AudioSaveMode(val merge: Boolean, val container: String?) {
    CHAPTERS(false,null), M4A(true,null), M4B(true,"m4b");

    companion object {
        fun fromStored(merge: Boolean, container: String?): AudioSaveMode =
            if (!merge) CHAPTERS else if (container == "m4b") M4B else M4A
    }
}

internal fun audioSaveModeLabel(mode: AudioSaveMode): Int = when(mode) {
    AudioSaveMode.CHAPTERS -> R.string.audio_separate
    AudioSaveMode.M4A -> R.string.audio_merge_option
    AudioSaveMode.M4B -> R.string.audio_merge_m4b
}
