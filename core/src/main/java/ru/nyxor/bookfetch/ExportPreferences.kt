package ru.nyxor.bookfetch

/** Stored preferences only. Publication must not consume them until STORAGE-002C. */
enum class ExportSlot { COMMON, BOOK, AUDIO, COMIC }

data class ExportRule(
    val custom: Boolean = false,
    val folders: String = "",
    val name: String = "{title}",
    val chapterName: String = "{chapter_number} - {chapter_title}",
    // null inherits the general root; empty string explicitly selects system Downloads.
    // COMMON uses the existing general folder preference instead.
    val root: String? = null
) {
    fun validate() {
        ExportPathTemplate.resolve(folders,name,exampleMetadata,"epub","Book")
        ExportPathTemplate.resolve(folders,chapterName,exampleMetadata,"mp3","Chapter")
    }
    companion object {
        val exampleMetadata = mapOf(
            "author" to "Example Author","title" to "Example Book","series" to "Example Series",
            "series_index" to "01","narrator" to "Example Narrator","publisher" to "Example Publisher",
            "year" to "2026","provider" to "Example Source","chapter_number" to "01",
            "chapter_title" to "Chapter 1","episode_number" to "01","episode_title" to "Episode 1"
        )
    }
}

data class ExportPreferences(
    val separate: Boolean = false,
    val common: ExportRule = ExportRule(),
    val book: ExportRule = ExportRule(),
    val audio: ExportRule = ExportRule(),
    val comic: ExportRule = ExportRule()
) {
    fun rule(slot: ExportSlot): ExportRule = when(slot) {
        ExportSlot.COMMON -> common
        ExportSlot.BOOK -> book
        ExportSlot.AUDIO -> audio
        ExportSlot.COMIC -> comic
    }
    fun effective(slot: ExportSlot): ExportRule = rule(if(separate) slot else ExportSlot.COMMON)
    fun rootFor(slot: ExportSlot, general: String?): String? {
        val root = if(separate && slot!=ExportSlot.COMMON) rule(slot).root else null
        return if(root==null) general else root.ifEmpty { null }
    }
}
