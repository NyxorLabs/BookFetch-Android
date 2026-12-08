package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class FoundationTest {
    @Test fun unknownThemeFallsBackToSystem() {
        assertEquals(AppTheme.SYSTEM, AppTheme.fromStored(null))
        assertEquals(AppTheme.SYSTEM, AppTheme.fromStored("invalid"))
        assertEquals(AppTheme.DARK, AppTheme.fromStored("DARK"))
        assertEquals(AppTheme.LIGHT, AppTheme.fromStored("LIGHT"))
    }
    @Test fun defaultSettingsDoNotRequireExternalStorage() {
        assertNull(AppSettings().folderUri)
        assertEquals(AppTheme.SYSTEM, AppSettings().theme)
    }
    private fun provider(key: String) = object : BookProvider {
        override val id = key
        override suspend fun search(query: String, cursor: String?) = SearchPage(emptyList())
        override suspend fun acquisitions(bookId: String) = emptyList<Acquisition>()
    }
    @Test fun registryResolvesOnlyRegisteredProviders() {
        val p = provider("opds")
        val registry = ProviderRegistry(listOf(p))
        assertSame(p, registry.get("opds"))
        assertNull(registry.get("missing"))
        assertEquals(1, registry.all().size)
    }
    @Test fun coverValidationUsesOnlyOwningProvider() {
        val a = object : BookProvider by provider("a") {
            override fun publicCoverUrl(raw: String) = raw.takeIf { it == "https://a.example/cover.jpg" }
        }
        val b = object : BookProvider by provider("b") {
            override fun publicCoverUrl(raw: String) = raw.takeIf { it == "https://b.example/cover.jpg" }
        }
        val registry = ProviderRegistry(listOf(a, b, provider("no-cover")))
        val urlA = "https://a.example/cover.jpg"
        val urlB = "https://b.example/cover.jpg"
        assertEquals(urlA, registry.coverUrl("a", urlA))
        assertEquals(urlB, registry.coverUrl("b", urlB))
        assertNull(registry.coverUrl("a", urlB))
        assertNull(registry.coverUrl("b", urlA))
        assertNull(registry.coverUrl("missing", urlA))
        assertNull(registry.coverUrl("no-cover", urlA))
        assertNull(registry.coverUrl("a", null))
        assertNull(ProviderRegistry().coverUrl("a", urlA))
    }
    @Test(expected = IllegalArgumentException::class)
    fun duplicateProviderIdsAreRejected() {
        ProviderRegistry(listOf(provider("opds"), provider("opds")))
    }
}
