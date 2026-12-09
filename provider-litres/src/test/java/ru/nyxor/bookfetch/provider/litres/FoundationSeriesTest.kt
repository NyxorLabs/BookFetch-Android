package ru.nyxor.bookfetch.provider.litres

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookKind

class FoundationSeriesTest {
    private val detail=JSONObject("""{"id":813185,"arts_count":4}""")
    private val payload=JSONObject("""{"data":[
        {"id":22,"title":"Audio 2","art_type":1,"series":[{"id":813185,"name":"Fixture","art_order":2}]},
        {"id":12,"title":"Text 2","art_type":0,"series":[{"id":813185,"name":"Fixture","art_order":2}]},
        {"id":21,"title":"Audio 1","art_type":1,"series":[{"id":813185,"name":"Fixture","art_order":1}]},
        {"id":11,"title":"Text 1","art_type":0,"series":[{"id":813185,"name":"Fixture","art_order":1}]}
    ]}""")

    @Test fun sortsMixedEditionsByKindAndOrder() {
        val result=FoundationSeriesProtocol.normalize(detail,payload,"813185")
        assertFalse(result.limited)
        assertEquals(listOf("11","12","21","22"),result.books.map { it.id })
        assertEquals(listOf("1","2","1","2"),result.books.map { it.position })
        assertEquals(listOf(BookKind.TEXT,BookKind.TEXT,BookKind.AUDIO,BookKind.AUDIO),result.books.map { it.kind })
    }

    @Test fun marksIncompleteAndExcludesForeignSeries() {
        val changed=JSONObject(payload.toString())
        changed.getJSONArray("data").getJSONObject(0).getJSONArray("series").getJSONObject(0).put("id",99)
        val result=FoundationSeriesProtocol.normalize(detail,changed,"813185")
        assertTrue(result.limited)
        assertEquals(3,result.books.size)
        assertFalse(result.books.any { it.id=="22" })
        assertThrows(IllegalArgumentException::class.java) {
            FoundationSeriesProtocol.normalize(detail,payload,"99")
        }
    }

    @Test fun invalidMembershipDoesNotCreateCatalogLink() {
        assertTrue(FoundationSeriesProtocol.memberships(JSONObject("""{"series":[{"id":"bad","name":"Fixture"},{"id":1,"name":""}]}""")).isEmpty())
    }
}
