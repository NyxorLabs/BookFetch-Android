package ru.nyxor.bookfetch.provider

/** Original, explicitly offered export formats. A generic ZIP MIME is not proof of FB2.ZIP. */
enum class EbookFormat(val id: String, val extension: String, val mediaType: String) {
    EPUB("epub", ".epub", "application/epub+zip"),
    FB2("fb2", ".fb2", "application/x-fictionbook+xml"),
    FB2_ZIP("fb2.zip", ".fb2.zip", "application/zip"),
    PDF("pdf", ".pdf", "application/pdf");

    companion object {
        fun fromId(id: String): EbookFormat? = entries.firstOrNull { it.id == id }
    }
}

/** UI-independent selection. Only formats actually offered by the source are selectable. */
class EbookFormatOptions(available: Collection<EbookFormat>) {
    val formats: List<EbookFormat> = EbookFormat.entries.filter { it in available }
    val preferred: EbookFormat? get() = listOf(EbookFormat.EPUB, EbookFormat.FB2_ZIP, EbookFormat.FB2, EbookFormat.PDF).firstOrNull { it in formats }
    val requiresChoice: Boolean get() = formats.size > 1

    fun select(id: String): EbookFormat? = formats.firstOrNull { it.id == id }
}
