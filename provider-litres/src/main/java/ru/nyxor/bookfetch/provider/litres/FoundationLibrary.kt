package ru.nyxor.bookfetch.provider.litres

import org.json.JSONObject
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.BookMetadata
import ru.nyxor.bookfetch.provider.PersonCredit
import ru.nyxor.bookfetch.provider.PersonRole
import java.time.LocalDate
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** First-page query settings from the successful Linux library test. */
internal class FoundationLibraryQuery(
    val artGroups: String,
    val inProgressLimit: Int,
    val libraryLimit: Int
) {
    init {
        require(artGroups.matches(Regex("[A-Za-z0-9_,. -]{1,128}")))
        require(inProgressLimit > 0 && libraryLimit > 0)
    }

    companion object {
        val FIRST_PAGE = FoundationLibraryQuery("0", 10, 24)
    }
}

internal class FoundationLibraryPage(
    val books: List<BookReference>,
    val hasNextPage: Boolean?
)

internal class FoundationLibrary(
    val inProgress: FoundationLibraryPage,
    val library: FoundationLibraryPage
) {
    val books: List<BookReference> get() = (inProgress.books + library.books).distinctBy { it.id }
    val complete: Boolean get() = inProgress.hasNextPage == false && library.hasNextPage == false
}

internal sealed interface FoundationLibraryResult {
    class Loaded(val session: FoundationSession, val library: FoundationLibrary) : FoundationLibraryResult
    data class Refused(val reason: FoundationAuthResult) : FoundationLibraryResult
    data object NoSession : FoundationLibraryResult
    data object StorageFailure : FoundationLibraryResult
}

internal object FoundationLibraryProtocol {
    private val idPattern = Regex("[1-9][0-9]{0,17}")

    private fun clean(raw: Any?): String? = (raw as? String)
        ?.filterNot { it.isISOControl() }?.trim()?.takeIf { it.isNotBlank() }

    /** Only public metadata, never reader or signed file addresses. */
    fun cover(raw: String): String? {
        // Foundation returns root-relative public cover paths. Resolve only the
        // exact observed path shape; never treat arbitrary relative URLs as covers.
        val absolute = if (raw.matches(Regex("/pub/c/cover/[1-9][0-9]{0,17}\\.jpg")))
            "https://cdn.litres.ru" + raw else raw
        val url = absolute.toHttpUrlOrNull() ?: return null
        return url.toString().takeIf {
            url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null &&
                (url.host == "cdn.litres.ru" || url.host.matches(Regex("cv[0-9]\\.litres\\.ru"))) &&
                url.encodedPath.matches(Regex("/pub/c/cover(?:_[0-9]+)?/[1-9][0-9]{0,17}\\.(?:jpg|jpeg|png|webp)"))
        }
    }

    private fun publicSource(raw: String): String? {
        val url = if (raw.startsWith("/") && !raw.startsWith("//"))
            ("https://www.litres.ru" + raw).toHttpUrlOrNull() else raw.toHttpUrlOrNull()
        return url?.takeIf {
            it.isHttps && it.port == 443 && it.host in setOf("www.litres.ru", "litres.ru") &&
                it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null &&
                it.encodedPath.matches(Regex("/(?:book|audiobook|comic|comics)/[^/?#]+/[^/?#]+/?"))
        }?.toString()
    }

    /** Public catalog link must belong to this edition, not a reader or file URL. */
    fun source(book: BookReference): String? {
        if (book.providerId != "litres" || !idPattern.matches(book.id)) return null
        val raw = book.sourceUrl ?: return null
        val url = publicSource(raw)?.toHttpUrlOrNull() ?: return null
        val path = url.encodedPath.trimEnd('/')
        if (!path.substringAfterLast('/').endsWith("-" + book.id)) return null
        return "https://www.litres.ru" + path + "/"
    }

    fun metadata(art: JSONObject): BookMetadata {
        val subtitle=clean(art.opt("subtitle"))?.take(500)
        val language=(art.opt("language_code") as? String)?.takeIf { it.matches(Regex("[a-z]{2,3}")) }
        val date=(art.opt("publication_date") as? String)?.takeIf {
            it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) &&
                runCatching { LocalDate.parse(it) }.isSuccess
        }
        val age=(art.opt("min_age") as? Int)?.takeIf { it in 0..21 }
        val rating=art.optJSONObject("rating")
        val count=(rating?.opt("rated_total_count") as? Int)?.takeIf { it>=0 }
        val average=(rating?.opt("rated_avg") as? Number)?.toDouble()
            ?.takeIf { it.isFinite() && it in 1.0..5.0 && count!=null && count>0 }
        val written=(art.opt("date_written_at") as? String)?.takeIf {
            it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))
        }?.let { runCatching { LocalDate.parse(it).year }.getOrNull() }?.takeIf { it in 1000..9999 }
        return BookMetadata(subtitle,language,date,age,ratingAverage=average,ratingCount=count,
            writtenYear=written)
    }

    fun normalize(payload: JSONObject): FoundationLibraryPage {
        val rows = payload.getJSONArray("data")
        val books = linkedMapOf<String, BookReference>()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val rawId = row.get("id")
            require(rawId is Int || rawId is Long)
            val id = rawId.toString()
            require(idPattern.matches(id))
            val title = clean(row.get("title")) ?: throw IllegalArgumentException("Invalid title")
            val type = row.get("art_type")
            require(type is Int)
            val source = clean(row.opt("url"))?.let(::publicSource)
            // COMIC is the existing host processing category for page-based PDF/comics,
            // not a claim about literary genre or export entitlement.
            val kind = when (type) {
                0, 24 -> BookKind.TEXT
                1 -> BookKind.AUDIO
                4 -> BookKind.COMIC
                else -> BookKind.UNKNOWN
            }
            val people = row.optJSONArray("persons")
            fun names(role: String): List<String> = (0 until (people?.length() ?: 0)).mapNotNull { n ->
                val person = people?.optJSONObject(n) ?: return@mapNotNull null
                if (person.opt("role") != role) null else clean(person.opt("full_name"))
            }.distinct()
            books.putIfAbsent(id, BookReference("litres", id, title,
                authors = names("author"), coverUrl = clean(row.opt("cover_url"))?.let(::cover),
                kind = kind, sourceUrl = source, publisher = names("publisher").firstOrNull(),
                translators = names("translator"), narrators = names("reader"),
                relatedSeries = FoundationSeriesProtocol.memberships(row),
                metadata = metadata(row),
                personCredits=(0 until (people?.length() ?: 0)).mapNotNull { n ->
                    val person=people?.optJSONObject(n) ?: return@mapNotNull null
                    val raw=person.opt("id")
                    if((raw !is Int && raw !is Long) || !idPattern.matches(raw.toString())) return@mapNotNull null
                    val role=when(person.opt("role")) {
                        "author" -> PersonRole.AUTHOR
                        "reader" -> PersonRole.NARRATOR
                        else -> return@mapNotNull null
                    }
                    PersonCredit("person:"+raw.toString(),role,clean(person.opt("full_name"))?.take(500))
                }.toSet()))
        }
        val pagination = payload.optJSONObject("pagination")
        val next = if (pagination == null || !pagination.has("next_page")) null
            else if (pagination.isNull("next_page")) false else true
        return FoundationLibraryPage(books.values.toList(), next)
    }
}
