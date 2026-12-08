package ru.nyxor.bookfetch

import java.net.InetAddress
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AudioExportTest {
    @Test fun explicitChaptersAreOrderedWithoutChangingLinks() {
        val book = JSONObject("""{"can_be_listened":true,"export":{"allowed":true,"chapters":[{"number":2,"title":"B","url":"https://cdn.example.org/b.m4a?q=1"},{"number":1,"title":"A","url":"https://cdn.example.org/a.mp3"}]}}""")
        val chapters = AudioExport.chapters(AudioExport.book(book,"id"))
        assertEquals(listOf(1,2),chapters.map { it.number })
        assertEquals("https://cdn.example.org/b.m4a?q=1",chapters.last().url.toString())
    }

    @Test fun sourceOfflineConventionPreservesQueryAndPrefersMaxQuality() {
        val book = JSONObject("""{"can_be_listened":true}""")
        val playlist = JSONObject("""{"tracks":[{"number":1,"offline":{"max_bit_rate":{"url":"https://cdn.example.org/a.m3u8?x=1&sig=a%2Bb"},"min_bit_rate":{"url":"https://cdn.example.org/low.m4a"}}}]}""")
        assertEquals("https://cdn.example.org/a.m4a?x=1&sig=a%2Bb", AudioExport.chapters(book,playlist).single().url.toString())
        val allowed = JSONObject("""{"tracks":[{"number":1,"download":{"allowed":true,"url":"https://cdn.example.org/a.mp3"}}]}""")
        assertEquals("mp3",AudioExport.chapters(book,allowed).single().extension)
    }

    @Test fun doesNotConvertOrdinaryStreamingOrDeniedOfflineLinks() {
        val book = JSONObject("""{"can_be_listened":true}""")
        for (tracks in listOf(
            """{"tracks":[{"number":1,"download":{"allowed":true,"url":"https://cdn.example.org/a.m3u8"}}]}""",
            """{"tracks":[{"number":1,"offline":{"allowed":false,"max_bit_rate":{"url":"https://cdn.example.org/a.m3u8"}}}]}""",
            """{"tracks":[{"number":1,"offline":{"max_bit_rate":{"drm":true,"url":"https://cdn.example.org/a.m3u8"}}}]}""",
            """{"tracks":[{"number":1,"download":{"allowed":false},"offline":{"max_bit_rate":{"url":"https://cdn.example.org/a.m3u8"}}}]}"""
        )) assertThrows(EpubFailure::class.java) { AudioExport.chapters(book,JSONObject(tracks)) }
    }

    @Test fun audioByteBoundsAreOnlyLongRepresentation() {
        assertEquals(Long.MAX_VALUE, AudioExport.MAX_CHAPTER_BYTES)
        assertEquals(Long.MAX_VALUE, AudioExport.MAX_SOURCE_BYTES)
    }

    @Test fun rejectsDenialAndUnsafeOrigins() {
        assertThrows(EpubFailure::class.java) { AudioExport.book(JSONObject("""{"can_be_listened":false}"""),"id") }
        for (url in listOf("http://example.org/a.mp3","https://127.0.0.1/a.mp3","https://example.org/a.m3u8","https://user@example.org/a.mp3")) {
            val book = JSONObject().put("export",JSONObject().put("allowed",true).put("chapters",
                org.json.JSONArray().put(JSONObject().put("number",1).put("url",url))))
            assertThrows(EpubFailure::class.java) { AudioExport.chapters(book) }
        }
        for (ip in listOf("127.0.0.1","10.0.0.1","192.168.1.1","169.254.169.254","100.64.0.1","::1"))
            assertFalse(AudioExport.publicAddress(InetAddress.getByName(ip)))
        assertTrue(AudioExport.publicAddress(InetAddress.getByName("8.8.8.8")))
    }
}
