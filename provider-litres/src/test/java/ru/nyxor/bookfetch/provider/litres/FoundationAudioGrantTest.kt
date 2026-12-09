package ru.nyxor.bookfetch.provider.litres

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.CatalogFailure

class FoundationAudioGrantTest {
    private val chapter = FoundationAudioChapter("20", 1, "01.mp3", 123L)
    private fun owned() = JSONObject().put("id", 10).put("art_type", 1)
        .put("is_drm", false).put("is_files_pending_for_download", false)
        .put("purchased_at", "2026-01-01").put("my_art_status", 1)
        .put("is_subscription_art", false)
    private fun subscription() = JSONObject().put("id", 10).put("art_type", 1)
        .put("is_drm", false).put("is_files_pending_for_download", false)
        .put("purchased_at", JSONObject.NULL).put("is_available_with_subscription", true)
        .put("is_available_with_litres_subscription", true)
        .put("art_subscription_status_for_user", "active_subscription")
        .put("is_subscription_art", true).put("my_art_status", 0)
        .put("is_art_online_readable", false)
    private fun rejected(block: () -> Unit) {
        try { block(); fail("Expected catalog failure") } catch (_: CatalogFailure) {}
    }
    @Test fun permitsCandidateButRejectsUnentitledOrProtectedArt() {
        FoundationAudioExport.requireCandidate(owned(), "10")
        FoundationAudioExport.requireCandidate(subscription(), "10")
        rejected { FoundationAudioExport.requireCandidate(owned().put("is_drm",true), "10") }
        rejected { FoundationAudioExport.requireCandidate(owned().put("my_art_status",0), "10") }
        rejected { FoundationAudioExport.requireCandidate(subscription().put("art_subscription_status_for_user","expired"), "10") }
        rejected { FoundationAudioExport.requireCandidate(subscription().put("is_files_pending_for_download",true), "10") }
        rejected { FoundationAudioExport.requireCandidate(owned(), "11") }
    }

    @Test fun audio003SubscriptionMetadataIsOnlyAnExportCandidate() {
        for (id in listOf(33579126, 2469805)) {
            val art = subscription().put("id",id)
            FoundationAudioExport.requireCandidate(art,id.toString())
        }
        rejected { FoundationAudioExport.requireCandidate(subscription().put("is_subscription_art",false),"10") }
        rejected { FoundationAudioExport.requireCandidate(subscription().put("is_available_with_subscription",false),"10") }
        rejected { FoundationAudioExport.requireCandidate(subscription().put("is_available_with_litres_subscription",false),"10") }
        rejected { FoundationAudioExport.requireCandidate(subscription().put("can_be_downloaded",false),"10") }
        rejected { FoundationAudioExport.requireCandidate(subscription().put("allowed",false),"10") }
        rejected { FoundationAudioExport.requireCandidate(subscription().put("is_drm",true),"10") }
        rejected { FoundationAudioExport.requireCandidate(subscription().apply { remove("art_subscription_status_for_user") },"10") }
    }

    @Test fun qaUntakenSubscriptionIsOnlyACandidateAndDenialsRemainTerminal() {
        val art = subscription().put("is_subscription_art", false)
        rejected { FoundationAudioExport.requireCandidate(art, "10") }
        FoundationAudioExport.requireCandidate(art, "10", allowUntakenSubscription = true)
        val denied = listOf(
            subscription().put("is_subscription_art", false).put("allowed", false),
            subscription().put("is_subscription_art", false).put("can_be_downloaded", false),
            subscription().put("is_subscription_art", false).put("is_drm", true),
            subscription().put("is_subscription_art", false).put("is_files_pending_for_download", true),
            subscription().put("is_subscription_art", false).put("is_available_with_subscription", false),
            subscription().put("is_subscription_art", false).put("is_available_with_litres_subscription", false),
            subscription().put("is_subscription_art", false).put("art_subscription_status_for_user", "expired"),
            subscription().put("is_subscription_art", false).apply { remove("purchased_at") },
            subscription().apply { remove("is_subscription_art") },
            subscription().put("is_subscription_art", JSONObject.NULL),
            subscription().put("is_subscription_art", "false")
        )
        for (invalid in denied) rejected {
            FoundationAudioExport.requireCandidate(invalid, "10", allowUntakenSubscription = true)
        }
    }

    @Test fun audio004IdenticalSubscriptionMetadataPassesForAllThreeEditions() {
        for (id in listOf(2469805,33579126,5705534)) {
            FoundationAudioExport.requireCandidate(subscription().put("id",id),id.toString())
        }
    }

    @Test fun refusalReasonsDoNotChangeEligibility() {
        val cases = listOf(
            subscription().put("is_drm",true) to "audio_access_drm",
            subscription().put("is_files_pending_for_download",true) to "audio_access_pending",
            subscription().put("allowed",false) to "audio_access_denied",
            subscription().put("is_subscription_art",false) to "audio_access_subscription_false",
            subscription().apply { remove("is_subscription_art") } to "audio_access_subscription_missing",
            subscription().put("is_subscription_art",JSONObject.NULL) to "audio_access_subscription_null",
            subscription().put("is_subscription_art","true") to "audio_access_subscription_type",
            subscription().put("is_available_with_subscription",false) to "audio_access_availability",
            subscription().put("art_subscription_status_for_user","expired") to "audio_access_status",
            subscription().apply { remove("purchased_at") } to "audio_access_purchase",
            subscription().put("art_type",0) to "audio_access_identity"
        )
        for ((art,expected) in cases) {
            val error = assertThrows(CatalogFailure::class.java) {
                FoundationAudioDiagnostics.at("audio_access") {
                    FoundationAudioExport.requireCandidate(art,"10")
                }
            }
            assertEquals(expected,error.code)
        }
    }

    @Test fun requiresExactOfficialLinkAndChapterIdentity() {
        val url = "https://content.litres.ru/download_book?art_id=10&file_id=20&mimetype=audio%2Fmpeg&fname=01.mp3&md5=synthetic"
        fun data(value: String) = JSONObject().put("link", value)
        assertEquals(url, FoundationAudioExport.link(data(url),"10",chapter).toString())
        for (invalid in listOf(
            url.replace("content.litres.ru","example.org"),
            url.replace("file_id=20","file_id=21"),
            url.replace("art_id=10","art_id=11"),
            url.replace("01.mp3","02.mp3"),
            url.replace("audio%2Fmpeg","text%2Fhtml"),
            url + "&file_id=21"
        )) rejected { FoundationAudioExport.link(data(invalid),"10",chapter) }
    }
}
