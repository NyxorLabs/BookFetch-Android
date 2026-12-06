package ru.nyxor.bookfetch

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class YandexComicExportTest {
    private val url="https://api.bookmate.yandex.net/assets/comic.zip"
    private fun resource()=JSONObject("""{"comicbook":{"uuid":"abc","can_be_read":true,"title":"Fixture"}}""")
    private fun metadata(link: String=url)=JSONObject().put("uris",JSONObject().put("zip",link))

    @Test fun onlySourceProvidedSameOriginArchive() {
        assertEquals(url,YandexComicExport.archiveUrl(resource(),metadata(),"abc"))
        for(bad in listOf("https://other.example/file.zip","http://api.bookmate.yandex.net/file.zip",
            "https://api.bookmate.yandex.net:444/file.zip","https://user@api.bookmate.yandex.net/file.zip",
            "https://api.bookmate.yandex.net/file.zip#fragment","/file.zip")) {
            assertThrows(EpubFailure::class.java) { YandexComicExport.archiveUrl(resource(),metadata(bad),"abc") }
        }
        assertThrows(EpubFailure::class.java) { YandexComicExport.archiveUrl(resource(),JSONObject(),"abc") }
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
