package ru.nyxor.bookfetch.provider.litres

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.CatalogFailure

class FoundationExportPermissionTest {
    private fun owned() = JSONObject("""{
        "is_drm":false,"is_files_pending_for_download":false,
        "is_subscription_art":false,"my_art_status":1,"purchased_at":"fixture"
    }""")
    private fun subscription() = JSONObject("""{
        "is_drm":false,"is_files_pending_for_download":false,
        "is_subscription_art":true,"my_art_status":0,"purchased_at":null,
        "is_available_with_subscription":true,"is_available_with_litres_subscription":true,
        "art_subscription_status_for_user":"active_subscription","is_art_online_readable":true
    }""")

    @Test fun allFormatPoliciesPreserveRejectionOfProtectionAndExplicitDenial() {
        val validators: List<(JSONObject)->Unit> = listOf(
            FoundationExportPermission::requirePurchasedText,
            FoundationExportPermission::requireText,
            FoundationExportPermission::requirePdf,
            { FoundationExportPermission.requireAudio(it) }
        )
        for (validate in validators) {
            validate(owned())
            for ((field,value) in listOf(
                "is_drm" to true, "is_drm" to JSONObject.NULL,
                "drm" to true, "encrypted" to true,
                "allowed" to false, "can_be_downloaded" to false,
                "is_files_pending_for_download" to true
            )) {
                assertThrows(CatalogFailure::class.java) { validate(owned().put(field,value)) }
            }
            assertThrows(CatalogFailure::class.java) {
                validate(owned().apply { remove("is_drm") })
            }
        }
    }

    @Test fun existingFormatSpecificSubscriptionRulesRemainUnchanged() {
        FoundationExportPermission.requireText(subscription())
        FoundationExportPermission.requirePdf(subscription())
        FoundationExportPermission.requireAudio(subscription())
        val untaken = subscription().put("is_subscription_art",false)
        FoundationExportPermission.requirePdf(untaken)
        FoundationExportPermission.requireAudio(untaken,true)
        assertEquals("audio_access_subscription_false",assertThrows(CatalogFailure::class.java) {
            FoundationExportPermission.requireAudio(untaken)
        }.code)
        assertThrows(CatalogFailure::class.java) {
            FoundationExportPermission.requireText(subscription().put("is_art_online_readable",false))
        }
        val expired=subscription().put("art_subscription_status_for_user","expired")
        assertThrows(CatalogFailure::class.java) { FoundationExportPermission.requireText(expired) }
        assertThrows(CatalogFailure::class.java) { FoundationExportPermission.requirePdf(expired) }
        assertEquals("audio_access_status",assertThrows(CatalogFailure::class.java) {
            FoundationExportPermission.requireAudio(expired)
        }.code)
    }

    @Test fun pendingEpubDefaultsToUnavailable() {
        assertTrue(FoundationExportPermission.epubPending(JSONObject()))
        assertTrue(FoundationExportPermission.epubPending(JSONObject().put("is_epub_pending_for_download",true)))
        assertFalse(FoundationExportPermission.epubPending(JSONObject().put("is_epub_pending_for_download",false)))
    }
}
