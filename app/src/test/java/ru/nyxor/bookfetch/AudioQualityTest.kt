package ru.nyxor.bookfetch

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AudioQualityTest {
    private val book = JSONObject("""{"can_be_listened":true}""")
    private fun playlist(offline: String) = JSONObject("""{"tracks":[{"number":1,"offline":$offline}]}""")

    @Test fun prefersRequestedTierAndRetainsActualVariant() {
        val listing = playlist("""{"max_bit_rate":{"url":"https://example.org/high.m4a"},"min_bit_rate":{"url":"https://example.org/low.m4a"}}""")
        assertEquals("max_bit_rate",AudioExport.chapters(book,listing).single().variant)
        assertEquals("min_bit_rate",AudioExport.chapters(book,listing,AudioQuality.MIN).single().variant)
        assertEquals("https://example.org/low.m4a",AudioExport.chapters(book,listing,AudioQuality.MIN).single().url.toString())
    }

    @Test fun fallbackAndDirectFileDoNotInventQuality() {
        val onlyHigh = playlist("""{"max_bit_rate":{"url":"https://example.org/high.m4a"}}""")
        assertEquals("max_bit_rate",AudioExport.chapters(book,onlyHigh,AudioQuality.MIN).single().variant)
        val onlyLow = playlist("""{"min_bit_rate":{"url":"https://example.org/low.m4a"}}""")
        assertEquals("min_bit_rate",AudioExport.chapters(book,onlyLow,AudioQuality.MAX).single().variant)
        val direct = JSONObject("""{"tracks":[{"number":1,"download":{"allowed":true,"url":"https://example.org/direct.mp3"}}]}""")
        assertEquals("direct",AudioExport.chapters(book,direct,AudioQuality.MIN).single().variant)
        assertEquals(AudioQuality.MAX,AudioQuality.fromStored(null))
        assertEquals(AudioQuality.MIN,AudioQuality.fromStored("min"))
    }

    @Test fun explicitDenialDoesNotFallback() {
        val listing = playlist("""{"min_bit_rate":{"allowed":false,"url":"https://example.org/low.m4a"},"max_bit_rate":{"url":"https://example.org/high.m4a"}}""")
        assertThrows(EpubFailure::class.java) { AudioExport.chapters(book,listing,AudioQuality.MIN) }
    }
}
