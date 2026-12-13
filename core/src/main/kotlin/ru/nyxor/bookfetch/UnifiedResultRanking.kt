package ru.nyxor.bookfetch

import java.text.Normalizer
import java.util.Locale
import ru.nyxor.bookfetch.provider.BookReference

/** Local ordering of already loaded results, not a cross-provider score or
 * a claim about unseen results. No filtering, deduplication or cursor changes. */
internal object UnifiedResultRanking {
    private val separators = Regex("[^\\p{L}\\p{N}]+")
    private fun normalize(value: String): String =
        separators.replace(Normalizer.normalize(value, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).replace('ё', 'е'), " ").trim()

    private fun tokens(value: String): Set<String> =
        value.split(' ').filter { it.isNotEmpty() }.toSet()

    private fun containsPhrase(value: String, query: String): Boolean =
        (" " + value + " ").contains(" " + query + " ")

    private fun tier(book: BookReference, query: String, queryTokens: Set<String>): Int {
        val title = normalize(book.title)
        val credits = (book.authors + book.narrators +
            book.personCredits.mapNotNull { it.name }).map(::normalize)
        val titleTokens = tokens(title)
        val creditTokens = credits.flatMap { tokens(it) }.toSet()
        return when {
            title == query -> 0
            credits.any { it == query || tokens(it) == queryTokens } -> 1
            containsPhrase(title, query) -> 2
            titleTokens.containsAll(queryTokens) -> 3
            credits.any { containsPhrase(it, query) || tokens(it).containsAll(queryTokens) } -> 4
            (titleTokens + creditTokens).containsAll(queryTokens) -> 5
            queryTokens.any { it in titleTokens || it in creditTokens } -> 6
            else -> 7
        }
    }

    private data class Ranked(val book: BookReference, val tier: Int, val rank: Int, val source: Int)

    fun merge(query: String, sources: List<List<BookReference>>): List<BookReference> {
        val nonEmpty = sources.filter { it.isNotEmpty() }
        // Keep the native ranking when only one source contributes results.
        if (nonEmpty.size <= 1) return nonEmpty.firstOrNull().orEmpty()
        val normalized = normalize(query)
        val queryTokens = tokens(normalized)
        val ranked = sources.flatMapIndexed { source, books ->
            val nextRank = IntArray(8)
            books.map { book ->
                val tier = if (queryTokens.isEmpty()) 7 else tier(book, normalized, queryTokens)
                Ranked(book, tier, nextRank[tier]++, source)
            }
        }
        // Interleave equally relevant books by their relative positions in
        // each provider's own result list. Ties are deterministic, regardless
        // of which provider responded first.
        return ranked.sortedWith(compareBy<Ranked> { it.tier }
            .thenBy { it.rank }.thenBy { it.source }).map { it.book }
    }
}
