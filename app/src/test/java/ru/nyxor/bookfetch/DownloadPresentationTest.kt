package ru.nyxor.bookfetch

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DownloadPresentationTest {
    @Test fun chapterProgressDoesNotPretendToKnowBookBytes() {
        val row = DownloadJobEntity("id","yandex","AudioBook:book","Title",createdAt=1,
            chaptersDone=2,chaptersTotal=10,chapterBytes=50,chapterTotalBytes=100)
        assertEquals(0.25f,requireNotNull(DownloadPresentation.chapterFraction(row)),0.0001f)
        assertEquals(0.2f,requireNotNull(DownloadPresentation.chapterFraction(row.copy(chapterTotalBytes=null))),0.0001f)
        assertEquals(1f,requireNotNull(DownloadPresentation.chapterFraction(row.copy(chaptersDone=10))),0.0001f)
        assertNull(DownloadPresentation.chapterFraction(row.copy(chaptersTotal=null)))
        assertNull(row.totalBytes)
    }

    @Test fun coverUsesOnlySourceAllowlist() {
        val url = "https://api.bookmate.yandex.net/assets/abc/cover.jpg"
        assertEquals(url,DownloadPresentation.cover("yandex",url))
        assertEquals(url,DownloadPresentation.sourceCover(JSONObject().put("audiobook",
            JSONObject().put("cover",JSONObject().put("large",url)))))
        assertNull(DownloadPresentation.cover("other",url))
        assertNull(DownloadPresentation.cover("yandex","https://example.org/cover.jpg"))
        assertNull(DownloadPresentation.cover("yandex",url+"?token=secret"))
    }
}
