package ru.nyxor.bookfetch

internal fun audioQualityLabel(quality: AudioQuality): Int = when (quality) {
    AudioQuality.MAX -> R.string.audio_quality_max
    AudioQuality.MIN -> R.string.audio_quality_min
}
