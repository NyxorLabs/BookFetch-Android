package ru.nyxor.bookfetch.provider.litres

import org.junit.Assert.*
import org.junit.Test

class LitresWebsiteDestinationTest {
    @Test fun destinationsAreFixedWebsitePages() {
        assertEquals("https://www.litres.ru/", LitresWebsiteDestination.HOME.url)
        assertEquals("https://www.litres.ru/pages/new_genres/", LitresWebsiteDestination.CATALOG.url)
        assertEquals("https://www.litres.ru/my-books/", LitresWebsiteDestination.LIBRARY.url)
        for (destination in LitresWebsiteDestination.entries) {
            assertTrue(LitresBrowserPolicy.allows(destination.url))
            assertEquals(destination, LitresWebsiteDestination.fromExtra(destination.name))
        }
    }

    @Test fun invalidExtrasCannotSelectArbitraryUrls() {
        for (extra in listOf(null, "", "https://evil.invalid/", "https://api.litres.ru/", "library")) {
            assertEquals(LitresWebsiteDestination.HOME, LitresWebsiteDestination.fromExtra(extra))
        }
    }
}
