package ru.nyxor.bookfetch.provider.litres

import org.json.JSONObject

/** Metadata identifies a candidate, not an export grant. Keep explicit
 * protection and denial checks for all original formats. */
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
}
