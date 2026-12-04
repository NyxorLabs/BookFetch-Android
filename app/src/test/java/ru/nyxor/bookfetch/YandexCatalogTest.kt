package ru.nyxor.bookfetch

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.YandexCatalogProvider

class YandexCatalogTest {
    @Test fun normalizesAndDeduplicates() {
        val book = """{"__typename":"TextBook","book":{"uuid":"abc","name":"Example","authors":[{"name":"Author"}]}}"""
        val result = YandexCatalogProvider.normalize(JSONObject("""{"data":{"search":{"page":[$book,$book],"cursor":"next"}}}"""))
        assertEquals(1, result.books.size)
        assertEquals("TextBook:abc", result.books.single().id)
        assertEquals("https://books.yandex.ru/books/abc", result.books.single().sourceUrl)
        assertEquals("next", result.nextCursor)
    }
    @Test fun validatesCoverUrls() {
        assertNotNull(YandexCatalogProvider.publicCover("https://api.bookmate.ru/assets/a/b.jpg"))
        listOf("https://evil.example/assets/a/b.jpg","http://api.bookmate.ru/assets/a/b.jpg",
            "https://api.bookmate.ru/assets/a/b.jpg?token=x","https://api.bookmate.ru:123/assets/a/b.jpg").forEach {
            assertNull(YandexCatalogProvider.publicCover(it))
        }
    }
    @Test fun rejectsGraphqlErrors() {
        assertTrue(runCatching { YandexCatalogProvider.normalize(JSONObject("""{"errors":[{"message":"denied"}]}""")) }.isFailure)
    }
}
