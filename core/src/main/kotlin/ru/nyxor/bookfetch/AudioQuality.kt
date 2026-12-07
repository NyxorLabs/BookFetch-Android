package ru.nyxor.bookfetch

enum class AudioQuality(val stored: String) {
    MAX("max"), MIN("min");

    companion object {
        fun fromStored(value: String?): AudioQuality = entries.firstOrNull { it.stored == value } ?: MAX
    }

}
