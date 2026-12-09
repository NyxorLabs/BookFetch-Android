package ru.nyxor.bookfetch.provider.litres

import okhttp3.HttpUrl
import org.json.JSONObject
import org.json.JSONArray
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.AudioSourceVariant
import ru.nyxor.bookfetch.provider.CatalogFailure

internal data class FoundationAudioChapter(
    val id: String,
    val position: Int,
    val filename: String,
    val bytes: Long,
    val mime: String = "audio/mpeg"
)

/** Metadata normalization only. Playback metadata alone is not an export grant.
 * The caller must establish permission independently before invoking this parser.
 * Preserve source ordering and exclude preview and alternate container groups.
 */
internal object FoundationAudioExport {
    /** Eligibility for asking the normal export endpoint, not a file grant. */
    fun requireCandidate(art: JSONObject, bookId: String, allowUntakenSubscription: Boolean = false) {
        if (positiveLong(art.opt("id")).toString() != FoundationEbookExport.requireId(bookId) ||
            art.opt("art_type") != 1) throw CatalogFailure("audio_access_identity")
        if (art.opt("is_drm") != false) throw CatalogFailure("audio_access_drm")
        if (art.opt("is_files_pending_for_download") != false) throw CatalogFailure("audio_access_pending")
        if (art.opt("can_be_downloaded") == false || art.opt("allowed") == false)
            throw CatalogFailure("audio_access_denied")
        val purchasedAt = art.opt("purchased_at")
        val purchased = (purchasedAt is String && purchasedAt.isNotBlank() &&
            purchasedAt.none { it.isISOControl() }) || (purchasedAt is Number && purchasedAt.toLong() > 0)
        val owned = purchased && art.opt("my_art_status") == 1 &&
            art.opt("is_subscription_art") == false
        // AUDIO-003: both verified subscription audiobooks report online_readable=false.
        // This is a candidate for the official export request, not permission to
        // download. A fresh server-issued export link remains mandatory.
        // AUDIO-016: browser model names this flag isArtTakenEarlierBySubscriptions.
        // QA only: an explicit boolean false can be a not-yet-taken title.
        // Keep malformed metadata, explicit denials and inactive subscriptions rejected.
        val subscriptionFlag = art.opt("is_subscription_art")
        val subscriptionFlagValid = subscriptionFlag == true ||
            (allowUntakenSubscription && subscriptionFlag == false)
        val subscription = art.has("purchased_at") && art.isNull("purchased_at") &&
            subscriptionFlagValid &&
            art.opt("is_available_with_subscription") == true &&
            art.opt("is_available_with_litres_subscription") == true &&
            art.opt("art_subscription_status_for_user") == "active_subscription"
        if (!owned && !subscription) {
            // Stable diagnostic codes for the current acceptance predicate.
            val reason = when {
                purchasedAt != JSONObject.NULL && purchasedAt != null -> "audio_access_purchase"
                !art.has("purchased_at") -> "audio_access_purchase"
                !subscriptionFlagValid -> when {
                    !art.has("is_subscription_art") -> "audio_access_subscription_missing"
                    art.isNull("is_subscription_art") -> "audio_access_subscription_null"
                    art.opt("is_subscription_art") == false -> "audio_access_subscription_false"
                    else -> "audio_access_subscription_type"
                }
                art.opt("is_available_with_subscription") != true -> "audio_access_availability"
                art.opt("is_available_with_litres_subscription") != true -> "audio_access_availability"
                art.opt("art_subscription_status_for_user") != "active_subscription" -> "audio_access_status"
                else -> "audio_access"
            }
            throw CatalogFailure(reason)
        }
    }

    /** Bind the official returned export link to the requested book and chapter.
     * Do not change the returned URL or use the preview/reader endpoints.
     */
    fun link(data: JSONObject, bookId: String, chapter: FoundationAudioChapter): HttpUrl {
        val url = FoundationEbookExport.link(data)
        val expected = mapOf("art_id" to FoundationEbookExport.requireId(bookId),
            "file_id" to chapter.id, "mimetype" to chapter.mime, "fname" to chapter.filename)
        if (expected.any { (key, value) -> url.queryParameterValues(key) != listOf(value) })
            throw CatalogFailure("invalid")
        return url
    }

    fun metadata(art: JSONObject, bookId: String): BookReference? {
        // Optional descriptive metadata is not an entitlement decision.
        return try {
            FoundationLibraryProtocol.normalize(JSONObject().put("data", JSONArray().put(art)))
                .books.singleOrNull()?.takeIf { it.id == bookId && it.kind == BookKind.AUDIO }
        } catch (_: org.json.JSONException) { null }
        catch (_: IllegalArgumentException) { null }
    }

    private fun positiveLong(value: Any?): Long {
        if (value !is Int && value !is Long) throw CatalogFailure("invalid")
        return (value as Number).toLong().takeIf { it > 0 }
            ?: throw CatalogFailure("invalid")
    }

    const val M4B_VARIANT = "mobile_version_mp4"
    const val ZIP_VARIANT = "zip_with_mp3"
    private val mp3Variants = listOf("standard_quality_mp3", "standard_quality_mp3_64kbps")
    val variantIds = mp3Variants + listOf(M4B_VARIANT, ZIP_VARIANT)

    fun variants(payload: JSONObject): List<AudioSourceVariant> {
        val groups = payload.optJSONArray("data") ?: throw CatalogFailure("invalid")
        val ids = (0 until groups.length()).map {
            groups.optJSONObject(it)?.optString("file_type") ?: throw CatalogFailure("invalid")
        }
        return variantIds.filter { id -> ids.count { it == id } == 1 }.mapNotNull { id ->
            try {
                val files = chapters(payload, true, id)
                val group = (0 until groups.length()).mapNotNull { groups.optJSONObject(it) }
                    .single { it.optString("file_type") == id }
                AudioSourceVariant(id, files.size, files.sumOf { it.bytes },
                    durationSeconds(group.getJSONArray("files")))
            } catch (_: CatalogFailure) { null }
        }.also { if (it.isEmpty()) throw CatalogFailure("unavailable") }
    }

    // Optional descriptive metadata only: invalid or incomplete durations must
    // neither prevent a permitted export nor become part of the grant/cache identity.
    private fun durationSeconds(files: JSONArray): Long? {
        var total = 0L
        for (i in 0 until files.length()) {
            val value = files.optJSONObject(i)?.opt("seconds")
            val seconds = when (value) {
                is Int -> value.toLong()
                is Long -> value
                else -> return null
            }
            if (seconds <= 0 || seconds > Long.MAX_VALUE - total) return null
            total += seconds
        }
        return total.takeIf { it > 0 }
    }

    fun chapters(payload: JSONObject, exportPermitted: Boolean, variant: String? = null): List<FoundationAudioChapter> {
        if (!exportPermitted || (variant != null && variant !in variantIds)) throw CatalogFailure("unavailable")
        val groups = payload.optJSONArray("data") ?: throw CatalogFailure("invalid")
        val matching = (0 until groups.length()).map {
            groups.optJSONObject(it) ?: throw CatalogFailure("invalid")
        }.filter {
            // AUDIO-006: both group names describe full original MP3 chapters.
            // A unique group is still required; never mix alternate editions
            // or select a preview when an export group is unavailable.
            val type = it.optString("file_type")
            if (variant == null) type in mp3Variants else type == variant
        }
        val files = matching.singleOrNull()?.optJSONArray("files")
            ?: throw CatalogFailure("unavailable")
        val m4b = variant == M4B_VARIANT
        val zip = variant == ZIP_VARIANT
        if (files.length() == 0 || ((m4b || zip) && files.length() != 1)) throw CatalogFailure("unavailable")
        val mime = when { zip -> "application/zip"; m4b -> "audio/m4b"; else -> "audio/mpeg" }
        val extension = when { zip -> ".zip"; m4b -> ".m4b"; else -> ".mp3" }
        val seen = mutableSetOf<String>()
        var total = 0L
        return (0 until files.length()).map { index ->
            val file = files.optJSONObject(index) ?: throw CatalogFailure("invalid")
            if (file.opt("is_additional") != false ||
                file.opt("drm") == true || file.opt("encrypted") == true ||
                file.opt("allowed") == false || file.opt("can_be_downloaded") == false ||
                file.optString("mime") != mime)
                throw CatalogFailure("unavailable")
            val id = FoundationEbookExport.requireId(positiveLong(file.opt("id")).toString())
            if (!seen.add(id)) throw CatalogFailure("invalid")
            val name = file.opt("filename") as? String ?: throw CatalogFailure("invalid")
            if (!name.endsWith(extension, ignoreCase = true) ||
                name.any { it.isISOControl() || it == '/' || it == '\\' } ||
                name.isBlank()) throw CatalogFailure("invalid")
            val bytes = positiveLong(file.opt("size"))
            if (bytes > Long.MAX_VALUE - total) throw CatalogFailure("invalid")
            total += bytes
            FoundationAudioChapter(id, index + 1, name, bytes, mime)
        }
    }
}

/** A fresh export response. The link is present only for the requested chapter. */
internal class FoundationAudioResult(
    val session: FoundationSession,
    val chapters: List<FoundationAudioChapter>,
    val url: HttpUrl? = null,
    val book: BookReference? = null,
    val variants: List<AudioSourceVariant> = emptyList()
)
