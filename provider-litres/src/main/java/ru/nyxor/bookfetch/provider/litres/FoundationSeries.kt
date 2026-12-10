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

    const val PAGE_SIZE=24

    /** First-page parameters are observed; offset continuation is pending live QA.
     * Never follow arbitrary next_page URLs. Advance only after a full valid page
     * with explicit continuation and consistent counts. */
    fun normalizeFacets(detail: JSONObject,payload: JSONObject,seriesId: String,
        offset: Int=0): SeriesContents {
        require(offset>=0 && offset%PAGE_SIZE==0)
        val result=normalize(detail,payload,seriesId)
        val pagination=payload.optJSONObject("pagination")
        val terminal=pagination!=null && pagination.has("next_page") && pagination.isNull("next_page")
        val hasNext=pagination!=null && pagination.has("next_page") && !pagination.isNull("next_page")
        val total=(payload.optJSONObject("counters")?.opt("all") as? Int)?.takeIf { it>=0 }
        val count=payload.getJSONArray("data").length()
        val end=offset.toLong()+count
        val valid=total!=null && detail.opt("arts_count")==total &&
            count==result.books.size && count<=PAGE_SIZE && end<=total.toLong() &&
            result.books.all { it.position!=null && BookKind.downloadable(it.kind) }
        val cursor=if(valid && hasNext && count==PAGE_SIZE && end<requireNotNull(total).toLong())
            end.toString() else null
        return result.copy(limited=!(valid && terminal && end==total?.toLong()),
            nextCursor=cursor,totalItems=total)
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
