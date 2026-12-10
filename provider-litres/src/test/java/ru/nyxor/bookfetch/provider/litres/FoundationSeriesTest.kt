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

    @Test fun facetsRequireTerminalPageAndMatchingCount() {
        val complete=JSONObject(payload.toString())
            .put("pagination",JSONObject().put("next_page",JSONObject.NULL).put("previous_page",JSONObject.NULL))
            .put("counters",JSONObject().put("all",4))
        assertFalse(FoundationSeriesProtocol.normalizeFacets(detail,complete,"813185").limited)
        complete.getJSONObject("pagination").put("next_page","opaque")
        assertTrue(FoundationSeriesProtocol.normalizeFacets(detail,complete,"813185").limited)
        complete.getJSONObject("pagination").put("next_page",JSONObject.NULL)
        complete.getJSONObject("counters").put("all",8)
        assertTrue(FoundationSeriesProtocol.normalizeFacets(detail,complete,"813185").limited)
    }

    @Test fun continuationRequiresFullPageAndConsistentTotals() {
        val largeDetail=JSONObject().put("id",813185).put("arts_count",26)
        fun page(start: Int,count: Int,next: Boolean): JSONObject {
            val rows=org.json.JSONArray()
            repeat(count) { index ->
                val position=start+index+1
                rows.put(JSONObject().put("id",position).put("title","Book "+position)
                    .put("art_type",0).put("series",org.json.JSONArray().put(JSONObject()
                        .put("id",813185).put("name","Fixture").put("art_order",position))))
            }
            return JSONObject().put("data",rows).put("counters",JSONObject().put("all",26))
                .put("pagination",JSONObject().put("next_page",if(next) "opaque" else JSONObject.NULL))
        }
        val first=FoundationSeriesProtocol.normalizeFacets(largeDetail,page(0,24,true),"813185")
        assertEquals("24",first.nextCursor)
        assertEquals(26,first.totalItems)
        assertTrue(first.limited)
        val last=FoundationSeriesProtocol.normalizeFacets(largeDetail,page(24,2,false),"813185",24)
        assertFalse(last.limited)
        assertNull(last.nextCursor)
        assertEquals(listOf("25","26"),last.books.map { it.id })
        assertNull(FoundationSeriesProtocol.normalizeFacets(largeDetail,page(0,23,true),"813185").nextCursor)
        val wrong=page(0,24,true).put("counters",JSONObject().put("all",27))
        assertNull(FoundationSeriesProtocol.normalizeFacets(largeDetail,wrong,"813185").nextCursor)
    }

    @Test fun guestDirectSeriesUsesObservedPathWithoutSeed() {
        val requests=mutableListOf<okhttp3.Request>()
        val client=LitresFoundationAuth("1") { request ->
            requests.add(request)
            val builder=okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("fixture")
            val body=when(request.url.encodedPath) {
                "/" -> {
                    builder.header("Set-Cookie","supersid=fixture-super; Path=/; Secure")
                    "<html></html>"
                }
                "/foundation/api/auth/socials" -> {
                    builder.header("Request-Session-Id","guest")
                    "{}"
                }
                "/foundation/api/series/813185" -> JSONObject().put("status",200)
                    .put("error",JSONObject.NULL).put("payload",JSONObject().put("data",detail)).toString()
                "/foundation/api/series/813185/arts/facets" -> JSONObject().put("status",200)
                    .put("error",JSONObject.NULL).put("payload",JSONObject(payload.toString())
                        .put("pagination",JSONObject().put("next_page",JSONObject.NULL))
                        .put("counters",JSONObject().put("all",4))).toString()
                else -> error("Unexpected endpoint")
            }
            builder.body(okhttp3.ResponseBody.create(null,body)).build()
        }
        val result=client.seriesById("813185")
        assertFalse(result.limited)
        assertEquals(4,result.books.size)
        assertEquals(4,requests.size)
        assertEquals("2",requests.last().header("accept-version"))
        assertEquals("24",requests.last().url.queryParameter("limit"))
        assertEquals("0",requests.last().url.queryParameter("offset"))
        assertEquals("order_in_series_asc",requests.last().url.queryParameter("o"))
        assertTrue(requests.all { it.method=="GET" })
        client.seriesById("813185",24)
        assertEquals("24",requests.last().url.queryParameter("offset"))
        assertEquals("24",requests.last().url.queryParameter("limit"))
        assertEquals("order_in_series_asc",requests.last().url.queryParameter("o"))
        assertEquals(6,requests.size)
    }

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

    @Test fun missingSearchMembershipCanBeResolvedFromFullBookDetails() {
        val search = JSONObject("""{"data":[{"type":"text_book","instance":{"id":11,"title":"Fixture","art_type":0}}],"extra":{"pagination":{"next_offset":null}}}""")
        val book = FoundationSearchProtocol.normalize(search,0).books.single()
        assertTrue(book.relatedSeries.isEmpty())
        val requests=mutableListOf<okhttp3.Request>()
        val client=LitresFoundationAuth("1") { request ->
            requests.add(request)
            val data=when(request.url.encodedPath) {
                "/foundation/api/users/me" -> JSONObject().put("id",42)
                "/foundation/api/arts/11" -> JSONObject("""{"id":11,"series":[{"id":813185,"name":"Fixture series","art_order":1}]}""")
                else -> error("Unexpected endpoint")
            }
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("fixture").header("Request-Session-Id","rotated")
                .body(okhttp3.ResponseBody.create(null,JSONObject().put("status",200)
                    .put("error",JSONObject.NULL).put("payload",JSONObject().put("data",data)).toString()))
                .build()
        }
        val result=client.seriesMemberships(FoundationSession("1","initial","super",42,emptyList()),book.id)
        assertEquals(listOf(ru.nyxor.bookfetch.provider.SeriesReference("813185","Fixture series",1)),result.memberships)
        assertEquals(listOf("/foundation/api/users/me","/foundation/api/arts/11"),requests.map { it.url.encodedPath })
        assertTrue(requests.all { it.method=="GET" })
    }

    @Test fun invalidMembershipDoesNotCreateCatalogLink() {
        assertTrue(FoundationSeriesProtocol.memberships(JSONObject("""{"series":[{"id":"bad","name":"Fixture"},{"id":1,"name":""}]}""")).isEmpty())
    }
}
