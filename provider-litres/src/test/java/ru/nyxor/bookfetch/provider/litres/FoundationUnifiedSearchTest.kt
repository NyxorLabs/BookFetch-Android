package ru.nyxor.bookfetch.provider.litres

import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class FoundationUnifiedSearchTest {
    private fun payload(next: String = "null", facets: String = "[]") = JSONObject("""{
      "data":[
        {"type":"text_book","instance":{"id":7,"title":"Book","art_type":0}},
        {"type":"text_book","instance":{"id":8,"title":"Comic","art_type":4}},
        {"type":"audiobook","instance":{"id":9,"title":"Audio","art_type":1}},
        {"type":"person","instance":{"id":7,"full_name":"Person","arts_count":15}},
        {"type":"series","instance":{"id":7,"name":"Series","arts_count":6}}
      ],
      "extra":{"pagination":{"next_offset":$next},
      "counters":{"all":100,"text_book":30,"audiobook":55,"person":1,"series":14},
      "facets":$facets}
    }""")

    @Test fun allUsesFourExplicitTypesAndKeepsDistinctEntityIds() {
        val request = SearchRequest("fixture")
        assertEquals(listOf("text_book","audiobook","person","series"),
            FoundationSearchProtocol.parameters(request).filter { it.first == "types" }.map { it.second })
        val result = FoundationSearchProtocol.normalizeUnified(payload("5"),0,request)
        assertEquals(listOf("7","8","9","person:7","series:7"),result.items.map { it.id })
        assertEquals(listOf(BookKind.TEXT,BookKind.COMIC,BookKind.AUDIO,BookKind.PERSON,BookKind.SERIES),
            result.items.map { it.kind })
        assertEquals(6,result.items.last().itemCount)
        assertEquals(SeriesReference("7","Series"),result.items.last().seriesIdentity)
        assertNull(result.items[3].seriesIdentity)
        assertNull(result.items.first().seriesIdentity)
        assertEquals(100,result.totalCount)
        assertEquals(30,result.categoryCounts?.get(SearchType.TEXT_AND_COMICS))
        assertEquals(1,result.categoryCounts?.get(SearchType.PERSON))
        assertFalse(result.categoryCounts!!.containsKey(SearchType.TEXT))
        assertFalse(result.categoryCounts!!.containsKey(SearchType.COMIC))
        assertEquals("5",result.nextCursor)
        assertEquals(5,result.pageSize)
    }

    @Test fun seriesCardUsesOnlyProvidedPublicCoverAndAuthors() {
        val data=payload()
        val series=data.getJSONArray("data").getJSONObject(4).getJSONObject("instance")
        series.put("top_arts",org.json.JSONArray("""[{"cover_url":"https://evil.example/x.jpg"},
            {"cover_url":"/pub/c/cover/42.jpg"}]"""))
        series.put("authors",org.json.JSONArray("""[{"full_name":"Fixture Author"}]"""))
        val book=FoundationSearchProtocol.normalizeUnified(data,0,SearchRequest("fixture")).items.last()
        assertEquals("https://cdn.litres.ru/pub/c/cover/42.jpg",book.coverUrl)
        assertEquals(listOf("Fixture Author"),book.authors)
    }

    @Test fun worksSearchMatchesNativeCreditNotDisplayName()=runBlocking {
        val data=JSONObject("""{"data":[
            {"type":"audiobook","instance":{"id":12,"title":"Match","art_type":1,
                "persons":[{"id":7,"role":"reader","full_name":"Same"}]}},
            {"type":"audiobook","instance":{"id":13,"title":"Other","art_type":1,
                "persons":[{"id":8,"role":"reader","full_name":"Same"}]}}
            ],"extra":{"pagination":{"next_offset":10}}}""")
        val client=LitresFoundationAuth("1") { request ->
            val builder=Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture")
            val body=when(request.url.encodedPath) {
                "/" -> { builder.header("Set-Cookie","supersid=fixture-super; Path=/; Secure"); "<html></html>" }
                "/foundation/api/auth/socials" -> { builder.header("Request-Session-Id","guest"); "{}" }
                "/foundation/api/search" -> {
                    assertEquals("audiobook",request.url.queryParameter("types"))
                    JSONObject().put("status",200).put("error",JSONObject.NULL).put("payload",data).toString()
                }
                else -> error("Unexpected endpoint")
            }
            builder.body(body.toResponseBody()).build()
        }
        val catalog=FoundationSearchCatalog(client)
        val person=BookReference("litres","person:7","Same",kind=BookKind.PERSON,
            personRoles=setOf(PersonRole.NARRATOR))
        val result=catalog.personWorks(person,PersonWorksMode.NARRATOR_SEARCH,null)
        assertEquals(listOf("12"),result.books.map { it.id })
        assertEquals("10",result.nextCursor)
        assertTrue(result.limited)
        Unit
    }

    @Test fun personRoleProjectionDoesNotGuessUnknownRoles() {
        val data=payload()
        val person=data.getJSONArray("data").getJSONObject(3).getJSONObject("instance")
        for((raw,expected) in listOf("author" to setOf(PersonRole.AUTHOR),
            "reader" to setOf(PersonRole.NARRATOR),"unknown" to emptySet<PersonRole>())) {
            person.put("role",raw)
            val result=FoundationSearchProtocol.normalizeUnified(data,0,SearchRequest("fixture"))
            val item=result.items[3]
            assertEquals("person:7",item.id)
            assertEquals(expected,item.personRoles)
            assertEquals(PersonRole.AUTHOR in expected,SearchType.AUTHOR.matches(item))
            assertEquals(PersonRole.NARRATOR in expected,SearchType.NARRATOR.matches(item))
            assertTrue(SearchType.PERSON.matches(item))
            assertFalse(result.categoryCounts!!.containsKey(SearchType.AUTHOR))
            assertFalse(result.categoryCounts!!.containsKey(SearchType.NARRATOR))
        }
    }

    @Test fun categoryRequestsNeverInventUnsupportedTypesOrCounts() {
        val expected = mapOf(SearchType.TEXT_AND_COMICS to "text_book",SearchType.AUDIO to "audiobook",
            SearchType.PERSON to "person",SearchType.SERIES to "series")
        expected.forEach { (category,wire) ->
            assertEquals(listOf("types" to wire),
                FoundationSearchProtocol.parameters(SearchRequest("fixture",category)))
        }
        for (category in listOf(SearchType.TEXT,SearchType.TEXT_ALL,SearchType.COMIC,
            SearchType.AUTHOR,SearchType.SERIAL)) {
            assertThrows(CatalogFailure::class.java) {
                FoundationSearchProtocol.parameters(SearchRequest("fixture",category))
            }
        }
        val filtered = JSONObject("""{"data":[{"type":"text_book","instance":
            {"id":8,"title":"Comic","art_type":4}}],"extra":{"pagination":{"next_offset":null},
            "counters":{"all":30,"text_book":30,"audiobook":55,"person":1,"series":14}}}""")
        val result = FoundationSearchProtocol.normalizeUnified(filtered,0,
            SearchRequest("fixture",SearchType.TEXT_AND_COMICS))
        assertEquals(BookKind.COMIC,result.items.single().kind)
        assertEquals(30,result.totalCount)
        assertFalse(result.categoryCounts!!.containsKey(SearchType.ALL))
        assertThrows(IllegalArgumentException::class.java) {
            FoundationSearchProtocol.normalizeUnified(payload(),0,SearchRequest("fixture",SearchType.AUDIO))
        }
    }

    @Test fun separateBooksAndComicsUseVerifiedCombinedTextTransport() {
        val caps=FoundationSearchProtocol.capabilities
        for(category in listOf(SearchType.TEXT,SearchType.COMIC)) {
            val request=SearchRequest("fixture",category, setOf(SearchFilter.LANGUAGE_RU))
            assertFalse(caps.supports(request))
            assertTrue(caps.supportsUnifiedSearch(request))
            val mapped=requireNotNull(caps.requestForUnifiedSearch(request))
            assertEquals(SearchType.TEXT_AND_COMICS,mapped.category)
            assertEquals(request.filters,mapped.filters)
            assertEquals(listOf("types" to "text_book","languages" to "ru"),
                FoundationSearchProtocol.parameters(mapped))
        }
        for(role in listOf(SearchType.AUTHOR,SearchType.NARRATOR)) {
            val request=SearchRequest("fixture",role)
            assertFalse(caps.supports(request))
            assertEquals(SearchType.PERSON,caps.requestForUnifiedSearch(request)?.category)
        }
        assertFalse(caps.supportsUnifiedSearch(SearchRequest("fixture",SearchType.COMIC,
            setOf(SearchFilter.PURCHASED))))
    }

    @Test fun filtersUseOnlyConfirmedValuesAndServerFacetState() {
        val request = SearchRequest("fixture",filters=setOf(SearchFilter.FORMAT_AUDIO,
            SearchFilter.LANGUAGE_RU,SearchFilter.HIGH_RATED))
        val options = FoundationSearchProtocol.parameters(request)
        assertTrue(options.containsAll(listOf("art_types" to "audiobook","languages" to "ru",
            "only_high_rated" to "true")))
        val facetJson = """[
          {"name":"art_types","data":[{"value":"audiobook","is_selected":true,"documents_count":52},
          {"value":"text_book","is_selected":false,"documents_count":0}]},
          {"name":"languages","data":[{"value":"ru","is_selected":true,"documents_count":52}]},
          {"name":"only_high_rated","data":[{"value":"true","is_selected":true,"documents_count":52}]},
          {"name":"only_litres_subscription_arts","data":[{"value":"true","is_selected":true}]}
        ]"""
        val response = FoundationSearchProtocol.normalizeUnified(payload(facets=facetJson),0,request)
        assertEquals(SearchFacet(true,52),response.filterFacets?.get(SearchFilter.FORMAT_AUDIO))
        assertEquals(SearchFacet(false,0),response.filterFacets?.get(SearchFilter.FORMAT_TEXT))
        assertFalse(response.availableFilters!!.contains(SearchFilter.SUBSCRIPTION))
        assertThrows(IllegalArgumentException::class.java) {
            FoundationSearchProtocol.normalizeUnified(payload(),0,request)
        }
        for (filters in listOf(setOf(SearchFilter.SUBSCRIPTION),
            setOf(SearchFilter.LANGUAGE_RU,SearchFilter.LANGUAGE_EN),
            setOf(SearchFilter.FORMAT_TEXT,SearchFilter.FORMAT_AUDIO))) {
            assertThrows(CatalogFailure::class.java) {
                FoundationSearchProtocol.parameters(SearchRequest("fixture",filters=filters))
            }
        }
        assertTrue(FoundationSearchProtocol.parameters(SearchRequest("fixture",
            filters=setOf(SearchFilter.EXCLUSIVE,SearchFilter.LANGUAGE_EN)))
            .containsAll(listOf("only_litres_exclusives" to "true","languages" to "en")))
    }

    @Test fun actualRequestKeepsGuestSessionAndFiltersAcrossPages() = runBlocking {
        val requests = mutableListOf<Request>()
        val client = LitresFoundationAuth("1") { request ->
            requests.add(request)
            val path = request.url.encodedPath
            val builder = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .message("fixture").code(200)
            val body = when {
                path == "/" -> {
                    builder.header("Set-Cookie","supersid=fixture-super; Path=/; Secure")
                    "<html></html>"
                }
                path.endsWith("/auth/socials") -> {
                    builder.header("Request-Session-Id","guest")
                    "{}"
                }
                path.endsWith("/search") -> {
                    builder.header("Request-Session-Id","rotated")
                    val next = if (request.url.queryParameter("offset") == null) "10" else "null"
                    """{"status":200,"error":null,"payload":{"data":[],"extra":{
                      "pagination":{"next_offset":$next},"facets":[
                      {"name":"languages","data":[{"value":"en","is_selected":true,"documents_count":3}]}
                    ]}}}"""
                }
                else -> error("Unexpected endpoint")
            }
            builder.body(body.toResponseBody()).build()
        }
        val catalog = FoundationSearchCatalog(client)
        val request = SearchRequest(" fixture ",filters=setOf(SearchFilter.LANGUAGE_EN))
        val first = catalog.search(request)
        val second = catalog.search(request.copy(cursor=first.nextCursor))
        assertNull(second.nextCursor)
        assertEquals(4,requests.size)
        val firstHttp = requests[2]
        val nextHttp = requests[3]
        assertEquals("2",firstHttp.header("accept-version"))
        assertEquals("guest",firstHttp.header("Session-Id"))
        assertEquals("rotated",nextHttp.header("Session-Id"))
        assertEquals("fixture",firstHttp.url.queryParameter("q"))
        assertEquals(listOf("text_book","audiobook","person","series"),firstHttp.url.queryParameterValues("types"))
        assertEquals(firstHttp.url.queryParameterValues("types"),nextHttp.url.queryParameterValues("types"))
        assertEquals("en",firstHttp.url.queryParameter("languages"))
        assertEquals("en",nextHttp.url.queryParameter("languages"))
        assertEquals("10",nextHttp.url.queryParameter("offset"))
        assertTrue(catalog.searchCapabilities.supports(request))
        assertFalse(catalog.offersDownload(BookReference("litres","series:7","Series",kind=BookKind.SERIES)))
        assertFalse(catalog.offersDownload(BookReference("litres","person:7","Person",kind=BookKind.PERSON)))
        Unit
    }

    @Test fun badCursorAndUnsupportedOptionsAreRejectedBeforeNetwork() {
        val catalog = FoundationSearchCatalog(LitresFoundationAuth("1") { error("Unexpected network") })
        for (request in listOf(SearchRequest("fixture",cursor="-1"),
            SearchRequest("fixture",category=SearchType.COMIC),SearchRequest("fixture",sort=SearchSort.NEWEST),
            SearchRequest("fixture",pageSize=20),SearchRequest("fixture",filters=setOf(SearchFilter.PURCHASED)))) {
            assertThrows(CatalogFailure::class.java) { runBlocking { catalog.search(request) } }
        }
    }
}
