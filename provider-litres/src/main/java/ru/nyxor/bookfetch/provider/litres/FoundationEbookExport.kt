package ru.nyxor.bookfetch.provider.litres

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.EbookFormat

/** Official file export flow. Active subscription metadata permits querying
 * the ordinary export API, not an assumption of export entitlement.
 */
internal object FoundationEbookExport {
    private val idPattern = Regex("[1-9][0-9]{0,17}")

    fun requireId(id: String): String =
        id.takeIf { idPattern.matches(it) } ?: throw CatalogFailure("invalid")

    private fun numericId(raw: Any?): String {
        if (raw !is Int && raw !is Long) throw CatalogFailure("invalid")
        return requireId(raw.toString())
    }

    fun purchasedRelease(art: JSONObject, bookId: String): String {
        if (numericId(art.opt("id")) != requireId(bookId) || art.opt("art_type") != 0)
            throw CatalogFailure("unavailable")
        if (art.opt("is_drm") != false) throw CatalogFailure("unavailable")
        // Restrict initial implementation to the exact observed purchase case.
        // Unknown/changed access state requires further verification, never fallback.
        val purchasedAt = art.opt("purchased_at")
        val purchased = (purchasedAt is String && purchasedAt.isNotBlank() &&
            purchasedAt.none { it.isISOControl() }) || (purchasedAt is Number && purchasedAt.toLong() > 0)
        if (!purchased || art.opt("my_art_status") != 1 ||
            art.opt("is_subscription_art") != false ||
            art.opt("is_files_pending_for_download") != false)
            throw CatalogFailure("unavailable")
        return numericId(art.opt("release_file_id"))
    }

    /** Preserve the previously verified purchased path. For a subscription,
     * require positive current access fields before asking the same official
     * export API. The grouped formats and fresh link must still be issued by it.
     * No reader URL synthesis or alternative request after a refusal.
     */
    fun exportCandidateRelease(art: JSONObject, bookId: String): String {
        if (!art.has("purchased_at") || !art.isNull("purchased_at"))
            return purchasedRelease(art,bookId)
        if (numericId(art.opt("id")) != requireId(bookId) ||
            art.opt("art_type") != 0 || art.opt("is_drm") != false ||
            art.opt("is_files_pending_for_download") != false ||
            art.opt("is_available_with_subscription") != true ||
            art.opt("is_available_with_litres_subscription") != true ||
            art.opt("art_subscription_status_for_user") != "active_subscription" ||
            art.opt("is_art_online_readable") != true)
            throw CatalogFailure("unavailable")
        return numericId(art.opt("release_file_id"))
    }

    private fun denied(row: JSONObject): Boolean =
        row.opt("allowed") == false || row.opt("can_be_downloaded") == false ||
            row.opt("drm") == true || row.opt("encrypted") == true || row.opt("is_drm") == true

    // Only the verified subscription PDF case. No reader fallback.
    fun pdfCandidateRelease(art: JSONObject, bookId: String): String {
        if (numericId(art.opt("id")) != requireId(bookId) || art.opt("art_type") != 4 ||
            art.opt("is_drm") != false || art.opt("is_files_pending_for_download") != false ||
            denied(art) || !art.has("purchased_at") || !art.isNull("purchased_at") ||
            art.opt("is_subscription_art") != true ||
            art.opt("is_available_with_subscription") != true ||
            art.opt("is_available_with_litres_subscription") != true ||
            art.opt("art_subscription_status_for_user") != "active_subscription")
            throw CatalogFailure("unavailable")
        return numericId(art.opt("release_file_id"))
    }

    fun pdfBytes(payload: JSONObject, releaseId: String): Long {
        requireId(releaseId)
        val groups = payload.optJSONArray("data") ?: throw CatalogFailure("invalid")
        val matches = mutableListOf<JSONObject>()
        for (i in 0 until groups.length()) {
            val group = groups.getJSONObject(i)
            if (group.opt("file_type") != "pdf_book") continue
            val rows = group.getJSONArray("files")
            for (j in 0 until rows.length()) {
                val row = rows.getJSONObject(j)
                val id = row.opt("id")
                if ((id is Int || id is Long) && id.toString() == releaseId) matches.add(row)
            }
        }
        val row = matches.singleOrNull() ?: throw CatalogFailure("unavailable")
        val size = row.opt("size")
        if (row.opt("mime") != "application/pdf" || row.opt("is_additional") != false ||
            denied(row) || (size !is Int && size !is Long) || (size as Number).toLong() <= 0)
            throw CatalogFailure("unavailable")
        return (size as Number).toLong()
    }

    fun pdfLink(data: JSONObject, bookId: String, releaseId: String): HttpUrl {
        val url = link(data)
        val filename = url.queryParameterValues("fname").singleOrNull()
        if (url.queryParameterValues("art_id") != listOf(requireId(bookId)) ||
            url.queryParameterValues("file_id") != listOf(requireId(releaseId)) ||
            url.queryParameterValues("mimetype") != listOf("application/pdf") ||
            filename.isNullOrBlank() || filename.length <= 4 ||
            !filename.endsWith(".pdf",ignoreCase=true) ||
            filename.any { it.isISOControl() || it == '/' || it.code == 92 })
            throw CatalogFailure("unavailable")
        return url
    }

    fun formats(payload: JSONObject, releaseId: String, epubPending: Boolean): List<EbookFormat> {
        requireId(releaseId)
        val groups = payload.optJSONArray("data") ?: throw CatalogFailure("invalid")
        val found = linkedSetOf<EbookFormat>()
        for (i in 0 until groups.length()) {
            val files = groups.getJSONObject(i).getJSONArray("files")
            for (j in 0 until files.length()) {
                val row = files.getJSONObject(j)
                if (row.opt("is_additional") != false) continue
                val raw = row.opt("id")
                if ((raw !is Int && raw !is Long) || raw.toString() != releaseId) continue
                val format = (row.opt("extension") as? String)?.let { EbookFormat.fromId(it) } ?: continue
                if (format == EbookFormat.PDF || (format == EbookFormat.EPUB && epubPending)) continue
                val size = row.opt("size")
                if (size !is Int && size !is Long) continue
                if ((size as Number).toLong() <= 0) continue
                found.add(format)
            }
        }
        return EbookFormat.entries.filter { it in found }
    }

    /** FB2 is also a local output option when the exact original FB2 ZIP is offered. */
    fun outputFormats(original: List<EbookFormat>): List<EbookFormat> =
        EbookFormat.entries.filter { it in original ||
            (it == EbookFormat.FB2 && EbookFormat.FB2_ZIP in original) }

    fun transferFormat(original: List<EbookFormat>, selected: EbookFormat): EbookFormat =
        when {
            selected in original -> selected
            selected == EbookFormat.FB2 && EbookFormat.FB2_ZIP in original -> EbookFormat.FB2_ZIP
            else -> throw CatalogFailure("unavailable")
        }

    /** Accept the exact returned HTTPS export URL, never manufacture or alter
     * its query/signature. No API credentials are forwarded to content origin.
     */
    fun link(data: JSONObject): HttpUrl {
        val raw = data.opt("link") as? String ?: throw CatalogFailure("invalid")
        val url = raw.toHttpUrlOrNull() ?: throw CatalogFailure("invalid")
        if (!url.isHttps || url.host != "content.litres.ru" || url.port != 443 ||
            url.encodedPath != "/download_book" || url.fragment != null ||
            url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.query.isNullOrEmpty() || raw != url.toString())
            throw CatalogFailure("unavailable")
        return url
    }
}

internal class FoundationEbookResult(
    val session: FoundationSession,
    val formats: List<EbookFormat>,
    val url: HttpUrl? = null,
    val transferFormat: EbookFormat? = null,
    val expectedBytes: Long? = null,
    val releaseId: String? = null
)
