package ru.nyxor.bookfetch

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.YandexCatalogProvider
import ru.nyxor.bookfetch.provider.*
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.Protocol

class YandexCatalogTest {
    @Test fun unifiedAdapterUsesOnlyDeclaredUnfilteredRequest() = runBlocking {
        val bodies=mutableListOf<JSONObject>()
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val buffer=okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            bodies.add(JSONObject(buffer.readUtf8()))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture").body("""{"data":{"search":{"page":[
                    {"__typename":"TextBook","book":{"uuid":"abc","name":"Book"}},
                    {"__typename":"AudioBook","book":{"uuid":"def","name":"Audio"}}],"cursor":"next"}}}"""
                    .toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider=YandexCatalogProvider(client)
        val requested=SearchRequest("fixture",category=SearchType.AUDIO)
        val planned=provider.searchCapabilities.requestForUnifiedSearch(requested)
        assertEquals(SearchType.ALL,planned?.category)
        assertFalse(provider.searchCapabilities.supports(requested))
        assertTrue(provider.searchCapabilities.supportsUnifiedSearch(requested))
        assertNull(provider.searchCapabilities.requestForUnifiedSearch(requested.copy(filters=setOf(SearchFilter.HIGH_RATED))))
        val response=provider.search(requireNotNull(planned))
        assertEquals(listOf(BookKind.TEXT,BookKind.AUDIO),response.items.map { it.kind })
        assertEquals("next",response.nextCursor)
        assertNull(response.totalCount)
        assertNull(response.categoryCounts)
        val query=bodies.single().getJSONObject("variables").getJSONObject("query")
        assertEquals(0,query.getJSONArray("types").length())
        assertEquals("fixture",query.getString("query"))
        Unit
    }

    @Test fun normalizesAndDeduplicates() {
        val book = """{"__typename":"TextBook","book":{"uuid":"abc","name":"Example","authors":[{"name":"Author"}]}}"""
        val result = YandexCatalogProvider.normalize(JSONObject("""{"data":{"search":{"page":[$book,$book],"cursor":"next"}}}"""))
        assertEquals(1, result.books.size)
        assertEquals("TextBook:abc", result.books.single().id)
        assertEquals("https://books.yandex.ru/books/abc", result.books.single().sourceUrl)
        assertEquals("next", result.nextCursor)
    }
    @Test fun normalizesSeriesPartsWithoutConfusingSerialsWithBooks() {
        val book=YandexCatalogProvider.normalizeSeriesItem(JSONObject("""{"resource_type":"book","position_label":"2.1","resource":{"uuid":"abc","title":"Part"}}"""),1)
        assertEquals("TextBook:abc",book?.id)
        assertEquals("2.1",book?.position)
        assertEquals("AudioBook:aud",YandexCatalogProvider.normalizeSeriesItem(JSONObject("""{"audiobook":{"uuid":"aud","title":"Audio"}}"""),2)?.id)
        assertEquals("TextSerial:s",YandexCatalogProvider.normalizeSeriesItem(JSONObject("""{"book":{"uuid":"s","source_type":"serial","title":"Serial"}}"""),3)?.id)
        assertNull(YandexCatalogProvider.normalizeSeriesItem(JSONObject("""{"book":{"uuid":"../bad"}}"""),1))
        assertNull(YandexCatalogProvider.normalizeSeriesItem(JSONObject("""{"resource_type":"unknown","resource":{"uuid":"x"}}"""),1))
    }

    @Test fun seriesPaginationCannotSendTokenToAnotherOriginOrEndpoint() {
        val first=okhttp3.HttpUrl.Builder().scheme("https").host("api.bookmate.yandex.net")
            .addPathSegments("api/v5/series/abc/parts").build()
        assertTrue(YandexCatalogProvider.validSeriesPage(first,first.newBuilder().addQueryParameter("page","2").build()))
        assertFalse(YandexCatalogProvider.validSeriesPage(first,first.newBuilder().host("evil.example").build()))
        assertFalse(YandexCatalogProvider.validSeriesPage(first,first.newBuilder().addPathSegment("other").build()))
        assertFalse(YandexCatalogProvider.validSeriesPage(first,first.newBuilder().username("x").build()))
    }

    @Test fun serialEpisodePagePreservesPositionsAndTriStateAccess() {
        val root=JSONObject("""{"episodes":[
            {"uuid":"b","parent_uuid":"parent","source_type":"serial_episode","position":2,"title":"Second","can_be_read":false},
            {"uuid":"a","parent_uuid":"parent","source_type":"serial_episode","position":1,"title":"First","can_be_read":true},
            {"uuid":"c","parent_uuid":"parent","source_type":"serial_episode","position":3,"can_be_read":"true"}
        ]}""")
        val rows=YandexCatalogProvider.normalizeSerialPage(root,"parent",3)
        assertEquals(listOf(2,1,3),rows.map { it.position })
        assertEquals(listOf(false,true,null),rows.map { it.readable })
        assertEquals("",rows.last().title)
        val bad=root.getJSONArray("episodes").getJSONObject(2)
        bad.put("position",2)
        assertThrows(ru.nyxor.bookfetch.provider.CatalogFailure::class.java) {
            YandexCatalogProvider.normalizeSerialPage(root,"parent",3)
        }
        bad.put("position",3).put("parent_uuid","other")
        assertThrows(ru.nyxor.bookfetch.provider.CatalogFailure::class.java) {
            YandexCatalogProvider.normalizeSerialPage(root,"parent",3)
        }
        bad.put("parent_uuid","parent").put("position","3")
        assertThrows(ru.nyxor.bookfetch.provider.CatalogFailure::class.java) {
            YandexCatalogProvider.normalizeSerialPage(root,"parent",3)
        }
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
