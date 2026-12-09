package ru.nyxor.bookfetch.provider.litres

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import ru.nyxor.bookfetch.provider.Acquisition
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookProvider
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.SearchPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Public catalog metadata only; no account cookies, player or reader traffic. */
internal object LitresPublicProtocol {
    private val base = "https://www.litres.ru/".toHttpUrl()
    private val publicHosts = setOf("www.litres.ru", "litres.ru")
    private val referencePath = Regex("/(book|audiobook)/(?:[^/]+/)*[^/]+-([1-9][0-9]{0,17})/?")
    private val comicGenres = setOf(
        "комиксы", "манга", "руманга", "руманга и рукомиксы",
        "графические романы", "детские комиксы", "западные комиксы",
        "азиатские комиксы и манга", "комиксы и манга",
        "комиксы и манга: другое", "вебтуны", "графические рассказы"
    )

    private fun clean(raw: Any?): String? = (raw as? String)
        ?.filterNot { it.isISOControl() && !it.isWhitespace() }
        ?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }

    fun publicUrl(raw: String): HttpUrl? {
        if (raw.isBlank() || raw.any { it.isISOControl() }) return null
        return base.resolve(raw)?.takeIf { it.isHttps && it.port == 443 &&
            it.host in publicHosts && it.username.isEmpty() && it.password.isEmpty() }
    }

    private class Reference(val id: String, val kind: String, val url: String)

    private fun reference(raw: String): Reference? {
        val url = publicUrl(raw) ?: return null
        val match = referencePath.matchEntire(url.encodedPath) ?: return null
        val kind = if (match.groupValues[1] == "audiobook") BookKind.AUDIO else BookKind.TEXT
        return Reference(match.groupValues[2], kind,
            "https://www.litres.ru" + url.encodedPath.trimEnd('/') + "/")
    }

    fun source(book: BookReference): String? {
        if (book.providerId != "litres") return null
        return book.sourceUrl?.let(::reference)?.takeIf { it.id == book.id }?.url
    }

    fun searchUrl(query: String): HttpUrl = base.newBuilder()
        .encodedPath("/search/").addQueryParameter("q", query).build()

    fun searchPage(html: String): SearchPage {
        val doc = Jsoup.parse(html)
        val results = linkedMapOf<String, BookReference>()
        for (link in doc.select("a[href]")) {
            val ref = reference(link.attr("href")) ?: continue
            val alt = clean(link.select("img[alt]").joinToString(" ") { it.attr("alt") })
            val title = alt ?: clean(link.text()) ?: clean(link.attr("title"))
                ?: clean(link.attr("aria-label")) ?: continue
            results.putIfAbsent(ref.id, BookReference("litres", ref.id, title,
                kind = ref.kind, sourceUrl = ref.url))
        }
        // No guessed next-page parameters.
        return SearchPage(results.values.toList(), null)
    }

    private fun nodes(raw: Any?, depth: Int = 0): Sequence<JSONObject> = sequence {
        if (depth > 32) return@sequence
        when (raw) {
            is JSONArray -> for (i in 0 until raw.length()) yieldAll(nodes(raw.opt(i), depth + 1))
            is JSONObject -> {
                yield(raw)
                yieldAll(nodes(raw.opt("@graph"), depth + 1))
            }
        }
    }

    private fun names(raw: Any?): List<String> {
        val values = if (raw is JSONArray) (0 until raw.length()).map { raw.opt(it) } else listOf(raw)
        return values.mapNotNull { clean(if (it is JSONObject) it.opt("name") else it) }.distinct()
    }

    private fun image(raw: Any?): String? = when (raw) {
        is JSONArray -> (0 until raw.length()).firstNotNullOfOrNull { image(raw.opt(it)) }
        is JSONObject -> image(raw.opt("url")) ?: image(raw.opt("contentUrl"))
        is String -> FoundationLibraryProtocol.cover(raw)
        else -> null
    }

    /** Extract only the current edition's structured data and its own genre section. */
    fun enrich(book: BookReference, html: String): BookReference {
        if (source(book) == null) return book
        val doc = Jsoup.parse(html)
        val candidates = doc.select("script[type=application/ld+json]").flatMap { script ->
            try {
                nodes(JSONTokener(script.data()).nextValue()).filter {
                    names(it.opt("@type")).any { type -> type in setOf("Book", "Audiobook", "Product") }
                }.toList()
            } catch (_: org.json.JSONException) { emptyList() }
        }
        fun nodeUrl(node: JSONObject): String? = clean(node.opt("url")) ?: clean(node.opt("@id"))
        val selected = candidates.firstOrNull {
            nodeUrl(it)?.let(::reference)?.id == book.id
        } ?: candidates.filter {
            nodeUrl(it) == null && clean(it.opt("name"))?.equals(book.title, ignoreCase = true) == true
        }.singleOrNull()
        val canonical = doc.selectFirst("link[rel=canonical]")?.attr("href")
        val ownPage = canonical.isNullOrBlank() || reference(canonical)?.id == book.id
        if (!ownPage) return book
        val genres = mutableListOf<String>()
        var genreSection = false
        for (element in doc.select("h1,h2,h3,h4,h5,h6,a[href]")) {
            if (element.tagName() != "a") {
                genreSection = element.text().trim().equals("Жанры и теги", ignoreCase = true)
            } else if (genreSection) {
                val path = publicUrl(element.attr("href"))?.encodedPath ?: continue
                if (path.startsWith("/genre/") || path.startsWith("/tags/"))
                    genres.add(element.text())
            }
        }
        genres.addAll(names(selected?.opt("genre")))
        val comic = genres.any { clean(it)?.lowercase(Locale.ROOT) in comicGenres }
        val kind = if (book.kind in setOf(BookKind.TEXT, BookKind.UNKNOWN) && comic)
            BookKind.COMIC else book.kind
        val cover = image(selected?.opt("image")) ?: image(doc.selectFirst("meta[property=og:image]")?.attr("content"))
            ?: book.coverUrl
        return book.copy(
            title = clean(selected?.opt("name")) ?: book.title,
            authors = names(selected?.opt("author")).ifEmpty { book.authors },
            narrators = names(selected?.opt("readBy")).ifEmpty { book.narrators },
            translators = names(selected?.opt("translator")).ifEmpty { book.translators },
            coverUrl = cover, kind = kind
        )
    }
}

internal fun interface LitresPublicHtmlTransport {
    suspend fun get(url: HttpUrl): String
}

/** Separate stateless HTTP client. Redirects and refusals fail closed; no retries. */
internal class LitresPublicHttp : LitresPublicHtmlTransport {
    private val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()

    override suspend fun get(url: HttpUrl): String = withContext(Dispatchers.IO) {
        if (LitresPublicProtocol.publicUrl(url.toString()) == null) throw CatalogFailure("invalid")
        val request = Request.Builder().url(url)
            .header("User-Agent", "BookFetch-Android/1.0")
            .header("Accept", "text/html").header("Accept-Language", "ru-RU,ru;q=0.9")
            .build()
        try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> Unit
                    429 -> throw CatalogFailure("rate")
                    else -> throw CatalogFailure("unavailable")
                }
                val body = response.body ?: throw CatalogFailure("invalid")
                val type = body.contentType()
                if (type?.type != "text" || type.subtype != "html") throw CatalogFailure("invalid")
                val source = body.source()
                if (source.request(8L * 1024 * 1024 + 1)) throw CatalogFailure("invalid")
                source.readString(type.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
            }
        } catch (e: CatalogFailure) {
            throw e
        } catch (_: IOException) {
            throw CatalogFailure("network")
        }
    }
}

/** Port of the previously tested public Python client, not the CataLit prototype. */
internal class LitresPublicCatalog(
    private val transport: LitresPublicHtmlTransport = LitresPublicHttp(),
    private val pace: suspend () -> Unit = { delay(1000) }
) : BookProvider {
    override val id = "litres"
    override fun displayName(language: String) = if (language == "ru") "Литрес" else "LitRes"
    override val publicSearch = true
    override val searchKinds = setOf(BookKind.TEXT, BookKind.AUDIO, BookKind.COMIC)
    override fun publicSourceUrl(book: BookReference) = LitresPublicProtocol.source(book)
    override fun publicCoverUrl(raw: String) = FoundationLibraryProtocol.cover(raw)

    override suspend fun search(query: String, cursor: String?): SearchPage {
        val text = query.trim()
        if (text.length !in 3..200 || cursor != null) throw CatalogFailure("invalid")
        val page = LitresPublicProtocol.searchPage(transport.get(LitresPublicProtocol.searchUrl(text)))
        val enriched = mutableListOf<BookReference>()
        for (book in page.books) {
            pace()
            enriched.add(details(book))
        }
        return SearchPage(enriched, null)
    }

    suspend fun details(book: BookReference): BookReference {
        val url = publicSourceUrl(book)?.toHttpUrlOrNull() ?: return book
        return LitresPublicProtocol.enrich(book, transport.get(url))
    }

    /** Deduplicate public lookups across both personal-library sections.
     * Preserve existing metadata and stop at the first public transport failure.
     */
    suspend fun enrichUnknown(library: FoundationLibrary): LibraryEnrichment {
        val replacements = linkedMapOf<String, BookReference>()
        var incomplete = false
        for (book in library.books.filter { it.kind == BookKind.UNKNOWN }) {
            if (publicSourceUrl(book) == null) {
                incomplete = true
                continue
            }
            try {
                pace()
                val enriched = details(book)
                // Library metadata is authoritative for title, people and cover.
                replacements[book.id] = book.copy(kind = enriched.kind)
                if (enriched.kind == BookKind.UNKNOWN) incomplete = true
            } catch (_: CatalogFailure) {
                incomplete = true
                break
            }
        }
        fun updated(page: FoundationLibraryPage) = FoundationLibraryPage(
            page.books.map { replacements[it.id] ?: it }, page.hasNextPage
        )
        return LibraryEnrichment(FoundationLibrary(updated(library.inProgress),
            updated(library.library)), incomplete)
    }

    override suspend fun acquisitions(bookId: String): List<Acquisition> =
        throw CatalogFailure("unavailable")
}

internal class LibraryEnrichment(val library: FoundationLibrary, val incomplete: Boolean)
