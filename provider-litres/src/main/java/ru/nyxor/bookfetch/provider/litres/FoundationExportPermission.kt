package ru.nyxor.bookfetch.provider.litres

import org.json.JSONObject
import ru.nyxor.bookfetch.provider.CatalogFailure

/** Source-specific permission policy for all original formats.
 * Metadata identifies a candidate, not an export grant. The caller must
 * still obtain a fresh official link and stop on source refusal.
 * Identity, format, manifest and transfer validation remain in their handlers.
 */
internal object FoundationExportPermission {
    fun denied(row: JSONObject): Boolean =
        row.opt("allowed") == false || row.opt("can_be_downloaded") == false ||
            row.opt("drm") == true || row.opt("encrypted") == true || row.opt("is_drm") == true

    fun owned(art: JSONObject): Boolean {
        val value = art.opt("purchased_at")
        val purchased = (value is String && value.isNotBlank() && value.none { it.isISOControl() }) ||
            (value is Number && value.toLong() > 0)
        return purchased && art.opt("my_art_status") == 1 &&
            art.opt("is_subscription_art") == false
    }

    /** Free catalog metadata by itself is not a permission grant.
     * Accept acquired free editions or an explicit source download permission. */
    fun freeExport(art: JSONObject): Boolean =
        art.opt("is_free") == true && !denied(art) &&
            (owned(art) || art.opt("can_be_downloaded") == true)

    fun activeSubscription(art: JSONObject): Boolean =
        art.has("purchased_at") && art.isNull("purchased_at") &&
            art.opt("is_available_with_subscription") == true &&
            art.opt("is_available_with_litres_subscription") == true &&
            art.opt("art_subscription_status_for_user") == "active_subscription"

    private fun requireUnprotectedReady(art: JSONObject) {
        if (art.opt("is_drm") != false || art.opt("is_files_pending_for_download") != false ||
            denied(art)) throw CatalogFailure("unavailable")
    }

    fun requirePurchasedText(art: JSONObject) {
        requireUnprotectedReady(art)
        if (!owned(art)) throw CatalogFailure("unavailable")
    }

    /** Preserve the alpha.51 text policy, including online readiness. */
    fun requireText(art: JSONObject) {
        requireUnprotectedReady(art)
        if (freeExport(art)) return
        if (!art.has("purchased_at") || !art.isNull("purchased_at")) {
            requirePurchasedText(art)
            return
        }
        if (!activeSubscription(art) || art.opt("is_art_online_readable") != true)
            throw CatalogFailure("unavailable")
    }

    /** Preserve the COMIC-004 positive-access policy. */
    fun requirePdf(art: JSONObject) {
        requireUnprotectedReady(art)
        val subscription = art.opt("is_subscription_art") is Boolean && activeSubscription(art)
        if (!owned(art) && !freeExport(art) && !subscription)
            throw CatalogFailure("unavailable")
    }

    fun epubPending(art: JSONObject): Boolean = art.opt("is_epub_pending_for_download") != false

    /** Preserve audio-specific diagnostic reasons and QA behavior. */
    fun requireAudio(art: JSONObject, allowUntakenSubscription: Boolean = false) {
        if (art.opt("is_drm") != false) throw CatalogFailure("audio_access_drm")
        if (art.opt("is_files_pending_for_download") != false) throw CatalogFailure("audio_access_pending")
        if (denied(art))
            throw CatalogFailure("audio_access_denied")
        if (freeExport(art)) return
        val purchasedAt = art.opt("purchased_at")
        val owned = owned(art)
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

}
