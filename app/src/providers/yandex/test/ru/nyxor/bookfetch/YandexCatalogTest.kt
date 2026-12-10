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
    @Test fun libraryDiagnosticsAreBoundedAndNeverRevealServerText() {
        val raw="""{"errors":[{"message":"Cannot query field private_fixture on type User."}]}"""
        assertEquals("library_graphql_schema",YandexCatalogProvider.libraryGraphqlError(JSONObject(raw)))
        val forbidden=JSONObject("""{"errors":[{"message":"private fixture token","extensions":{"code":"FORBIDDEN"}}]}""")
        assertEquals("library_graphql_denied",YandexCatalogProvider.libraryGraphqlError(forbidden))
        val unknown=JSONObject("""{"errors":[{"message":"secret","extensions":{"code":"private fixture"}}]}""")
        assertEquals("library_graphql_error",YandexCatalogProvider.libraryGraphqlError(unknown))
        val whitelist=JSONObject("""{"errors":[{"message":"Whitelist: query not found"}]}""")
        assertEquals("library_graphql_unsupported",YandexCatalogProvider.libraryGraphqlError(whitelist))
        assertEquals("library_graphql_denied",assertThrows(CatalogFailure::class.java) {
            YandexCatalogProvider.normalizeLibrary(forbidden,"fixture",AccountLibraryView.OPENED,null)
        }.code)
    }

    @Test fun libraryHttpRefusalHasExactStatusWithoutRetry()=runBlocking {
        var requests=0
        val client=OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            requests++
            val req=chain.request()
            val profile=req.url.encodedPath=="/api/v5/profile"
            val body=if(profile) """{"user":{"login":"fixture"}}""" else """{"message":"private fixture"}"""
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                .code(if(profile) 200 else 403).message("Fixture")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider=YandexCatalogProvider(client,libraryEnabled=true) { "fixture-token" }
        try {
            provider.accountLibraryPage(AccountLibraryView.SERIES)
            fail("Expected refusal")
        } catch(e: CatalogFailure) { assertEquals("library_http_403",e.code) }
        assertEquals(2,requests)
    }

    @Test fun libraryOnlyExposesVerifiedRestViewsAndMakesNoUnsupportedRequests()=runBlocking {
        val requests=mutableListOf<okhttp3.Request>()
        val client=OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val req=chain.request()
            requests.add(req)
            assertEquals("fixture-token",req.header("auth-token"))
            assertNull(req.header("Cookie"))
            assertEquals("api.bookmate.yandex.net",req.url.host)
            val body=when(req.url.encodedPath) {
                "/api/v5/profile" -> """{"user":{"login":"fixture"}}"""
                "/api/v5/users/fixture/series/following" -> {
                    assertEquals("1",req.url.queryParameter("page"))
                    assertEquals("20",req.url.queryParameter("per_page"))
                    """{"series":[{"uuid":"s","title":"Fixture","following":true,"parts_count":3}]}"""
                }
                else -> error("Unexpected path")
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        assertTrue(YandexCatalogProvider(client).accountLibraryViews.isEmpty())
        val provider=YandexCatalogProvider(client,libraryEnabled=true) { "fixture-token" }
        val supported=setOf(AccountLibraryView.TEXT,AccountLibraryView.ADDED_TEXT,AccountLibraryView.FINISHED_TEXT,
            AccountLibraryView.AUDIO,AccountLibraryView.COMIC,AccountLibraryView.SERIES)
        assertEquals(supported,provider.accountLibraryViews)
        for(view in AccountLibraryView.entries.filter { it !in supported }) {
            try {
                provider.accountLibraryPage(view)
                fail("Unsupported view must fail")
            } catch(e: CatalogFailure) { assertEquals("unavailable",e.code) }
        }
        try {
            provider.accountLibraryPage(AccountLibraryView.SERIES,"opaque")
            fail("Unverified continuation must fail")
        } catch(e: CatalogFailure) { assertEquals("unavailable",e.code) }
        assertTrue(requests.isEmpty())
        val page=provider.accountLibraryPage(AccountLibraryView.SERIES)
        assertEquals("Series:s",page.books.single().id)
        assertTrue(page.limited)
        assertNull(page.nextCursor)
        assertEquals(2,requests.size)
    }

    @Test fun syncLibraryReadsOnlyObservedResourcesAndCompletesAudioTraversal()=runBlocking {
        val requested=mutableListOf<String>()
        val client=OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val req=chain.request()
            assertEquals("GET",req.method)
            assertEquals("api.bookmate.yandex.net",req.url.host)
            assertEquals("fixture-token",req.header("auth-token"))
            assertNull(req.header("Cookie"))
            val path=req.url.encodedPath
            requested.add(path)
            val body=when(path) {
                "/api/v5/profile" -> """{"user":{"login":"fixture"}}"""
                "/api/v5/audio_cards/full_sync" -> {
                    when(req.url.queryParameter("changes_count")) {
                        "0" -> """{"audio_cards":[{"uuid":"card-a","changes_count":100,"hidden":false,"state":"listening","progress":42,"audiobook":{"uuid":"a","title":"Audio","authors":[{"uuid":"p","name":"Author"}],"narrators":[{"uuid":"n","name":"Narrator"}],"cover":{"small":"https://api.bookmate.yandex.net/assets/books/a.jpg"}}}]}"""
                        "100" -> """{"audio_cards":[]}"""
                        else -> error("Unexpected counter")
                    }
                }
                "/api/v5/comic_cards/full_sync" -> {
                    assertEquals("0",req.url.queryParameter("changes_count"))
                    """{"comic_cards":[{"uuid":"card-c","hidden":false,"state":"reading","progress":8,"comicbook":{"uuid":"c","title":"Comic"}}]}"""
                }
                else -> error("Unexpected path")
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider=YandexCatalogProvider(client,libraryEnabled=true) { "fixture-token" }
        for(view in listOf(AccountLibraryView.AUDIO,AccountLibraryView.COMIC)) {
            try {
                provider.accountLibraryPage(view,"2")
                fail("Unsupported continuation")
            } catch(e: CatalogFailure) { assertEquals("unavailable",e.code) }
        }
        assertTrue(requested.isEmpty())
        val audio=provider.accountLibraryPage(AccountLibraryView.AUDIO)
        val comic=provider.accountLibraryPage(AccountLibraryView.COMIC)
        assertTrue(audio.limited && comic.limited)
        assertNull(audio.nextCursor)
        assertNull(comic.nextCursor)
        assertEquals("AudioBook:a",audio.books.single().id)
        assertEquals(listOf("Author"),audio.books.single().authors)
        assertEquals(listOf("Narrator"),audio.books.single().narrators)
        assertEquals("https://api.bookmate.yandex.net/assets/books/a.jpg",audio.books.single().coverUrl)
        assertEquals("ComicBook:c",comic.books.single().id)
        assertEquals(listOf("/api/v5/profile","/api/v5/audio_cards/full_sync","/api/v5/audio_cards/full_sync","/api/v5/profile","/api/v5/comic_cards/full_sync"),requested)
    }

    @Test fun audioSyncContinuesShortBatchesUntilEmpty()=runBlocking {
        val requested=mutableListOf<String>()
        val client=OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val req=chain.request()
            val body=if(req.url.encodedPath=="/api/v5/profile") """{"user":{"login":"fixture"}}""" else {
                assertEquals("/api/v5/audio_cards/full_sync",req.url.encodedPath)
                val cursor=req.url.queryParameter("changes_count") ?: error("Missing counter")
                requested.add(cursor)
                val (first,size)=when(cursor) {
                    "0" -> 1 to 15
                    "15" -> 16 to 11
                    "26" -> 27 to 20
                    "46" -> 47 to 0
                    else -> error("Unexpected counter")
                }
                val rows=org.json.JSONArray()
                repeat(size) { offset ->
                    val n=first+offset
                    rows.put(JSONObject().put("uuid","card"+n).put("changes_count",n).put("hidden",false)
                        .put("state","pending").put("audiobook",JSONObject().put("uuid","b"+n).put("title","Fixture "+n)))
                }
                JSONObject().put("audio_cards",rows).toString()
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider=YandexCatalogProvider(client,libraryEnabled=true) { "fixture-token" }
        val page=provider.accountLibraryPage(AccountLibraryView.AUDIO)
        assertEquals(46,page.books.size)
        assertEquals(46,page.books.map { it.id }.distinct().size)
        assertEquals(listOf("0","15","26","46"),requested)
        assertTrue(page.limited)
        assertNull(page.nextCursor)
    }

    @Test fun audioSyncRejectsRepeatedCounterOrResourceAcrossBatches()=runBlocking {
        for(repeatCounter in listOf(true,false)) {
            var requests=0
            val client=OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
                val req=chain.request()
                val body=if(req.url.encodedPath=="/api/v5/profile") """{"user":{"login":"fixture"}}""" else {
                    requests++
                    val count=if(requests==1 || repeatCounter) 10 else 20
                    """{"audio_cards":[{"uuid":"card$requests","changes_count":$count,"hidden":false,"state":"pending","audiobook":{"uuid":"same","title":"Fixture"}}]}"""
                }
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                    .body(body.toResponseBody("application/json".toMediaType())).build()
            }.build()
            val provider=YandexCatalogProvider(client,libraryEnabled=true) { "fixture-token" }
            try {
                provider.accountLibraryPage(AccountLibraryView.AUDIO)
                fail("Invalid batch must fail")
            } catch(e: CatalogFailure) { assertEquals("library_invalid_response",e.code) }
            assertEquals(2,requests)
        }
    }

    @Test fun unifiedLibraryCombinesTypesWithoutStatusRequestsOrSeries()=runBlocking {
        val requested=mutableListOf<String>()
        val client=OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val req=chain.request()
            assertEquals("GET",req.method)
            assertEquals("fixture-token",req.header("auth-token"))
            assertEquals("api.bookmate.yandex.net",req.url.host)
            val path=req.url.encodedPath
            requested.add(path)
            val body=when(path) {
                "/api/v5/profile" -> """{"user":{"login":"fixture"}}"""
                "/api/v5/users/fixture/books" -> """{"books":[{"uuid":"same","title":"Same title","source_type":"html","library_card":{"state":"reading"}}]}"""
                "/api/v5/audio_cards/full_sync" -> when(req.url.queryParameter("changes_count")) {
                    "0" -> """{"audio_cards":[{"uuid":"card-a","changes_count":11,"hidden":false,"state":"finished","audiobook":{"uuid":"same","title":"Same title"}}]}"""
                    "11" -> """{"audio_cards":[{"uuid":"card-b","changes_count":12,"hidden":false,"state":"pending","audiobook":{"uuid":"b","title":"Fixture"}}]}"""
                    "12" -> """{"audio_cards":[]}"""
                    else -> error("Unexpected counter")
                }
                "/api/v5/comic_cards/full_sync" -> """{"comic_cards":[{"uuid":"card-c","hidden":false,"state":"reading","comicbook":{"uuid":"same","title":"Same title"}}]}"""
                else -> error("Unexpected path")
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        assertFalse(YandexCatalogProvider(client).supportsUnifiedAccountLibrary)
        val provider=YandexCatalogProvider(client,libraryEnabled=true) { "fixture-token" }
        val page=provider.unifiedAccountLibrary()
        assertTrue(page.limited)
        assertNull(page.nextCursor)
        assertEquals(listOf("TextBook:same","AudioBook:same","AudioBook:b","ComicBook:same"),page.books.map { it.id })
        assertEquals(3,page.books.count { it.title=="Same title" })
        assertFalse(requested.any { it.contains("series") || it.endsWith("/added") || it.endsWith("/finished") })
    }

    @Test fun syncLibraryRejectsMalformedCardsAndExcludesHidden() {
        val row="""{"uuid":"card","hidden":false,"state":"finished","audiobook":{"uuid":"a","title":"Fixture"}}"""
        val hidden="""{"uuid":"hidden","hidden":true}"""
        val view=AccountLibraryView.AUDIO
        fun parse(rows: String)=YandexCatalogProvider.normalizeSyncLibrary(JSONObject("""{"audio_cards":[$rows]}"""),view)
        assertEquals("AudioBook:a",parse("$row,$hidden").books.single().id)
        assertTrue(parse("").limited)
        assertTrue(parse("").books.isEmpty())
        for(bad in listOf("$row,$row", "$row,${row.replace("card","card2")}", row.replace("finished","reading"),
            row.replace("false","null"), row.replace("audiobook","comicbook"), row.replace("Fixture",""))) {
            assertThrows(CatalogFailure::class.java) { parse(bad) }
        }
    }

    @Test fun restLibraryUsesCurrentProfileAndVerifiedSubsets()=runBlocking {
        val requested=mutableListOf<String>()
        val client=OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val req=chain.request()
            assertEquals("GET",req.method)
            assertEquals("api.bookmate.yandex.net",req.url.host)
            assertEquals("fixture-token",req.header("auth-token"))
            val path=req.url.encodedPath
            val body=if(path=="/api/v5/profile") """{"user":{"login":"fixture"}}""" else {
                assertTrue(path in setOf("/api/v5/users/fixture/books","/api/v5/users/fixture/books/added","/api/v5/users/fixture/books/finished"))
                assertEquals("20",req.url.queryParameter("per_page"))
                val page=req.url.queryParameter("page")
                requested.add(path+":"+page)
                val count=if(path.endsWith("/books") && page=="1") 20 else 1
                val state=if(path.endsWith("/finished")) "finished" else "reading"
                val rows=org.json.JSONArray()
                repeat(count) { i -> rows.put(JSONObject().put("uuid","b"+page+"_"+i).put("title","Fixture")
                    .put("source_type","html").put("library_card",JSONObject().put("state",state))) }
                JSONObject().put("books",rows).toString()
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider=YandexCatalogProvider(client,libraryEnabled=true) { "fixture-token" }
        val first=provider.accountLibraryPage(AccountLibraryView.TEXT)
        assertEquals(20,first.books.size)
        assertEquals("2",first.nextCursor)
        val second=provider.accountLibraryPage(AccountLibraryView.TEXT,first.nextCursor)
        assertEquals("TextBook:b2_0",second.books.single().id)
        assertNull(second.nextCursor)
        for(view in listOf(AccountLibraryView.ADDED_TEXT,AccountLibraryView.FINISHED_TEXT))
            assertEquals(1,provider.accountLibraryPage(view).books.size)
        assertEquals(listOf("/api/v5/users/fixture/books:1","/api/v5/users/fixture/books:2",
            "/api/v5/users/fixture/books/added:1","/api/v5/users/fixture/books/finished:1"),requested)
        try {
            provider.accountLibraryPage(AccountLibraryView.TEXT,"02")
            fail("Invalid cursor must fail")
        } catch(e: CatalogFailure) { assertEquals("invalid",e.code) }
        assertEquals(4,requested.size)
    }

    @Test fun restLibraryRejectsWrongSubsetDuplicateAndUnknownType() {
        val row="""{"uuid":"b","title":"Fixture","source_type":"html","library_card":{"state":"finished"}}"""
        val valid=JSONObject("""{"books":[$row]}""")
        assertEquals("TextBook:b",YandexCatalogProvider.normalizeRestLibrary(valid,AccountLibraryView.FINISHED_TEXT,1,2).books.single().id)
        assertThrows(CatalogFailure::class.java) {
            YandexCatalogProvider.normalizeRestLibrary(valid,AccountLibraryView.ADDED_TEXT,1,2)
        }
        assertThrows(CatalogFailure::class.java) {
            YandexCatalogProvider.normalizeRestLibrary(JSONObject("""{"books":[$row,$row]}"""),AccountLibraryView.TEXT,1,2)
        }
        assertThrows(CatalogFailure::class.java) {
            YandexCatalogProvider.normalizeRestLibrary(JSONObject("""{"books":[${row.replace("html","unknown")}]}"""),AccountLibraryView.TEXT,1,2)
        }
    }

    @Test fun libraryRejectsWrongProfileRepeatedCursorAndWrongKind() {
        val valid=JSONObject("""{"data":{"user":{"login":"fixture","library":{"books":{"cursor":"next","page":[{"__typename":"AudioBook","book":{"uuid":"a","name":"Fixture"}}]}}}}}""")
        assertThrows(CatalogFailure::class.java) {
            YandexCatalogProvider.normalizeLibrary(valid,"other",AccountLibraryView.AUDIO,null)
        }
        assertThrows(CatalogFailure::class.java) {
            YandexCatalogProvider.normalizeLibrary(valid,"fixture",AccountLibraryView.AUDIO,"next")
        }
        assertThrows(CatalogFailure::class.java) {
            YandexCatalogProvider.normalizeLibrary(valid,"fixture",AccountLibraryView.TEXT,null)
        }
        val series=YandexCatalogProvider.normalizeFollowedSeries(JSONObject("""{"series":[
            {"uuid":"s","title":"Fixture","following":true,"parts_count":3,"authors":[{"uuid":"p","name":"Author"}],
             "cover":{"large":"https://evil.example/x.jpg","small":"https://api.bookmate.yandex.net/assets/books/fixture.jpg"}}
        ]}"""))
        assertTrue(series.limited)
        assertEquals("Series:s",series.books.single().id)
        assertEquals(3,series.books.single().itemCount)
        assertEquals("https://api.bookmate.yandex.net/assets/books/fixture.jpg",series.books.single().coverUrl)
    }

    @Test fun restAuthorBooksPreserveObjectCreditsAndValidatedCover() {
        val page=YandexCatalogProvider.normalizeAuthorBooks(JSONObject("""{"books":[
            {"uuid":"b","title":"Fixture","source_type":"html","authors":"Author",
             "authors_objects":[{"uuid":"p","name":"Author"}],
             "cover":{"large":"https://api.bookmate.yandex.net/assets/books/fixture.jpg","small":"https://evil.example/cover.jpg"},
             "readers_count":21,"age_restriction":16,"paper_pages":397},
            {"uuid":"c","title":"Fixture 2","source_type":"html","authors":"Display Only",
             "cover":{"large":"https://evil.example/cover.jpg","small":"https://api.bookmate.ru/assets/books/small.png"}},
            {"uuid":"d","title":"Fixture 3","source_type":"html","cover":{"url":"https://evil.example/a.jpg"}}
        ]}"""),1)
        val first=page.books[0]
        assertEquals(listOf("Author"),first.authors)
        assertEquals("https://api.bookmate.yandex.net/assets/books/fixture.jpg",first.coverUrl)
        assertEquals(listOf("Person:p"),first.linkedPeople().map { it.id })
        assertEquals(21,first.metadata.readersCount)
        assertEquals(16,first.metadata.minimumAge)
        assertEquals(397,first.metadata.paperPages)
        assertEquals(listOf("Display Only"),page.books[1].authors)
        assertTrue(page.books[1].linkedPeople().isEmpty())
        assertEquals("https://api.bookmate.ru/assets/books/small.png",page.books[1].coverUrl)
        assertNull(page.books[2].coverUrl)
    }

    @Test fun unifiedAdapterUsesVerifiedServerTypesAndCursor() = runBlocking {
        val bodies=mutableListOf<JSONObject>()
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val buffer=okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            val payload=JSONObject(buffer.readUtf8())
            bodies.add(payload)
            val query=payload.getJSONObject("variables").getJSONObject("query")
            val types=query.getJSONArray("types")
            val names=(0 until types.length()).map { types.getString(it) }
            val rows=when(names) {
                listOf("AUDIOBOOK") -> """{"__typename":"AudioBook","book":{"uuid":"aud","name":"Audio"}}"""
                listOf("TEXTBOOK","SERIAL") -> """{"__typename":"TextBook","book":{"uuid":"txt","name":"Book"}},{"__typename":"TextSerial","book":{"uuid":"ser","name":"Serial"}}"""
                else -> error("Unexpected types")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture").body("""{"data":{"search":{"page":[$rows],"cursor":"next"}}}"""
                    .toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider=YandexCatalogProvider(client)
        val requested=SearchRequest("fixture",category=SearchType.AUDIO)
        assertTrue(provider.searchCapabilities.supports(requested))
        assertEquals(requested,provider.searchCapabilities.requestForUnifiedSearch(requested))
        assertNull(provider.searchCapabilities.requestForUnifiedSearch(requested.copy(filters=setOf(SearchFilter.HIGH_RATED))))
        val response=provider.search(requested)
        assertEquals(listOf(BookKind.AUDIO),response.items.map { it.kind })
        assertEquals("next",response.nextCursor)
        assertNull(response.totalCount)
        assertNull(response.categoryCounts)
        provider.search(requested.copy(cursor=response.nextCursor))
        val combined=provider.search(requested.copy(category=SearchType.TEXT_ALL))
        assertEquals(listOf(BookKind.TEXT,BookKind.SERIAL),combined.items.map { it.kind })
        val queries=bodies.map { it.getJSONObject("variables").getJSONObject("query") }
        assertEquals("AUDIOBOOK",queries[0].getJSONArray("types").getString(0))
        assertEquals("next",queries[1].getString("cursor"))
        assertEquals(2,queries[2].getJSONArray("types").length())
        assertEquals("fixture",queries[0].getString("query"))
        Unit
    }

    @Test fun unsupportedCategoryAndFiltersNeverReachTransport() = runBlocking {
        val client=OkHttpClient.Builder().addInterceptor { error("Unexpected request") }.build()
        val provider=YandexCatalogProvider(client)
        for(request in listOf(SearchRequest("fixture",SearchType.PERSON),
            SearchRequest("fixture",SearchType.AUDIO,setOf(SearchFilter.HIGH_RATED)))) {
            try {
                provider.search(request)
                fail("Expected unsupported options")
            } catch(e: CatalogFailure) { assertEquals("unavailable",e.code) }
        }
        Unit
    }

    @Test fun personRolesAreExplicitAndIdentityCannotBeDownloaded() {
        val page=YandexCatalogProvider.normalize(JSONObject("""{"data":{"search":{"page":[
            {"__typename":"Person","uuid":"p","name":"Fixture","roles":["AUTHOR","NARRATOR"],"worksCount":8},
            {"__typename":"Person","uuid":"q","name":"Translator","roles":["TRANSLATOR"]}
        ]}}}"""))
        val person=page.books.first()
        assertEquals("Person:p",person.id)
        assertEquals(setOf(PersonRole.AUTHOR,PersonRole.NARRATOR),person.personRoles)
        assertTrue(SearchType.AUTHOR.matches(person))
        assertTrue(SearchType.NARRATOR.matches(person))
        assertFalse(SearchType.AUTHOR.matches(page.books.last()))
        assertFalse(YandexCatalogProvider(OkHttpClient()).offersDownload(person))
    }

    @Test fun narratorSearchKeepsOnlyMatchingNativeCredit()=runBlocking {
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val buffer=okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            val query=JSONObject(buffer.readUtf8()).getJSONObject("variables").getJSONObject("query")
            assertEquals("AUDIOBOOK",query.getJSONArray("types").getString(0))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture").body("""{"data":{"search":{"page":[
                    {"__typename":"AudioBook","book":{"uuid":"a","name":"One"},"narrators":[{"uuid":"p","name":"Same"}]},
                    {"__typename":"AudioBook","book":{"uuid":"b","name":"Two"},"narrators":[{"uuid":"q","name":"Same"}]}
                ],"cursor":"next"}}}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider=YandexCatalogProvider(client)
        val person=BookReference("yandex","Person:p","Same",kind=BookKind.PERSON,
            personRoles=setOf(PersonRole.NARRATOR))
        assertEquals(setOf(PersonWorksMode.NARRATOR_SEARCH),provider.personWorksModes(person))
        val page=provider.personWorks(person,PersonWorksMode.NARRATOR_SEARCH,null)
        assertEquals(listOf("AudioBook:a"),page.books.map { it.id })
        assertTrue(page.limited)
        assertEquals("next",page.nextCursor)
        Unit
    }

    @Test fun personSearchUsesNativeCategories()=runBlocking {
        val types=mutableListOf<String>()
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val buffer=okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            types.add(JSONObject(buffer.readUtf8()).getJSONObject("variables")
                .getJSONObject("query").getJSONArray("types").getString(0))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture").body("""{"data":{"search":{"page":[
                    {"__typename":"Person","uuid":"p","name":"Fixture","roles":["AUTHOR","NARRATOR"]}
                ]}}}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider=YandexCatalogProvider(client)
        assertEquals("Person:p",provider.search(SearchRequest("fixture",SearchType.AUTHOR)).items.single().id)
        assertEquals("Person:p",provider.search(SearchRequest("fixture",SearchType.NARRATOR)).items.single().id)
        assertEquals(listOf("AUTHOR","NARRATOR"),types)
        Unit
    }

    @Test fun authorWorksUsesPublicReadOnlyPageAndNoToken()=runBlocking {
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            assertEquals("GET",request.method)
            assertEquals("/api/v5/authors/p/books",request.url.encodedPath)
            assertEquals("author",request.url.queryParameter("role"))
            assertEquals("25",request.url.queryParameter("per_page"))
            assertEquals("1",request.url.queryParameter("page"))
            assertNull(request.header("auth-token"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("Fixture").body("""{"books":[{"uuid":"b","title":"Book","source_type":"html"}]}"""
                    .toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider=YandexCatalogProvider(client) { error("No account access") }
        val person=BookReference("yandex","Person:p","Author",kind=BookKind.PERSON,
            personRoles=setOf(PersonRole.AUTHOR))
        val page=provider.personWorks(person)
        assertEquals("TextBook:b",page.books.single().id)
        assertNull(page.nextCursor)
        assertFalse(page.limited)
        assertFalse(provider.supportsPersonWorks(person.copy(personRoles=setOf(PersonRole.NARRATOR))))
        Unit
    }

    @Test fun catalogDetailsKeepRealCountsAndNamedCreditIdentity() {
        val page=YandexCatalogProvider.normalize(JSONObject("""{"data":{"search":{"page":[
            {"__typename":"AudioBook","listenersCount":42,
              "book":{"uuid":"a","name":"Fixture","annotation":"Description","ageRestriction":16,
                "topics":[{"name":"Fantasy"}],"tags":[{"name":"Magic"}],
                "authors":[{"uuid":"p","name":"Author"}]},
              "narrators":[{"uuid":"p","name":"Author"},{"uuid":"q","name":"Reader"}]}
        ]}}}"""))
        val book=page.books.single()
        assertEquals("Description",book.metadata.annotation)
        assertEquals(listOf("Fantasy"),book.metadata.topics)
        assertEquals(listOf("Magic"),book.metadata.tags)
        assertEquals(42,book.metadata.listenersCount)
        assertEquals(16,book.metadata.minimumAge)
        assertNull(book.metadata.ratingAverage)
        val people=book.linkedPeople()
        assertEquals(listOf("Person:p","Person:q"),people.map { it.id })
        assertEquals(setOf(PersonRole.AUTHOR,PersonRole.NARRATOR),people.first().personRoles)
        assertEquals(setOf(PersonRole.NARRATOR),people.last().personRoles)
        assertTrue(people.all { !BookKind.downloadable(it.kind) })
        val invalid=YandexCatalogProvider.catalogMetadata(JSONObject("""{"annotation":42,
            "original_year":"invalid","paper_pages":-1,"publication_date":"2022-02-31"}"""),
            JSONObject("""{"readersCount":-1}"""),BookKind.TEXT)
        assertEquals(BookMetadata(),invalid)
        val rest=YandexCatalogProvider.catalogMetadata(JSONObject("""{"original_year":2007,
            "paper_pages":320,"publication_date":"2020-01-01","language":"ru"}"""),JSONObject(),BookKind.TEXT)
        assertEquals(2007,rest.writtenYear)
        assertEquals(320,rest.paperPages)
        assertEquals("2020-01-01",rest.publicationDate)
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
