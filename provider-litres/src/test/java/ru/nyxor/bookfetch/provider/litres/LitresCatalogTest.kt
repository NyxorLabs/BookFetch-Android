package ru.nyxor.bookfetch.provider.litres

import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.ProviderRegistry

class LitresCatalogTest {
    @Test fun inactiveCatalogIsVisibleButNotSearchableOrDownloadable() {
        val catalog = LitresCatalog()
        val registry = ProviderRegistry(listOf(catalog))
        assertEquals(listOf("litres"), registry.all().map { it.id })
        assertTrue(registry.searchable().isEmpty())
        assertEquals("Литрес", catalog.displayName("ru"))
        assertEquals("LitRes", catalog.displayName("en"))
        assertFalse(catalog.offersDownload(BookReference("litres", "1", "Fixture", kind = BookKind.TEXT)))
        assertNull(catalog.publicCoverUrl("https://example.invalid/cover"))
    }
}
