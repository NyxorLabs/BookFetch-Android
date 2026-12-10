package ru.nyxor.bookfetch.provider.litres

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.EbookFormat

class FoundationEbookExportTest {
    private fun art() = JSONObject("""{"id":10,"art_type":0,"is_drm":false,
        "is_subscription_art":false,"my_art_status":1,"purchased_at":"fixture-date",
        "is_files_pending_for_download":false,"is_epub_pending_for_download":false,
        "release_file_id":20}""")
    private fun grouped() = JSONObject("""{"data":[{"file_type":"fixture","files":[
        {"id":20,"extension":"fb2.zip","size":100,"is_additional":false},
        {"id":20,"extension":"epub","size":200,"is_additional":false},
        {"id":20,"extension":"txt","size":300,"is_additional":false},
        {"id":20,"extension":null,"size":400,"is_additional":false},
        {"id":21,"extension":"fb2","size":500,"is_additional":false},
        {"id":20,"extension":"fb2","size":500,"is_additional":true}
    ]}]}""")

    @Test fun originalPdfManifestAndLinkExcludePreviewAndDenial() {
        val art = art().put("art_type",4).put("purchased_at",JSONObject.NULL)
            .put("is_subscription_art",true).put("is_available_with_subscription",true)
            .put("is_available_with_litres_subscription",true)
            .put("art_subscription_status_for_user","active_subscription")
            .put("is_art_online_readable",false)
        assertEquals("20",FoundationEbookExport.pdfCandidateRelease(art,"10"))
        val groups=JSONObject("""{"data":[
            {"file_type":"pdf_book","files":[{"id":20,"extension":null,"mime":"application/pdf","size":500,"is_additional":false}]},
            {"file_type":"introductory_fragment_pdf","files":[{"id":21,"mime":"application/pdf","size":10,"is_additional":false}]}
        ]}""")
        assertEquals(500L,FoundationEbookExport.pdfBytes(groups,"20"))
        assertThrows(CatalogFailure::class.java) { FoundationEbookExport.pdfBytes(groups,"21") }
        val url="https://content.litres.ru/download_book?art_id=10&file_id=20&mimetype=application%2Fpdf&fname=book.pdf"
        assertEquals(url,FoundationEbookExport.pdfLink(JSONObject().put("link",url),"10","20").toString())
        assertThrows(CatalogFailure::class.java) { FoundationEbookExport.pdfLink(JSONObject().put("link",url),"10","21") }
        art.put("allowed",false)
        assertThrows(CatalogFailure::class.java) { FoundationEbookExport.pdfCandidateRelease(art,"10") }
    }

    @Test fun comic004RecognizesOwnedFreeAndActiveSubscriptionPdf() {
        val free = art().put("art_type",4).put("is_free",true)
            .put("is_available_with_subscription",false)
            .put("is_available_with_litres_subscription",false)
            .put("art_subscription_status_for_user","no_subscription")
        assertEquals("20",FoundationEbookExport.pdfCandidateRelease(free,"10"))
        val subscription = art().put("art_type",4).put("purchased_at",JSONObject.NULL)
            .put("my_art_status",0).put("is_subscription_art",false)
            .put("is_available_with_subscription",true)
            .put("is_available_with_litres_subscription",true)
            .put("art_subscription_status_for_user","active_subscription")
        assertEquals("20",FoundationEbookExport.pdfCandidateRelease(subscription,"10"))
        val groups=JSONObject("""{"data":[{"file_type":"pdf_book","files":[
            {"id":20,"mime":"application/pdf","size":14600358,"is_additional":false},
            {"id":21,"mime":"application/pdf","size":14600358,"is_additional":false}]}]}""")
        assertEquals(14600358L,FoundationEbookExport.pdfBytes(groups,"20"))
        for (pair in listOf("is_drm" to true,"is_drm" to JSONObject.NULL,
            "allowed" to false,"can_be_downloaded" to false,
            "art_subscription_status_for_user" to "expired")) {
            assertThrows(CatalogFailure::class.java) {
                FoundationEbookExport.pdfCandidateRelease(JSONObject(subscription.toString()).put(pair.first,pair.second),"10")
            }
        }
        val catalogOnly=art().put("art_type",4).put("is_free",true)
            .put("purchased_at",JSONObject.NULL).put("my_art_status",0)
        assertThrows(CatalogFailure::class.java) {
            FoundationEbookExport.pdfCandidateRelease(catalogOnly,"10")
        }
    }

    @Test fun explicitFreeTextExportRequiresSourcePermissionAndRejectsDenials() {
        val free=art().put("is_free",true).put("purchased_at",JSONObject.NULL)
            .put("my_art_status",0).put("can_be_downloaded",true)
        assertEquals("20",FoundationEbookExport.exportCandidateRelease(free,"10"))
        assertThrows(CatalogFailure::class.java) {
            FoundationEbookExport.exportCandidateRelease(free.put("can_be_downloaded",false),"10")
        }
        val data=grouped()
        data.getJSONArray("data").getJSONObject(0).getJSONArray("files").getJSONObject(1).put("allowed",false)
        assertEquals(listOf(EbookFormat.FB2_ZIP),FoundationEbookExport.formats(data,"20",false))
    }

    @Test fun diagnosticsDistinguishLocalRejectionFromOfficialExportRefusal() {
        val local=Fixture().apply { purchased=false }
        val localError=assertThrows(CatalogFailure::class.java) {
            local.client.ebookExport(local.session,"10",null)
        }
        assertEquals("ebook_local_access",localError.code)
        assertEquals(2,local.requests.size)
        val remote=Fixture().apply { groupedStatus=403 }
        val remoteError=assertThrows(CatalogFailure::class.java) {
            remote.client.ebookExport(remote.session,"10",null)
        }
        assertEquals("ebook_source_denied",remoteError.code)
        assertEquals(3,remote.requests.size)
        val unavailable=Fixture().apply { groupedStatus=404 }
        assertEquals("ebook_source_unavailable",assertThrows(CatalogFailure::class.java) {
            unavailable.client.ebookExport(unavailable.session,"10",null)
        }.code)
        val link=Fixture().apply { refuse=true }
        assertEquals("ebook_source_denied",assertThrows(CatalogFailure::class.java) {
            link.client.ebookExport(link.session,"10",EbookFormat.EPUB)
        }.code)
        assertEquals(4,link.requests.size)
    }

    @Test fun onlyOriginalSupportedReleaseFormatsAreOffered() {
        assertEquals("20",FoundationEbookExport.purchasedRelease(art(),"10"))
        assertEquals(listOf(EbookFormat.EPUB,EbookFormat.FB2_ZIP),
            FoundationEbookExport.formats(grouped(),"20",false))
        assertEquals(listOf(EbookFormat.FB2_ZIP),
            FoundationEbookExport.formats(grouped(),"20",true))
    }

    @Test fun deniesNonPurchasedOrProtectedOrPendingEditions() {
        for ((key,value) in listOf("purchased_at" to JSONObject.NULL,"is_drm" to true,
            "is_subscription_art" to true,"my_art_status" to 0,
            "is_files_pending_for_download" to true,"art_type" to 4,"id" to 11)) {
            assertThrows(CatalogFailure::class.java) {
                FoundationEbookExport.purchasedRelease(art().put(key,value),"10")
            }
        }
    }

    @Test fun permitsOnlyExactOfficialExportOrigin() {
        val valid="https://content.litres.ru/download_book?fixture=opaque"
        assertEquals(valid,FoundationEbookExport.link(JSONObject().put("link",valid)).toString())
        for (url in listOf("https://example.invalid/download_book?fixture=opaque",
            "http://content.litres.ru/download_book?fixture=opaque",
            "https://content.litres.ru:444/download_book?fixture=opaque",
            "https://content.litres.ru/download_book_subscr/10/20/",
            "https://content.litres.ru/download_book?fixture=opaque#fragment")) {
            assertThrows(CatalogFailure::class.java) {
                FoundationEbookExport.link(JSONObject().put("link",url))
            }
        }
    }

    private inner class Fixture {
        val requests=mutableListOf<Request>()
        val session=FoundationSession("1","initial","super",42,emptyList())
        var refuse=false
        var purchased=true
        var activeSubscription=false
        var groupedStatus=200
        var noFormats=false
        var subscriptionStatus="active_subscription"
        val client=LitresFoundationAuth("1") { request ->
            requests.add(request)
            val path=request.url.encodedPath
            val payload=when(path) {
                "/foundation/api/users/me" -> JSONObject().put("data",JSONObject().put("id",42))
                "/foundation/api/arts/10" -> JSONObject().put("data",art().apply {
                    if (!purchased) {
                        put("purchased_at",JSONObject.NULL)
                        if (activeSubscription) {
                            put("is_available_with_subscription",true)
                            put("is_available_with_litres_subscription",true)
                            put("is_art_online_readable",true)
                            put("art_subscription_status_for_user",subscriptionStatus)
                            put("my_art_status",0)
                        }
                    }
                })
                "/foundation/api/arts/10/files/grouped" ->
                    if (noFormats) JSONObject().put("data",org.json.JSONArray()) else grouped()
                "/foundation/api/arts/files/20/link" -> JSONObject().put("data",
                    JSONObject().put("link","https://content.litres.ru/download_book?fixture=opaque"))
                else -> error("Unexpected endpoint")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
                .code(when {
                    refuse && path.endsWith("/link") -> 403
                    path.endsWith("/files/grouped") -> groupedStatus
                    else -> 200
                })
                .header("Request-Session-Id","rotated-"+requests.size)
                .body(JSONObject().put("status",200).put("error",JSONObject.NULL)
                    .put("payload",payload).toString().toResponseBody()).build()
        }
    }

    @Test fun discoveryDoesNotRequestLinkAndTransferRevalidatesPurchase() {
        val f=Fixture()
        val discovery=f.client.ebookExport(f.session,"10",null)
        assertEquals(listOf(EbookFormat.EPUB,EbookFormat.FB2,EbookFormat.FB2_ZIP),discovery.formats)
        assertNull(discovery.url)
        assertEquals(3,f.requests.size)
        val result=f.client.ebookExport(discovery.session,"10",EbookFormat.FB2_ZIP)
        assertNotNull(result.url)
        assertEquals(7,f.requests.size)
        assertEquals("fb2.zip",f.requests.last().url.queryParameter("extension"))
        assertEquals("rotated-6",f.requests.last().header("Session-Id"))
        assertTrue(f.requests.all { it.method=="GET" && it.url.host=="api.litres.ru" })
    }

    @Test fun fb2OutputUsesOfferedZipWithoutGuessingRawDownload() {
        val f=Fixture()
        val result=f.client.ebookExport(f.session,"10",EbookFormat.FB2)
        assertEquals(EbookFormat.FB2_ZIP,result.transferFormat)
        assertEquals("fb2.zip",f.requests.last().url.queryParameter("extension"))
        assertEquals(4,f.requests.size)
        assertEquals(EbookFormat.FB2,FoundationEbookExport.transferFormat(
            listOf(EbookFormat.FB2,EbookFormat.FB2_ZIP),EbookFormat.FB2))
        assertEquals(listOf(EbookFormat.FB2,EbookFormat.FB2_ZIP),
            FoundationEbookExport.outputFormats(listOf(EbookFormat.FB2_ZIP)))
    }

    @Test fun activeSubscriptionCanQueryOnlyTheOfficialExportApi() {
        val f=Fixture().apply { purchased=false; activeSubscription=true }
        val discovery=f.client.ebookExport(f.session,"10",null)
        assertEquals(listOf(EbookFormat.EPUB,EbookFormat.FB2,EbookFormat.FB2_ZIP),discovery.formats)
        assertNull(discovery.url)
        assertEquals(3,f.requests.size)
        val result=f.client.ebookExport(discovery.session,"10",EbookFormat.FB2_ZIP)
        assertNotNull(result.url)
        assertEquals(EbookFormat.FB2_ZIP,result.transferFormat)
        assertEquals(7,f.requests.size)
        assertTrue(f.requests.all { it.method=="GET" && it.url.host=="api.litres.ru" })
    }

    @Test fun subscriptionMustRemainActiveAtTransferTime() {
        val f=Fixture().apply { purchased=false; activeSubscription=true }
        val discovery=f.client.ebookExport(f.session,"10",null)
        f.subscriptionStatus="expired"
        assertThrows(CatalogFailure::class.java) {
            f.client.ebookExport(discovery.session,"10",EbookFormat.EPUB)
        }
        assertEquals(5,f.requests.size)
    }

    @Test fun subscriptionWithoutOfficialFormatsCannotRequestDownloadLink() {
        val f=Fixture().apply { purchased=false; activeSubscription=true; noFormats=true }
        assertTrue(f.client.ebookExport(f.session,"10",null).formats.isEmpty())
        assertThrows(CatalogFailure::class.java) {
            f.client.ebookExport(f.session,"10",EbookFormat.FB2_ZIP)
        }
        assertEquals(6,f.requests.size)
        assertFalse(f.requests.any { it.url.encodedPath.endsWith("/link") })
    }

    @Test fun subscriptionApiDenialStopsWithoutReaderFallback() {
        val group=Fixture().apply { purchased=false; activeSubscription=true; groupedStatus=403 }
        assertThrows(CatalogFailure::class.java) { group.client.ebookExport(group.session,"10",null) }
        assertEquals(3,group.requests.size)
        val link=Fixture().apply { purchased=false; activeSubscription=true; refuse=true }
        assertThrows(CatalogFailure::class.java) {
            link.client.ebookExport(link.session,"10",EbookFormat.EPUB)
        }
        assertEquals(4,link.requests.size)
    }

    @Test fun subscriptionCandidateRejectsUnknownProtectionOrAccess() {
        val active=art().put("purchased_at",JSONObject.NULL)
            .put("is_available_with_subscription",true)
            .put("is_available_with_litres_subscription",true)
            .put("is_art_online_readable",true)
            .put("art_subscription_status_for_user","active_subscription")
        assertEquals("20",FoundationEbookExport.exportCandidateRelease(active,"10"))
        for ((key,value) in listOf("is_drm" to JSONObject.NULL,"is_drm" to true,
            "is_files_pending_for_download" to true,"is_available_with_subscription" to false,
            "is_available_with_litres_subscription" to false,"is_art_online_readable" to false,
            "art_subscription_status_for_user" to "expired","art_type" to 4,"id" to 11)) {
            assertThrows(CatalogFailure::class.java) {
                FoundationEbookExport.exportCandidateRelease(JSONObject(active.toString()).put(key,value),"10")
            }
        }
    }

    @Test fun unavailableFormatAndDeniedExportNeverFallback() {
        assertThrows(CatalogFailure::class.java) {
            FoundationEbookExport.transferFormat(listOf(EbookFormat.EPUB),EbookFormat.FB2)
        }
        val denied=Fixture()
        denied.refuse=true
        assertThrows(CatalogFailure::class.java) {
            denied.client.ebookExport(denied.session,"10",EbookFormat.EPUB)
        }
        assertEquals(4,denied.requests.size)
        val subscription=Fixture()
        subscription.purchased=false
        assertThrows(CatalogFailure::class.java) {
            subscription.client.ebookExport(subscription.session,"10",null)
        }
        assertEquals(2,subscription.requests.size)
    }
}
