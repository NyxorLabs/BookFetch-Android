package ru.nyxor.bookfetch.provider.litres

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.CatalogFailure

class FoundationAudioExportTest {
    private fun file(id: Long, name: String = "$id.mp3", size: Long = 123L) =
        JSONObject().put("id", id).put("filename", name).put("size", size)
            .put("is_additional", false).put("mime", "audio/mpeg")

    private fun group(type: String, vararg files: JSONObject) =
        JSONObject().put("file_type", type).put("files", JSONArray(files.toList()))

    private fun payload(vararg groups: JSONObject) =
        JSONObject().put("data", JSONArray(groups.toList()))

    private fun rejected(block: () -> Unit) {
        try {
            block()
            fail("Expected catalog failure")
        } catch (_: CatalogFailure) {
            // Expected: do not accept ambiguous or unauthorized exports.
        }
    }

    @Test fun freeAudioRequiresPositiveExportEvidenceAndNoProtection() {
        val free=JSONObject("""{"id":10,"art_type":1,"is_drm":false,
            "is_files_pending_for_download":false,"is_free":true,
            "can_be_downloaded":true}""")
        FoundationAudioExport.requireCandidate(free,"10")
        rejected { FoundationAudioExport.requireCandidate(JSONObject(free.toString()).put("is_drm",true),"10") }
        rejected { FoundationAudioExport.requireCandidate(JSONObject(free.toString()).put("can_be_downloaded",false),"10") }
        free.remove("can_be_downloaded")
        rejected { FoundationAudioExport.requireCandidate(free,"10") }
    }

    @Test fun preservesOrderAndIgnoresAlternateGroups() {
        val result = FoundationAudioExport.chapters(payload(
            group("introductory_fragment_mp3", file(99)),
            group("standard_quality_mp3", file(20), file(10)),
            group("zip_with_mp3", file(98))
        ), true)
        assertEquals(listOf("20", "10"), result.map { it.id })
        assertEquals(listOf(1, 2), result.map { it.position })
        assertEquals(listOf("20.mp3", "10.mp3"), result.map { it.filename })
    }

    @Test fun acceptsObserved64KbpsGroupWithoutMixingPreviewOrOtherFormats() {
        val chapters = (1L..28L).map { file(it) }.toTypedArray()
        val result = FoundationAudioExport.chapters(payload(
            group("introductory_fragment_mp3", file(99)),
            group("standard_quality_mp3_64kbps", *chapters),
            group("mobile_version_mp4", file(98).put("mime", "audio/m4b")),
            group("zip_with_mp3", file(97).put("mime", "application/zip"))
        ), true)
        assertEquals((1L..28L).map { it.toString() }, result.map { it.id })
        assertEquals((1..28).toList(), result.map { it.position })
    }

    @Test fun alternativeMp3GroupRetainsPermissionAndIntegrityChecks() {
        val type = "standard_quality_mp3_64kbps"
        rejected { FoundationAudioExport.chapters(payload(group(type, file(1))), false) }
        rejected { FoundationAudioExport.chapters(payload(group(type, file(1).put("allowed", false))), true) }
        rejected { FoundationAudioExport.chapters(payload(group(type, file(1).put("encrypted", true))), true) }
        rejected { FoundationAudioExport.chapters(payload(group(type, file(1), file(1))), true) }
        rejected { FoundationAudioExport.chapters(payload(group(type, file(1)), group(type, file(2))), true) }
        rejected { FoundationAudioExport.chapters(payload(group(type, file(1)), group("standard_quality_mp3", file(2))), true) }
        rejected { FoundationAudioExport.chapters(payload(group("unknown_quality_mp3", file(1))), true) }
    }

    @Test fun discoversAndSelectsDistinctSourceVariantsWithoutMixing() {
        val data = payload(group("standard_quality_mp3", file(1), file(2)),
            group("standard_quality_mp3_64kbps",file(3)),
            group("introductory_fragment_mp3",file(99)))
        val options = FoundationAudioExport.variants(data)
        assertEquals(listOf("standard_quality_mp3","standard_quality_mp3_64kbps"),options.map { it.id })
        assertEquals(listOf(2,1),options.map { it.chapters })
        assertEquals(listOf(246L,123L),options.map { it.bytes })
        assertEquals(listOf("3"),FoundationAudioExport.chapters(data,true,options[1].id).map { it.id })
        assertEquals(listOf("1","2"),FoundationAudioExport.chapters(data,true,options[0].id).map { it.id })
        rejected { FoundationAudioExport.chapters(data,true,"unknown") }
        rejected { FoundationAudioExport.chapters(payload(group(options[0].id,file(1))),true,options[1].id) }
        rejected { FoundationAudioExport.chapters(data,false,options[1].id) }
    }

    @Test fun originalM4bRequiresExplicitChoiceAndSinglePermittedFile() {
        val type = FoundationAudioExport.M4B_VARIANT
        val original = file(98,"book.m4b").put("mime","audio/m4b")
        val mixed = payload(group("standard_quality_mp3",file(1)),group(type,original))
        assertEquals(listOf("standard_quality_mp3",type),FoundationAudioExport.variants(mixed).map { it.id })
        assertEquals("1",FoundationAudioExport.chapters(mixed,true).single().id)
        val selected = FoundationAudioExport.chapters(mixed,true,type).single()
        assertEquals("audio/m4b", selected.mime)
        assertEquals("book.m4b", selected.filename)
        val url = "https://content.litres.ru/download_book?art_id=10&file_id=98&mimetype=audio%2Fm4b&fname=book.m4b"
        assertEquals(url, FoundationAudioExport.link(JSONObject().put("link",url),"10",selected).toString())
        rejected { FoundationAudioExport.link(JSONObject().put("link",url.replace("m4b","mpeg")),"10",selected) }
        rejected { FoundationAudioExport.chapters(mixed,false,type) }
        rejected { FoundationAudioExport.chapters(payload(group(type,original,original)),true,type) }
        rejected { FoundationAudioExport.chapters(payload(group(type,file(99,"bad.mp3").put("mime","audio/m4b"))),true,type) }
        rejected { FoundationAudioExport.chapters(payload(group(type,original.put("allowed",false))),true,type) }
    }

    @Test fun originalZipRequiresExplicitChoiceAndSinglePermittedArchive() {
        val type = FoundationAudioExport.ZIP_VARIANT
        val archive = file(98,"book.zip").put("mime","application/zip")
        val mixed = payload(group("standard_quality_mp3",file(1)),group(type,archive))
        assertEquals(listOf("standard_quality_mp3",type),FoundationAudioExport.variants(mixed).map { it.id })
        assertEquals("1",FoundationAudioExport.chapters(mixed,true).single().id)
        val selected = FoundationAudioExport.chapters(mixed,true,type).single()
        assertEquals("application/zip", selected.mime)
        val url = "https://content.litres.ru/download_book?art_id=10&file_id=98&mimetype=application%2Fzip&fname=book.zip"
        assertEquals(url, FoundationAudioExport.link(JSONObject().put("link",url),"10",selected).toString())
        rejected { FoundationAudioExport.chapters(mixed,false,type) }
        rejected { FoundationAudioExport.chapters(payload(group(type,archive,archive)),true,type) }
        rejected { FoundationAudioExport.chapters(payload(group(type,file(99,"bad.mp3").put("mime","application/zip"))),true,type) }
        rejected { FoundationAudioExport.chapters(payload(group(type,archive.put("allowed",false))),true,type) }
    }

    @Test fun durationAndEstimatedBitrateAreComputedPerVariant() {
        val data = payload(group("standard_quality_mp3",
            file(1,size=8000000L).put("seconds",500),
            file(2,size=4000000L).put("seconds",1000)),
            group("mobile_version_mp4",file(3,"book.m4b",15000000L)
                .put("mime","audio/m4b").put("seconds",1500)))
        val options = FoundationAudioExport.variants(data)
        assertEquals(listOf(1500L,1500L), options.map { it.durationSeconds })
        assertEquals(listOf(64L,80L), options.map { it.estimatedKbps })
    }

    @Test fun missingInvalidOrOverflowingDurationDoesNotRejectSource() {
        for (value in listOf(JSONObject.NULL,0,-1,"500",1.5,Long.MAX_VALUE)) {
            val data = payload(group("standard_quality_mp3",
                file(1).put("seconds",value),file(2).put("seconds",500)))
            val option = FoundationAudioExport.variants(data).single()
            assertNull(option.durationSeconds)
            assertNull(option.estimatedKbps)
            assertEquals(2, FoundationAudioExport.chapters(data,true).size)
        }
        val missing = FoundationAudioExport.variants(payload(group("standard_quality_mp3",file(1)))).single()
        assertNull(missing.durationSeconds)
        assertNull(missing.estimatedKbps)
    }

    @Test fun discoveryExcludesDuplicateAndDeniedVariants() {
        val data = payload(group("standard_quality_mp3",file(1)),
            group("standard_quality_mp3",file(2)),
            group("standard_quality_mp3_64kbps",file(3).put("allowed",false)))
        rejected { FoundationAudioExport.variants(data) }
    }

    @Test fun rejectsMissingPermissionAndPreviewOnly() {
        rejected { FoundationAudioExport.chapters(payload(group("standard_quality_mp3", file(1))), false) }
        rejected { FoundationAudioExport.chapters(payload(group("introductory_fragment_mp3", file(1))), true) }
    }

    @Test fun rejectsDeniedProtectedAndMalformedFiles() {
        for (row in listOf(
            file(1).put("allowed", false),
            file(1).put("can_be_downloaded", false),
            file(1).put("drm", true),
            file(1).put("is_drm", true),
            file(1).put("encrypted", true),
            file(1).put("is_additional", true),
            file(1).put("mime", "text/html"),
            file(1, "../x.mp3"),
            file(1, size = 0)
        )) rejected { FoundationAudioExport.chapters(payload(group("standard_quality_mp3", row)), true) }
    }

    @Test fun rejectsDuplicateIdsAmbiguousGroupsAndOverflow() {
        rejected { FoundationAudioExport.chapters(payload(group("standard_quality_mp3", file(1), file(1))), true) }
        rejected { FoundationAudioExport.chapters(payload(group("standard_quality_mp3", file(1)), group("standard_quality_mp3", file(2))), true) }
        rejected { FoundationAudioExport.chapters(payload(group("standard_quality_mp3", file(1, size = Long.MAX_VALUE), file(2))), true) }
    }
}
