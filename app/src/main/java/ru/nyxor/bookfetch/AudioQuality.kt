package ru.nyxor.bookfetch

enum class AudioQuality(val stored: String) {
    MAX("max"), MIN("min");

    companion object {
        fun fromStored(value: String?): AudioQuality = entries.firstOrNull { it.stored == value } ?: MAX
    }

    internal fun tiers(): List<String> = if (this == MIN) listOf("min_bit_rate", "max_bit_rate")
        else listOf("max_bit_rate", "min_bit_rate")
}

internal fun audioQualityLabel(quality: AudioQuality): Int = when (quality) {
    AudioQuality.MAX -> R.string.audio_quality_max
    AudioQuality.MIN -> R.string.audio_quality_min
}
