package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.EbookFormat
import ru.nyxor.bookfetch.provider.EbookFormatOptions

class EbookFormatTest {
    @Test fun onlyOfferedFormatsAreSelectable() {
        val options = EbookFormatOptions(listOf(EbookFormat.FB2_ZIP,EbookFormat.EPUB,EbookFormat.FB2_ZIP))
        assertEquals(listOf(EbookFormat.EPUB,EbookFormat.FB2_ZIP),options.formats)
        assertEquals(EbookFormat.EPUB,options.preferred)
        assertTrue(options.requiresChoice)
        assertNull(options.select("fb2"))
        assertEquals(EbookFormat.FB2_ZIP,options.select("fb2.zip"))
    }

    @Test fun singleAndEmptyOffersRequireNoDialog() {
        val single = EbookFormatOptions(listOf(EbookFormat.FB2))
        assertEquals(EbookFormat.FB2,single.preferred)
        assertFalse(single.requiresChoice)
        val empty = EbookFormatOptions(emptyList())
        assertNull(empty.preferred)
        assertFalse(empty.requiresChoice)
        assertNull(EbookFormat.fromId("zip"))
        assertEquals(EbookFormat.FB2_ZIP,EbookFormat.fromId("fb2.zip"))
    }

    @Test fun originalFb2PreferredOverZipWhenEpubUnavailable() {
        assertEquals(EbookFormat.FB2,EbookFormatOptions(listOf(EbookFormat.FB2_ZIP,EbookFormat.FB2)).preferred)
    }
}
