package ru.nyxor.bookfetch

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class YandexComicExportTest {
    private val url="https://api.bookmate.yandex.net/assets/comic.zip"
    private val cdn="https://media.example.org/archives/a.zip?signature=example"
    private fun resource()=JSONObject("""{"comicbook":{"uuid":"abc","can_be_read":true,"title":"Fixture"}}""")
    private fun metadata(link: String=url)=JSONObject().put("uris",JSONObject().put("zip",link))

    @Test fun sourceProvidedArchiveCanBeOnPublicHttpsOrigin() {
        assertEquals(url,YandexComicExport.archiveUrl(resource(),metadata(),"abc"))
        assertEquals(cdn,YandexComicExport.archiveUrl(resource(),metadata(cdn),"abc"))
        assertEquals("fixture-token",YandexComicExport.archiveRequest(url,"fixture-token").header("auth-token"))
        assertNull(YandexComicExport.archiveRequest(cdn,"fixture-token").header("auth-token"))
        for(bad in listOf("http://api.bookmate.yandex.net/file.zip",
            "https://api.bookmate.yandex.net:444/file.zip","https://user@api.bookmate.yandex.net/file.zip",
            "https://api.bookmate.yandex.net/file.zip#fragment","/file.zip",
            "https://127.0.0.1/file.zip","https://[::1]/file.zip","https://localhost/file.zip",
            "https://media.example.org./file.zip")) {
            assertEquals("cbz_origin",assertThrows(EpubFailure::class.java) {
                YandexComicExport.archiveUrl(resource(),metadata(bad),"abc")
            }.code)
        }
        assertEquals("cbz_no_archive",assertThrows(EpubFailure::class.java) {
            YandexComicExport.archiveUrl(resource(),JSONObject(),"abc")
        }.code)
        for(ip in listOf("127.0.0.1","10.0.0.1","192.168.1.1","169.254.169.254","::1"))
            assertFalse(AudioExport.publicAddress(InetAddress.getByName(ip)))
    }

    @Test fun authenticatedComicOriginRequiresConsentAndIsExact() {
        val link="https://comicbook.bookmate.ru/archives/fixture.zip"
        assertEquals(link,YandexComicExport.archiveUrl(resource(),metadata(link),"abc"))
        assertTrue(YandexComicExport.usesAuthenticatedCdn(link))
        assertEquals("consent",assertThrows(EpubFailure::class.java) {
            YandexComicExport.archiveRequest(link,"fixture-token")
        }.code)
        val request=YandexComicExport.archiveRequest(link,"fixture-token",true)
        assertEquals("GET",request.method)
        assertEquals("fixture-token",request.header("auth-token"))
        assertNull(request.header("app-user-agent"))
        assertEquals("BookFetch-Android/1",request.header("User-Agent"))
        for(other in listOf(cdn,"https://comicbook.bookmate.ru.example.org/a.zip",
                "https://sub.comicbook.bookmate.ru/a.zip","https://bookmate.ru/a.zip")) {
            assertFalse(YandexComicExport.usesAuthenticatedCdn(other))
            assertNull(YandexComicExport.archiveRequest(other,"fixture-token",true).header("auth-token"))
        }
        for(bad in listOf("http://comicbook.bookmate.ru/a.zip","https://comicbook.bookmate.ru:444/a.zip",
                "https://user@comicbook.bookmate.ru/a.zip","https://comicbook.bookmate.ru./a.zip")) {
            assertEquals("cbz_origin",assertThrows(EpubFailure::class.java) {
                YandexComicExport.archiveRequest(bad,"fixture-token",true)
            }.code)
        }
    }

    @Test fun authenticatedComicRedirectIsNeverFollowed() {
        val link="https://comicbook.bookmate.ru/archives/fixture.zip"
        for(target in listOf(cdn,"/next.zip",url)) {
            var calls=0
            assertEquals("cbz_redirect",assertThrows(EpubFailure::class.java) {
                YandexComicExport.followArchiveRedirects(YandexComicExport.archiveRequest(link,"fixture-token",true)) { req ->
                    calls++
                    response(req,302,target)
                }
            }.code)
            assertEquals(1,calls)
        }
        var calls=0
        assertEquals("cbz_redirect",assertThrows(EpubFailure::class.java) {
            YandexComicExport.followArchiveRedirects(YandexComicExport.archiveRequest(url,"fixture-token")) { req ->
                calls++
                response(req,302,link)
            }
        }.code)
        assertEquals(1,calls)
        for(code in listOf(401,403,429)) {
            var count=0
            YandexComicExport.followArchiveRedirects(YandexComicExport.archiveRequest(link,"fixture-token",true)) { req ->
                count++
                response(req,code,cdn)
            }.use { assertEquals(code,it.code) }
            assertEquals(1,count)
        }
    }

    @Test fun prefersExplicitExportButNeverGuessesAnArchive() {
        assertNull(YandexComicExport.directArchive(resource(),"abc"))
        val root=resource()
        val export=JSONObject().put("allowed",true).put("url",cdn)
        root.getJSONObject("comicbook").put("export",export)
        assertEquals(cdn,YandexComicExport.directArchive(root,"abc"))
        export.put("allowed",false)
        assertEquals("denied",assertThrows(EpubFailure::class.java) {
            YandexComicExport.directArchive(root,"abc")
        }.code)
        export.put("allowed",true).put("url","")
        assertEquals("cbz_metadata_invalid",assertThrows(EpubFailure::class.java) {
            YandexComicExport.directArchive(root,"abc")
        }.code)
    }

    private fun response(request: Request, code: Int, location: String?=null): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_2).code(code)
            .message("fixture").body("".toResponseBody())
            .apply { if(location!=null) header("Location",location) }.build()

    @Test fun explicitExportRedirectDoesNotLeakCredentialsOrRanges() {
        val requests=mutableListOf<Request>()
        val initial=YandexComicExport.archiveRequest(url,"fixture-token").newBuilder()
            .header("Range","bytes=100-").header("If-Range","fixture-etag").build()
        YandexComicExport.followArchiveRedirects(initial) { req ->
            requests.add(req)
            if(requests.size==1) response(req,302,cdn) else response(req,200)
        }.use { assertEquals(200,it.code) }
        assertEquals(2,requests.size)
        assertEquals("fixture-token",requests[0].header("auth-token"))
        assertNull(requests[1].header("auth-token"))
        assertNull(requests[1].header("Range"))
        assertNull(requests[1].header("If-Range"))
    }

    @Test fun accessDenialIsTerminalEvenWithLocationHeader() {
        for(code in listOf(401,403,429)) {
            var calls=0
            YandexComicExport.followArchiveRedirects(YandexComicExport.archiveRequest(cdn,"fixture-token")) { req ->
                calls++
                response(req,code,url)
            }.use { assertEquals(code,it.code) }
            assertEquals(1,calls)
        }
    }

    @Test fun unsafeOrLoopingRedirectsAreNotFollowed() {
        for(location in listOf("http://media.example.org/next.zip","https://127.0.0.1/x",
                "https://user@media.example.org/x",cdn,url)) {
            var calls=0
            assertEquals("cbz_redirect",assertThrows(EpubFailure::class.java) {
                YandexComicExport.followArchiveRedirects(YandexComicExport.archiveRequest(cdn,"fixture-token")) { req ->
                    calls++
                    response(req,302,location)
                }
            }.code)
            assertEquals(1,calls)
        }
        var calls=0
        assertEquals("cbz_redirect",assertThrows(EpubFailure::class.java) {
            YandexComicExport.followArchiveRedirects(YandexComicExport.archiveRequest(cdn,"fixture-token")) { req ->
                calls++
                response(req,302,"/next"+calls+".zip")
            }
        }.code)
        assertEquals(4,calls)
    }

    @Test fun rejectsDenialUnknownAccessProtectionAndMismatchedId() {
        for(flag in listOf("can_be_read","can_be_downloaded","encrypted","drm")) {
            val root=resource()
            root.getJSONObject("comicbook").put(flag,flag in setOf("encrypted","drm"))
            assertThrows(EpubFailure::class.java) { YandexComicExport.archiveUrl(root,metadata(),"abc") }
        }
        val unknown=resource().apply { getJSONObject("comicbook").remove("can_be_read") }
        assertThrows(EpubFailure::class.java) { YandexComicExport.archiveUrl(unknown,metadata(),"abc") }
        assertThrows(EpubFailure::class.java) { YandexComicExport.archiveUrl(resource(),metadata(),"other") }
        assertThrows(EpubFailure::class.java) {
            YandexComicExport.archiveUrl(resource(),metadata().put("export",JSONObject().put("allowed",false)),"abc")
        }
        assertThrows(EpubFailure::class.java) {
            YandexComicExport.archiveUrl(resource(),metadata().put("encrypted",true),"abc")
        }
    }
}
