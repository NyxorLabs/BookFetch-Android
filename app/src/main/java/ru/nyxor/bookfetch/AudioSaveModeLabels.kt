package ru.nyxor.bookfetch

internal fun audioSaveModeLabel(mode: AudioSaveMode): Int = when(mode) {
    AudioSaveMode.CHAPTERS -> R.string.audio_separate
    AudioSaveMode.M4A -> R.string.audio_merge_option
    AudioSaveMode.M4B -> R.string.audio_merge_m4b
    AudioSaveMode.MP3_CHAPTERS -> R.string.audio_mp3_chapters
    AudioSaveMode.MP3_BOOK -> R.string.audio_mp3_book
}
