package ru.nyxor.bookfetch

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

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
