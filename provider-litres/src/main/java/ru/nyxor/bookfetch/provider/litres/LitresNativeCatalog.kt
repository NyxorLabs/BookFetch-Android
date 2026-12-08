package ru.nyxor.bookfetch.provider.litres

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONException
import ru.nyxor.bookfetch.provider.Acquisition
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookProvider
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.SearchPage
import java.net.URI

/** Only a separately authorized catalog transport may enable native search.
 * The website session is not an API session and must not be copied here.
 */
internal fun interface LitresNativeSearchTransport {
    suspend fun search(query: String, offset: Int, limit: Int): JSONObject
}

internal class LitresCatalog(
    private val transport: LitresNativeSearchTransport? = null
) : BookProvider {
    override val id = "litres"
    override fun displayName(language: String) = if (language == "ru") "Литрес" else "LitRes"
    override val supportsSearch: Boolean get() = transport != null
    override val searchKinds = setOf(BookKind.TEXT, BookKind.AUDIO)
    // PDF is not necessarily a comic. Unknown types stay unclassified.
    override val downloadKinds = emptySet<String>()
    override fun publicCoverUrl(raw: String): String? = LitresCatalogProtocol.publicCover(raw)
    override suspend fun search(query: String, cursor: String?): SearchPage {
        val client = transport ?: throw CatalogFailure("unavailable")
        val text = query.trim()
        if (text.length !in 3..200) throw CatalogFailure("invalid")
        val offset = if (cursor == null) 0 else
            cursor.takeIf { it.matches(Regex("[0-9]{1,9}")) }?.toIntOrNull()
                ?: throw CatalogFailure("invalid")
        if (offset % LitresCatalogProtocol.PAGE_SIZE != 0) throw CatalogFailure("invalid")
        return LitresCatalogProtocol.normalize(
            client.search(text, offset, LitresCatalogProtocol.PAGE_SIZE), offset)
    }
    override suspend fun acquisitions(bookId: String): List<Acquisition> =
        throw CatalogFailure("unavailable")
}

internal object LitresCatalogProtocol {
    const val PAGE_SIZE = 20
    private val idPattern = Regex("[1-9][0-9]{0,17}")

    /** Documented CataLit search method. The caller must supply valid API credentials. */
    fun request(query: String, offset: Int, fields: Map<String, String>): JSONObject {
        if (fields.keys != setOf("app", "time", "sha", "sid") ||
            fields.values.any { it.isBlank() }) throw CatalogFailure("auth")
        if (query.trim().length !in 3..200 || offset !in 0..999999980 || offset % PAGE_SIZE != 0)
            throw CatalogFailure("invalid")
        return JSONObject().apply {
            fields.forEach { (key, value) -> put(key, value) }
            put("requests", JSONArray().put(JSONObject()
                .put("func", "r_search_arts").put("id", "search_arts")
                .put("param", JSONObject().put("q", query.trim())
                    .put("limit", JSONArray().put(offset).put(PAGE_SIZE)))))
        }
    }

    private fun clean(raw: Any?): String? = (raw as? String)
        ?.filterNot { it.isISOControl() }?.trim()?.take(500)?.takeIf { it.isNotBlank() }

    private fun failure(obj: JSONObject): Nothing = throw CatalogFailure(
        when (obj.optInt("error_code", -1)) {
            101014 -> "rate"
            101043, 101046, 101028 -> "auth"
            101069, 101070, 101071 -> "invalid"
            else -> "unavailable"
        })

    fun normalize(root: JSONObject, offset: Int): SearchPage {
        try {
            if (root.opt("success") == false) failure(root)
            if (root.opt("success") != true) throw CatalogFailure("invalid")
            val result = root.optJSONObject("search_arts") ?: throw CatalogFailure("invalid")
            if (result.opt("success") == false) failure(result)
            if (result.opt("success") != true) throw CatalogFailure("invalid")
            val rows = result.optJSONArray("arts") ?: throw CatalogFailure("invalid")
            if (rows.length() > PAGE_SIZE) throw CatalogFailure("invalid")
            val books = linkedMapOf<String, BookReference>()
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val id = row.optString("id")
                val title = clean(row.opt("title")) ?: continue
                if (!idPattern.matches(id)) continue
                val kind = when (row.optInt("type", -1)) {
                    0 -> BookKind.TEXT
                    1 -> BookKind.AUDIO
                    else -> BookKind.UNKNOWN
                }
                val persons = row.optJSONArray("persons")
                fun names(vararg roles: Int): List<String> =
                    (0 until (persons?.length() ?: 0)).mapNotNull { index ->
                        val person = persons?.optJSONObject(index) ?: return@mapNotNull null
                        if (person.optInt("type", -1) !in roles) null else clean(person.opt("full_name"))
                    }.distinct()
                val cover = if (row.optInt("available", 0) == 1 && id.length >= 2 &&
                    row.optInt("cover_w", 0) > 0) {
                    "https://cv${id[id.length - 2]}.litres.ru/pub/c/cover_200/$id.jpg"
                } else null
                books.putIfAbsent(id, BookReference("litres", id, title,
                    authors = names(0, 54), coverUrl = cover, kind = kind,
                    publisher = clean(row.opt("publisher")), translators = names(1),
                    narrators = names(6)))
            }
            val pages = result.optInt("pages", -1)
            val next = if (rows.length() == PAGE_SIZE && offset <= 999999960 &&
                (pages < 0 || offset / PAGE_SIZE + 1 < pages)) (offset + PAGE_SIZE).toString() else null
            return SearchPage(books.values.toList(), next)
        } catch (_: JSONException) {
            throw CatalogFailure("invalid")
        }
    }

    fun publicCover(raw: String): String? = try {
        val uri = URI(raw)
        raw.takeIf { uri.scheme == "https" && uri.host?.matches(Regex("cv[0-9]\\.litres\\.ru")) == true &&
            uri.port == -1 && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath.matches(Regex("/pub/c/cover_200/[1-9][0-9]{0,17}\\.jpg")) }
    } catch (_: Exception) { null }
}
