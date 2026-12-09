package ru.nyxor.bookfetch.provider.litres

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ru.nyxor.bookfetch.provider.Acquisition
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookProvider
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.SearchPage

internal object FoundationSearchProtocol {
    fun normalize(payload: JSONObject, offset: Int): SearchPage {
        val rows = payload.getJSONArray("data")
        val instances = JSONArray()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val type = row.getString("type")
            if (type !in setOf("text_book", "audiobook")) continue
            val art = row.getJSONObject("instance")
            instances.put(art)
        }
        // Same metadata contract as the personal library. Never infer ComicBook
        // from art_type 4, symbols_count or sales labels.
        val books = FoundationLibraryProtocol.normalize(JSONObject().put("data", instances)).books
        val pagination = payload.getJSONObject("extra").getJSONObject("pagination")
        require(pagination.has("next_offset"))
        val next = if (pagination.isNull("next_offset")) null else {
            val value = pagination.get("next_offset")
            require(value is Int && value > offset)
            value.toString()
        }
        return SearchPage(books, next)
    }
}

/** Public search over Foundation API. No per-book HTML requests. */
internal class FoundationSearchCatalog(
    private val request: (String, Int) -> SearchPage =
        LitresFoundationAuth(LITRES_FOUNDATION_APP_ID)::search
) : BookProvider {
    override val id = "litres"
    override fun displayName(language: String) = if (language == "ru") "Литрес" else "LitRes"
    override val publicSearch = true
    // Type 4 remains visible under All, until a reliable comic discriminator is available.
    override val searchKinds = setOf(BookKind.TEXT, BookKind.AUDIO)
    override fun publicSourceUrl(book: BookReference) = LitresPublicProtocol.source(book)
    override fun publicCoverUrl(raw: String) = FoundationLibraryProtocol.cover(raw)

    override suspend fun search(query: String, cursor: String?): SearchPage {
        val text = query.trim()
        if (text.length !in 3..200) throw CatalogFailure("invalid")
        val offset = if (cursor == null) 0 else
            cursor.takeIf { it.matches(Regex("[1-9][0-9]{0,9}")) }?.toIntOrNull()
                ?: throw CatalogFailure("invalid")
        return withContext(Dispatchers.IO) { request(text, offset) }
    }

    override suspend fun acquisitions(bookId: String): List<Acquisition> =
        throw CatalogFailure("unavailable")
}
