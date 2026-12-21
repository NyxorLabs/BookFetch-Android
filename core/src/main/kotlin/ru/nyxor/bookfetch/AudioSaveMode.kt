package ru.nyxor.bookfetch

/** Legacy merged jobs without a container remain M4A. */
enum class AudioSaveMode(val merge: Boolean, val container: String?, val target: AudioTarget) {
    CHAPTERS(false, null, AudioTarget(AudioCodec.SOURCE, AudioContainer.SOURCE, AudioLayout.SOURCE_FILES)),
    M4A(true, null, AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.BOOK)),
    M4B(true, "m4b", AudioTarget(AudioCodec.AAC, AudioContainer.M4B, AudioLayout.BOOK)),
    MP3_CHAPTERS(false, "mp3", AudioTarget(AudioCodec.MP3, AudioContainer.MP3, AudioLayout.CHAPTERS)),
    MP3_BOOK(true, "mp3", AudioTarget(AudioCodec.MP3, AudioContainer.MP3, AudioLayout.BOOK));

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

enum class Mp3Encoding(val stored: String, val kbps: Int, val vbr: Int) {
    CBR64("cbr64",64,-1), CBR96("cbr96",96,-1), CBR128("cbr128",128,-1),
    VBR2("vbr2",0,2), VBR4("vbr4",0,4), VBR6("vbr6",0,6), VBR8("vbr8",0,8);
    companion object {
        fun fromStored(value: String?) = entries.firstOrNull { it.stored == value }
    }
}
