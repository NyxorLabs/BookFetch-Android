package ru.nyxor.bookfetch

/** Source-normalized fields. source must be a public, credential-free catalog URL.
 * Providers are responsible for supplying their own metadata, not media URLs. */
data class AudioBookTags(
    val title: String = "",
    val authors: String = "",
    val narrator: String = "",
    val series: String = "",
    val seriesIndex: String = "",
    val date: String = "",
    val description: String = "",
    val source: String = ""
)
