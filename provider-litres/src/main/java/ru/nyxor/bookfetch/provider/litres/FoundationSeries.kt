package ru.nyxor.bookfetch.provider.litres

import org.json.JSONObject
import org.json.JSONArray
import ru.nyxor.bookfetch.provider.*

internal class FoundationSeriesMembershipResult(val session: FoundationSession, val memberships: List<SeriesReference>)

internal class FoundationSeriesResult(val session: FoundationSession, val contents: SeriesContents)

internal object FoundationSeriesProtocol {
    private val idPattern = Regex("[1-9][0-9]{0,17}")

    fun memberships(art: JSONObject): List<SeriesReference> {
        val rows = art.optJSONArray("series") ?: return emptyList()
        val found = linkedMapOf<String,SeriesReference>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val raw = row.opt("id")
            if (raw !is Int && raw !is Long) continue
            val id = raw.toString()
            if (!idPattern.matches(id)) continue
            val title = (row.opt("name") as? String)?.filterNot { it.isISOControl() }
                ?.trim()?.takeIf { it.isNotBlank() } ?: continue
            val order = (row.opt("art_order") as? Int)?.takeIf { it > 0 }
            found.putIfAbsent(id,SeriesReference(id,title,order))
        }
        return found.values.toList()
    }

    /** Facets uses top-level pagination/counters, not search extra.next_offset.
     * Only the first-page wire contract is live-confirmed. Never follow next_page URLs. */
    fun normalizeFacets(detail: JSONObject,payload: JSONObject,seriesId: String): SeriesContents {
        val result=normalize(detail,payload,seriesId)
        val pagination=payload.optJSONObject("pagination")
        val terminal=pagination!=null && pagination.has("next_page") && pagination.isNull("next_page")
        val total=(payload.optJSONObject("counters")?.opt("all") as? Int)?.takeIf { it>=0 }
        return result.copy(limited=result.limited || !terminal || total!=result.books.size)
    }

    /** The default around response can be unordered or incomplete.
     * Only members of the selected series are displayed, never inferred siblings. */
    fun normalize(detail: JSONObject, payload: JSONObject, seriesId: String): SeriesContents {
        val rawId = detail.opt("id")
        require((rawId is Int || rawId is Long) && rawId.toString() == seriesId)
        val total = (detail.opt("arts_count") as? Int)?.takeIf { it >= 0 }
        val rows = payload.getJSONArray("data")
        val selected = JSONArray()
        for (i in 0 until rows.length()) {
            val art = rows.getJSONObject(i)
            if (memberships(art).any { it.id == seriesId }) selected.put(art)
        }
        val books = FoundationLibraryProtocol.normalize(JSONObject().put("data",selected)).books
            .map { book -> book.copy(position=book.relatedSeries.first { it.id == seriesId }.position?.toString()) }
            .sortedWith(compareBy<BookReference> {
                when(it.kind) {
                    BookKind.TEXT -> 0
                    BookKind.AUDIO -> 1
                    BookKind.COMIC -> 2
                    else -> 3
                }
            }.thenBy { it.position?.toIntOrNull() ?: Int.MAX_VALUE }.thenBy { it.id })
        val limited = total == null || books.size != total || selected.length() != rows.length() ||
            books.size != selected.length() || books.any { it.position == null }
        return SeriesContents(books,limited)
    }
}
