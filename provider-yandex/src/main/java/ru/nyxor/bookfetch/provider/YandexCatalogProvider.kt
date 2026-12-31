package ru.nyxor.bookfetch.provider

import java.io.IOException
import java.net.URI
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class YandexCatalogProvider(private val client: OkHttpClient,
    private val libraryEnabled: Boolean = false,
    private val bookToken: suspend () -> String? = { null }) : BookProvider {
    override val id = "yandex"
    override val supportsNeroChapterExport = true
    override fun displayName(language: String) = if (language == "ru") "Яндекс Книги" else "Yandex Books"
    override val publicSearch = true
    override val supportsAccountLibrary get()=libraryEnabled
    override val accountLibraryViews get()=if(libraryEnabled) linkedSetOf(AccountLibraryView.TEXT,AccountLibraryView.ADDED_TEXT,
        AccountLibraryView.FINISHED_TEXT,AccountLibraryView.AUDIO,AccountLibraryView.COMIC,AccountLibraryView.SERIES) else emptySet()

    override val supportsUnifiedAccountLibrary get()=libraryEnabled

    override suspend fun unifiedAccountLibrary(): AccountLibraryPage {
        if(!supportsUnifiedAccountLibrary) throw CatalogFailure("unavailable")
        val token=bookToken() ?: throw CatalogFailure("auth")
        val books=linkedMapOf<String,BookReference>()
        var limited=false
        for(view in listOf(AccountLibraryView.TEXT,AccountLibraryView.AUDIO,AccountLibraryView.COMIC)) {
            var cursor: String?=null
            val consumed=mutableSetOf<String>()
            var pages=0
            do {
                if(++pages>512) throw CatalogFailure("library_invalid_response")
                if(bookToken()!=token) throw CatalogFailure("auth")
                val result=accountLibraryPage(view,cursor)
                if(bookToken()!=token) throw CatalogFailure("auth")
                val ids=result.books.map { it.id }
                if(ids.size!=ids.distinct().size ||
                    result.books.any { it.providerId!=id || !BookKind.downloadable(it.kind) || it.id in books } ||
                    books.size+ids.size>30000)
                    throw CatalogFailure("library_invalid_response")
                result.books.forEach { books[it.id]=it }
                limited=limited || result.limited
                cursor=result.nextCursor
                if(cursor!=null && (ids.isEmpty() || !consumed.add(cursor)))
                    throw CatalogFailure("library_invalid_response")
            } while(cursor!=null)
        }
        if(bookToken()!=token) throw CatalogFailure("auth")
        return AccountLibraryPage(books.values.toList(),limited=limited)
    }

    /** QA-only account library: verified read-only REST endpoints; sync cards may be incomplete. */
    override suspend fun accountLibraryPage(view: AccountLibraryView,cursor: String?): AccountLibraryPage {
        if(view !in accountLibraryViews) throw CatalogFailure("unavailable")
        if(cursor!=null && (cursor.isBlank() || cursor.length>4096 || cursor.any { it.isISOControl() }))
            throw CatalogFailure("invalid")
        if(view in setOf(AccountLibraryView.SERIES,AccountLibraryView.AUDIO,AccountLibraryView.COMIC) && cursor!=null)
            throw CatalogFailure("unavailable")
        val page=if(cursor==null) 1 else cursor.toIntOrNull()?.takeIf {
            it in 2 until Int.MAX_VALUE && cursor==it.toString()
        } ?: throw CatalogFailure("invalid")
        val token=bookToken() ?: throw CatalogFailure("auth")
        fun request(url: String)=Request.Builder().url(url).header("Accept","application/json")
            .header("User-Agent","BookFetch-Android/1").header("auth-token",token)
        val login=fetchJson(request("https://api.bookmate.yandex.net/api/v5/profile").build(),::libraryLogin)
        if(bookToken()!=token) throw CatalogFailure("auth")
        val url=HttpUrl.Builder().scheme("https").host("api.bookmate.yandex.net")
            .addPathSegments("api/v5/users").addPathSegment(login)
        val result=if(view==AccountLibraryView.SERIES) {
            url.addPathSegments("series/following").addQueryParameter("page","1")
                .addQueryParameter("per_page","20").addQueryParameter("lang","ru")
            fetchJson(request(url.build().toString()).build(),true,parse=::normalizeFollowedSeries)
        } else if(view==AccountLibraryView.AUDIO) {
            loadAudioLibrary(token) { request(it).build() }
        } else if(view==AccountLibraryView.COMIC) {
            val resource="comic_cards"
            val syncUrl=HttpUrl.Builder().scheme("https").host("api.bookmate.yandex.net")
                .addPathSegments("api/v5").addPathSegment(resource).addPathSegment("full_sync")
                .addQueryParameter("changes_count","0").build()
            fetchJson(request(syncUrl.toString()).build(),true) { normalizeSyncLibrary(it,view) }
        } else {
            url.addPathSegment("books")
            when(view) {
                AccountLibraryView.ADDED_TEXT -> url.addPathSegment("added")
                AccountLibraryView.FINISHED_TEXT -> url.addPathSegment("finished")
                AccountLibraryView.TEXT -> Unit
                else -> throw CatalogFailure("unavailable")
            }
            url.addQueryParameter("page",page.toString()).addQueryParameter("per_page","20")
            fetchJson(request(url.build().toString()).build(),true) {
                normalizeRestLibrary(it,view,page,20)
            }
        }
        if(bookToken()!=token) throw CatalogFailure("auth")
        return result
    }
    /** full_sync returns variable-sized batches. Only an empty batch ends the
     * observed audio traversal. Keep all intermediate data in this request;
     * never publish an incomplete traversal as a successful refresh. */
    private suspend fun loadAudioLibrary(token: String, request: (String)->Request): AccountLibraryPage {
        var counter=0L
        val cards=mutableSetOf<String>()
        val books=linkedMapOf<String,BookReference>()
        repeat(128) {
            if(bookToken()!=token) throw CatalogFailure("auth")
            val url=HttpUrl.Builder().scheme("https").host("api.bookmate.yandex.net")
                .addPathSegments("api/v5/audio_cards/full_sync")
                .addQueryParameter("changes_count",counter.toString()).build()
            val (page,ids,next)=fetchJson(request(url.toString()),true) { root ->
                val normalized=normalizeSyncLibrary(root,AccountLibraryView.AUDIO)
                val rows=root.getJSONArray("audio_cards")
                val batchIds=mutableSetOf<String>()
                var maximum=counter
                for(i in 0 until rows.length()) {
                    val row=rows.getJSONObject(i)
                    val count=when(val value=row.opt("changes_count")) {
                        is Int -> value.toLong()
                        is Long -> value
                        else -> throw CatalogFailure("invalid")
                    }
                    if(count<=counter) throw CatalogFailure("invalid")
                    maximum=maxOf(maximum,count)
                    if(!batchIds.add(row.getString("uuid"))) throw CatalogFailure("invalid")
                }
                Triple(normalized,batchIds,maximum)
            }
            if(bookToken()!=token) throw CatalogFailure("auth")
            if(ids.isEmpty()) return AccountLibraryPage(books.values.toList(),limited=true)
            if(next<=counter || ids.any { it in cards } || cards.size+ids.size>10000)
                throw CatalogFailure("library_invalid_response")
            cards.addAll(ids)
            for(book in page.books) {
                if(books.putIfAbsent(book.id,book)!=null) throw CatalogFailure("library_invalid_response")
            }
            counter=next
        }
        throw CatalogFailure("library_invalid_response")
    }

    override val supportsSeries = true
    override val supportsSerial = true
    override val searchKinds = setOf(BookKind.TEXT, BookKind.AUDIO, BookKind.SERIAL, BookKind.COMIC, BookKind.SERIES)
    override val searchCapabilities = SearchCapabilities(serverCategories=categoryTypes.keys)
    override val downloadKinds = setOf(BookKind.TEXT, BookKind.AUDIO, BookKind.SERIAL, BookKind.COMIC)
    override fun displayBookId(book: BookReference) = book.id.substringAfter(':')
    override fun publicSourceUrl(book: BookReference): String? {
        if (book.providerId != id || !book.id.startsWith(book.kind + ":")) return null
        val uid = book.id.removePrefix(book.kind + ":")
        val path = paths[book.kind] ?: return null
        if (!validId(uid)) return null
        val expected = "https://books.yandex.ru/$path/$uid"
        return book.sourceUrl?.takeIf { it == expected }
    }
    override fun publicCoverUrl(raw: String): String? = publicCover(raw)
    override fun acceptsDownloadReference(book: BookReference): Boolean =
        super<BookProvider>.acceptsDownloadReference(book) &&
            book.id.startsWith(book.kind + ":") && validId(book.id.removePrefix(book.kind + ":"))
    override suspend fun acquisitions(bookId: String): List<Acquisition> = emptyList()

    override suspend fun search(request: SearchRequest): SearchResponse {
        if (!searchCapabilities.supports(request)) throw CatalogFailure("unavailable")
        val page=searchPage(request.query,request.cursor,categoryTypes.getValue(request.category))
        // The server must honor the requested category; never retry as ALL.
        if (page.books.any { !request.category.matches(it) }) throw CatalogFailure("invalid")
        return SearchResponse.fromLegacy(page)
    }

    override suspend fun search(query: String, cursor: String?): SearchPage =
        searchPage(query,cursor,emptyList())

    private suspend fun searchPage(query: String,cursor: String?,types: List<String>): SearchPage {
        val text = query.trim()
        require(text.length in 1..200 && (cursor?.length ?: 0) <= 4096)
        val payload = JSONObject().put("operationName", "Search").put("query", QUERY)
            .put("variables", JSONObject().put("query", JSONObject().put("query", text)
                .put("cursor", cursor ?: "").put("noMisspell", false).put("types", org.json.JSONArray(types))))
        val request = Request.Builder().url("https://api-gateway.bookmate.yandex.net/graphql")
            .header("Accept", "application/json").header("User-Agent", "BookFetch-Android/1")
            .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        return fetchJson(request,::normalize)
    }

    override fun supportsPersonWorks(person: BookReference): Boolean =
        person.providerId==id && person.kind==BookKind.PERSON &&
            PersonRole.AUTHOR in person.personRoles && person.id.startsWith("Person:") &&
            validId(person.id.removePrefix("Person:"))

    override fun personWorksModes(person: BookReference): Set<PersonWorksMode> {
        if(person.providerId!=id || person.kind!=BookKind.PERSON ||
            !person.id.startsWith("Person:") || !validId(person.id.removePrefix("Person:"))) return emptySet()
        return buildSet {
            if(PersonRole.AUTHOR in person.personRoles) {
                add(PersonWorksMode.AUTHOR_TEXT)
                add(PersonWorksMode.AUTHOR_SEARCH)
            }
            if(PersonRole.NARRATOR in person.personRoles) add(PersonWorksMode.NARRATOR_SEARCH)
        }
    }

    /** Observed public author text-book collection. Narrator/audio relations
     * need their own verified contract; do not infer them from this endpoint. */
    override suspend fun personWorks(person: BookReference,cursor: String?): PersonWorksPage {
        if(!supportsPersonWorks(person)) throw CatalogFailure("unavailable")
        val page=if(cursor==null) 1 else cursor.toIntOrNull()?.takeIf {
            it>=2 && it<Int.MAX_VALUE && it.toString()==cursor
        } ?: throw CatalogFailure("invalid")
        val url=HttpUrl.Builder().scheme("https").host("api.bookmate.yandex.net")
            .addPathSegments("api/v5/authors").addPathSegment(person.id.removePrefix("Person:"))
            .addPathSegment("books").addQueryParameter("role","author")
            .addQueryParameter("page",page.toString()).addQueryParameter("per_page","25").build()
        return fetchJson(Request.Builder().url(url).header("Accept","application/json")
            .header("User-Agent","BookFetch-Android/1").build()) { normalizeAuthorBooks(it,page) }
    }

    override suspend fun series(bookId: String): SeriesContents {
        val uid = bookId.removePrefix("Series:")
        if (!bookId.startsWith("Series:") || !validId(uid)) throw CatalogFailure("invalid")
        val token = bookToken() ?: throw CatalogFailure("auth")
        val first = okhttp3.HttpUrl.Builder().scheme("https").host("api.bookmate.yandex.net")
            .addPathSegments("api/v5/series").addPathSegment(uid).addPathSegment("parts")
            .addQueryParameter("per_page","50").build()
        var url = first
        val visited = mutableSetOf<String>()
        val items = linkedMapOf<String,BookReference>()
        var ordinal = 0
        repeat(5) { page ->
            if (!visited.add(url.toString())) return SeriesContents(items.values.toList(),true)
            val request = Request.Builder().url(url).header("Accept","application/json")
                .header("User-Agent","BookFetch-Android/1").header("auth-token",token).build()
            val root = fetchJson(request,{ it })
            val rows = root.optJSONArray("parts") ?: throw CatalogFailure("invalid")
            if (rows.length() > 200) throw CatalogFailure("invalid")
            for (i in 0 until rows.length()) {
                ordinal++
                val item = normalizeSeriesItem(rows.optJSONObject(i) ?: continue,ordinal) ?: continue
                if (item.id !in items && items.size == 200) return SeriesContents(items.values.toList(),true)
                items.putIfAbsent(item.id,item)
            }
            val next = (root.opt("next_page") as? String)?.takeIf { it.isNotBlank() }
                ?: (root.opt("next") as? String)?.takeIf { it.isNotBlank() }
            if (rows.length() == 0) return SeriesContents(items.values.toList(),false)
            if (next != null) {
                val candidate = if (next.startsWith("?")) url.resolve(next)
                    else first.resolve("/api/v5/")?.resolve(next)
                url = candidate?.takeIf { validSeriesPage(first,it) } ?: throw CatalogFailure("invalid")
            } else if (rows.length() >= 50) {
                url = first.newBuilder().setQueryParameter("page",(page+2).toString()).build()
            } else return SeriesContents(items.values.toList(),false)
            if (items.size >= 200) return SeriesContents(items.values.toList(),true)
        }
        return SeriesContents(items.values.toList(),true)
    }

    /** Read metadata only; never request episode contents from the catalogue. */
    override suspend fun serial(bookId: String): SerialContents {
        val token=bookToken() ?: throw CatalogFailure("auth")
        return inspectSerial(bookId,token).first
    }

    suspend fun inspectSerial(bookId: String, token: String): Pair<SerialContents,JSONObject> {
        val uid=bookId.removePrefix("TextSerial:")
        if (!bookId.startsWith("TextSerial:") || !validId(uid)) throw CatalogFailure("invalid")
        val base=HttpUrl.Builder().scheme("https").host("api.bookmate.yandex.net")
            .addPathSegments("api/v5/books").addPathSegment(uid).build()
        fun request(url: HttpUrl) = Request.Builder().url(url)
            .header("Accept","application/json").header("User-Agent","BookFetch-Android/1")
            .header("auth-token",token).build()
        val book=fetchJson(request(base),false,true) { root ->
            val resource=root.optJSONObject("book") ?: root
            if (resource.optString("source_type")!="serial" ||
                resource.optString("uuid",uid)!=uid) throw CatalogFailure("invalid")
            root
        }
        val resource=book.optJSONObject("book") ?: book
        val access=resource.opt("can_be_read") as? Boolean
        val total=(resource.opt("episodes_count") as? Int)?.takeIf { it>=0 }
        // Unknown/denied parent access is metadata only, as on the server.
        if (access!=true) return SerialContents(total,access,emptyList()) to book
        if (total==null || total>200) throw CatalogFailure("serial_limit")
        if (total==0) return SerialContents(0,true,emptyList()) to book
        val episodes=mutableListOf<SerialEpisode>()
        val ids=mutableSetOf<String>()
        val positions=mutableSetOf<Int>()
        for (page in 1..4) {
            val url=base.newBuilder().addPathSegment("episodes").addQueryParameter("per_page","50")
                .addQueryParameter("page",page.toString()).build()
            val rows=fetchJson(request(url),false,true) { root -> normalizeSerialPage(root,uid,total) }
            for (row in rows) {
                if (!ids.add(row.id) || !positions.add(row.position)) throw CatalogFailure("serial_incomplete")
                episodes.add(row)
            }
            if (episodes.size==total) return SerialContents(total,true,episodes.sortedBy { it.position }) to book
            if (episodes.size>total || rows.size<50) throw CatalogFailure("serial_incomplete")
        }
        throw CatalogFailure("serial_incomplete")
    }

    private suspend fun <T> fetchJson(request: Request, parse: (JSONObject)->T): T =
        fetchJson(request,false,parse=parse)

    /** Only the QA library operation exposes bounded diagnostic categories.
     * Never include a response body, request URL, login, cursor or token. */
    private suspend fun <T> fetchJson(request: Request, libraryDiagnostics: Boolean, serialTransfer: Boolean = false, parse: (JSONObject)->T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(CatalogFailure(if(serialTransfer && e is javax.net.ssl.SSLException) "unavailable" else "network"))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val page = response.use { r ->
                            if (libraryDiagnostics && !r.isSuccessful)
                                throw CatalogFailure("library_http_"+r.code.coerceIn(100,599))
                            if (serialTransfer && ru.nyxor.bookfetch.transientFileStatus(r.code)) throw CatalogFailure("network")
                            if (r.code == 429) throw CatalogFailure("rate")
                            if (r.code == 401 || r.code == 403) throw CatalogFailure("auth")
                            if (!r.isSuccessful) throw CatalogFailure("unavailable")
                            val body = r.body ?: throw CatalogFailure("invalid")
                            if (body.contentType()?.subtype != "json") throw CatalogFailure("invalid")
                            if (body.contentLength() > MAX_BYTES) throw CatalogFailure("invalid")
                            val out = java.io.ByteArrayOutputStream()
                            body.byteStream().use { input ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    if (out.size() + count > MAX_BYTES) throw CatalogFailure("invalid")
                                    out.write(buffer, 0, count)
                                }
                            }
                            parse(JSONObject(out.toString("UTF-8")))
                        }
                        if (continuation.isActive) continuation.resume(page)
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(
                            if (libraryDiagnostics && (e !is CatalogFailure || e.code=="invalid"))
                                CatalogFailure("library_invalid_response")
                            else if (e is CatalogFailure) e
                            else if (serialTransfer && e is IOException && e !is javax.net.ssl.SSLException) CatalogFailure("network")
                            else CatalogFailure("invalid"))
                    }
                }
            })
        }

    companion object {
        // Verified live SearchParamsInput types, combinations use OR.
        private val categoryTypes = mapOf(
            SearchType.ALL to emptyList(),
            SearchType.TEXT to listOf("TEXTBOOK"),
            SearchType.TEXT_ALL to listOf("TEXTBOOK","SERIAL"),
            SearchType.TEXT_AND_COMICS to listOf("TEXTBOOK","SERIAL","COMICBOOK"),
            SearchType.AUDIO to listOf("AUDIOBOOK"),
            SearchType.SERIAL to listOf("SERIAL"),
            SearchType.COMIC to listOf("COMICBOOK"),
            SearchType.SERIES to listOf("SERIES"),
            SearchType.AUTHOR to listOf("AUTHOR"),
            SearchType.NARRATOR to listOf("NARRATOR"))
        private const val MAX_BYTES = 2 * 1024 * 1024
        private val paths = mapOf("TextBook" to "books", "AudioBook" to "audiobooks",
            "ComicBook" to "comicbooks", "TextSerial" to "serials", "Series" to "series")

        fun publicCover(raw: String): String? = try {
            val u = URI(raw)
            raw.takeIf { raw.length in 1..2048 && raw.all { it.code in 33..126 } &&
                u.scheme == "https" && u.host in setOf("api.bookmate.ru", "api.bookmate.yandex.net") &&
                u.port == -1 && u.rawUserInfo == null && u.rawFragment == null &&
                u.rawPath.matches(Regex("/assets/(?:[A-Za-z0-9_-]+/)+[A-Za-z0-9_.-]+[.](?:png|jpe?g|webp|gif)", RegexOption.IGNORE_CASE)) &&
                (u.rawQuery == null || u.rawQuery.matches(Regex("image_hash=[a-fA-F0-9]{16,128}"))) }
        } catch (_: Exception) { null }

        private fun clean(s: String) = s.filter { !it.isISOControl() }.trim().take(500)
        private fun personNames(rows: org.json.JSONArray?): List<String> =
            (0 until minOf(rows?.length() ?: 0,30)).mapNotNull { i ->
                (rows?.optJSONObject(i)?.opt("name") as? String)?.let(::clean)?.takeIf(String::isNotBlank)
            }.distinct()
        private fun credits(rows: org.json.JSONArray?,role: PersonRole): Set<PersonCredit> =
            (0 until (rows?.length() ?: 0)).mapNotNull { i ->
                val row=rows?.optJSONObject(i) ?: return@mapNotNull null
                val uid=row.opt("uuid") as? String ?: return@mapNotNull null
                val name=(row.opt("name") as? String)?.let(::clean)?.takeIf(String::isNotBlank)
                if(validId(uid)) PersonCredit("Person:"+uid,role,name) else null
            }.toSet()
        private fun displayAnnotation(value: Any?): String? = (value as? String)
            ?.map { if(it.isISOControl() && it!='\n') ' ' else it }?.joinToString("")
            ?.trim()?.take(8000)?.takeIf { it.isNotBlank() }

        private fun catalogLabels(rows: org.json.JSONArray?): List<String> =
            (0 until minOf(rows?.length() ?: 0,40)).mapNotNull { i ->
                val row=rows?.optJSONObject(i) ?: return@mapNotNull null
                (row.opt("name") as? String)?.let(::clean)?.takeIf { it.isNotBlank() }
            }.distinct()

        private fun catalogDate(value: Any?): String? = (value as? String)?.takeIf {
            it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) &&
                runCatching { java.time.LocalDate.parse(it) }.isSuccess
        }

        /** Existing GraphQL catalog fields and observed REST metadata only. */
        fun catalogMetadata(book: JSONObject,entry: JSONObject,kind: String): BookMetadata {
            val year=when(val value=book.opt("original_year")) {
                is Int -> value
                is String -> value.takeIf { it.matches(Regex("[0-9]{4}")) }?.toIntOrNull()
                else -> null
            }?.takeIf { it in 1000..9999 }
            val pages=(book.opt("paper_pages") as? Int)?.takeIf { it>0 && kind==BookKind.TEXT }
            return BookMetadata(
                languageCode=(book.opt("language") as? String)?.takeIf { it.matches(Regex("[a-z]{2,3}")) },
                publicationDate=catalogDate(book.opt("publication_date")),
                minimumAge=((book.opt("ageRestriction") as? Int) ?: (book.opt("age_restriction") as? Int))?.takeIf { it in 0..21 },
                annotation=displayAnnotation(book.opt("annotation")),
                topics=catalogLabels(book.optJSONArray("topics")),
                tags=catalogLabels(book.optJSONArray("tags")),
                writtenYear=year,paperPages=pages,
                readersCount=((entry.opt("readersCount") as? Int) ?: (book.opt("readers_count") as? Int))
                    ?.takeIf { it>=0 && kind!=BookKind.AUDIO },
                listenersCount=(entry.opt("listenersCount") as? Int)?.takeIf { it>=0 && kind==BookKind.AUDIO })
        }

        private fun publisherName(resource: JSONObject): String? =
            (resource.optJSONObject("publisher")?.opt("name") as? String)?.let(::clean)?.takeIf(String::isNotBlank)
        private fun validId(s: String) = s.matches(Regex("[A-Za-z0-9_-]{1,160}"))

        fun validSeriesPage(first: HttpUrl, next: HttpUrl): Boolean =
            next.isHttps && next.host == first.host && next.port == 443 &&
                next.username.isEmpty() && next.password.isEmpty() && next.fragment == null &&
                next.encodedPath == first.encodedPath && next.toString().length <= 4096

        fun normalizeSerialPage(root: JSONObject, uid: String, total: Int): List<SerialEpisode> {
            if (!validId(uid) || total !in 1..200) throw CatalogFailure("serial_incomplete")
            val rows=root.optJSONArray("episodes") ?: throw CatalogFailure("serial_incomplete")
            if (rows.length() !in 1..50) throw CatalogFailure("serial_incomplete")
            val ids=mutableSetOf<String>()
            val positions=mutableSetOf<Int>()
            return (0 until rows.length()).map { i ->
                val row=rows.optJSONObject(i) ?: throw CatalogFailure("serial_incomplete")
                val id=row.opt("uuid") as? String ?: throw CatalogFailure("serial_incomplete")
                val position=row.opt("position") as? Int ?: throw CatalogFailure("serial_incomplete")
                if (row.opt("source_type")!="serial_episode" || row.opt("parent_uuid")!=uid ||
                    !validId(id) || position !in 1..total || !ids.add(id) || !positions.add(position))
                    throw CatalogFailure("serial_incomplete")
                SerialEpisode(id,position,clean((row.opt("title") as? String).orEmpty()),
                    row.opt("can_be_read") as? Boolean,
                    row.opt("can_be_downloaded")==false || row.opt("encrypted")==true || row.opt("drm")==true ||
                        row.optJSONObject("export")?.let { it.opt("allowed")==false || it.opt("encrypted")==true ||
                            it.opt("drm")==true || it.has("url") && it.opt("url")!="https://api.bookmate.yandex.net/api/v5/books/$id/content/v4" }==true)
            }
        }

        fun normalizeSeriesItem(row: JSONObject, ordinal: Int): BookReference? {
            val resource = row.optJSONObject("resource") ?: row.optJSONObject("book")
                ?: row.optJSONObject("audiobook") ?: row.optJSONObject("comicbook") ?: row
            val type = (row.opt("resource_type") as? String)?.takeIf { it.isNotBlank() }
                ?: listOf("book","audiobook","comicbook").firstOrNull { row.optJSONObject(it) != null }
                ?: "book"
            val kind = when(type) {
                "book" -> if (resource.optString("source_type") == "serial") "TextSerial" else "TextBook"
                "audiobook" -> "AudioBook"
                "comicbook" -> "ComicBook"
                else -> return null
            }
            val uid = resource.optString("uuid")
            if (!validId(uid)) return null
            val title = clean(resource.optString("title")).ifBlank { clean(resource.optString("name")) }.ifBlank { uid }
            val position = sequenceOf(row.opt("position_label"),row.opt("position"))
                .mapNotNull { when(it) { is String -> clean(it); is Number -> it.toString(); else -> null } }
                .firstOrNull { it.isNotBlank() } ?: ordinal.toString()
            // REST book objects use authors_objects and cover.small/large;
            // series fixtures also support the older object-array and cover.url shape.
            val authors = resource.optJSONArray("authors_objects") ?: resource.optJSONArray("authors")
            val names = personNames(authors).ifEmpty {
                listOfNotNull((resource.opt("authors") as? String)?.let(::clean)?.takeIf(String::isNotBlank))
            }
            val image = resource.optJSONObject("cover")
            val cover = listOf("url","large","small").firstNotNullOfOrNull { field ->
                (image?.opt(field) as? String)?.let(::publicCover)
            }
            return BookReference("yandex","$kind:$uid",title,names,cover,kind,
                "https://books.yandex.ru/${paths.getValue(kind)}/$uid",position,
                publisher=publisherName(resource),translators=personNames(resource.optJSONArray("translators")),
                narrators=personNames(resource.optJSONArray("narrators") ?: row.optJSONArray("narrators")),
                metadata=catalogMetadata(resource,row,kind),
                personCredits=credits(authors,PersonRole.AUTHOR)+
                    credits(resource.optJSONArray("narrators") ?: row.optJSONArray("narrators"),PersonRole.NARRATOR))
        }

        fun normalizeAuthorBooks(root: JSONObject,page: Int): PersonWorksPage {
            require(page in 1 until Int.MAX_VALUE)
            val rows=root.optJSONArray("books") ?: throw CatalogFailure("invalid")
            if(rows.length()>25) throw CatalogFailure("invalid")
            val items=linkedMapOf<String,BookReference>()
            var limited=false
            for(i in 0 until rows.length()) {
                val row=rows.optJSONObject(i)
                // Only HTML text books were observed in the real author endpoint.
                if(row==null || row.opt("source_type")!="html") { limited=true; continue }
                val item=normalizeSeriesItem(JSONObject().put("resource_type","book")
                    .put("resource",row),i+1)?.copy(position=null)
                if(item==null || items.putIfAbsent(item.id,item)!=null) limited=true
            }
            return PersonWorksPage(items.values.toList(),
                if(rows.length()==25 && !limited) (page+1).toString() else null,limited)
        }

        fun normalize(root: JSONObject): SearchPage {
            if (root.optJSONArray("errors")?.length()?.let { it > 0 } == true) throw CatalogFailure("unavailable")
            val result = root.optJSONObject("data")?.optJSONObject("search") ?: throw CatalogFailure("invalid")
            val entries = result.optJSONArray("page") ?: throw CatalogFailure("invalid")
            val books = LinkedHashMap<String, BookReference>()
            for (i in 0 until minOf(entries.length(), 100)) {
                val entry = entries.optJSONObject(i) ?: continue
                val kind = entry.optString("__typename")
                if(kind=="Person") {
                    val uid=entry.optString("uuid")
                    val name=clean(entry.optString("name"))
                    if(!validId(uid) || name.isBlank()) continue
                    val rawRoles=entry.optJSONArray("roles")
                    val roles=(0 until (rawRoles?.length() ?: 0)).mapNotNull { n ->
                        when(rawRoles?.opt(n)) {
                            "AUTHOR" -> PersonRole.AUTHOR
                            "NARRATOR" -> PersonRole.NARRATOR
                            else -> null
                        }
                    }.toSet()
                    val key="Person:"+uid
                    val previous=books[key]
                    books[key]=BookReference("yandex",key,name,
                        coverUrl=entry.optJSONObject("avatar")?.optString("url")?.let(::publicCover),
                        kind=BookKind.PERSON,itemCount=(entry.opt("worksCount") as? Int)?.takeIf { it>=0 },
                        personRoles=roles+previous?.personRoles.orEmpty())
                    continue
                }
                val path = paths[kind] ?: continue
                val book = if (kind == "Series") entry else entry.optJSONObject("book") ?: continue
                val uid = book.optString("uuid")
                val title = clean(book.optString("name"))
                if (!uid.matches(Regex("[A-Za-z0-9_-]{1,160}")) || title.isBlank()) continue
                val id = "$kind:$uid"
                val authors = book.optJSONArray("authors")
                val names = (0 until minOf(authors?.length() ?: 0, 30))
                    .mapNotNull { authors?.optJSONObject(it)?.optString("name")?.let(::clean)?.takeIf(String::isNotBlank) }.distinct()
                val cover = book.optJSONObject("cover")?.optString("url")?.let(::publicCover)
                val itemCount = when(kind) {
                    "Series" -> entry.optJSONObject("items")?.optInt("total",-1)
                    "TextSerial" -> entry.optJSONObject("episodes")?.optInt("total",-1)
                    else -> null
                }?.takeIf { it >= 0 }
                books.putIfAbsent(id, BookReference("yandex",id,title,names,cover,kind,"https://books.yandex.ru/$path/$uid",
                    itemCount=itemCount,publisher=publisherName(book),translators=personNames(book.optJSONArray("translators")),
                    narrators=if(kind=="AudioBook") personNames(entry.optJSONArray("narrators")) else emptyList(),
                    metadata=catalogMetadata(book,entry,kind),
                    personCredits=credits(authors,PersonRole.AUTHOR)+
                        if(kind=="AudioBook") credits(entry.optJSONArray("narrators"),PersonRole.NARRATOR) else emptySet()))
            }
            val cursor = (result.opt("cursor") as? String)?.takeIf { it.isNotBlank() && it.length <= 4096 }
            return SearchPage(books.values.toList(), cursor)
        }

        private fun libraryLogin(root: JSONObject): String {
            val login=root.optJSONObject("user")?.opt("login") as? String ?: throw CatalogFailure("invalid")
            if(!login.matches(Regex("[A-Za-z0-9_.-]{1,160}")) || login in setOf(".",".."))
                throw CatalogFailure("invalid")
            return login
        }
        /** Observed legacy sync format. Card UUID is not a catalog resource UUID.
         * Hidden cards are excluded; progress scale and completeness are unverified. */
        fun normalizeSyncLibrary(root: JSONObject,view: AccountLibraryView): AccountLibraryPage {
            val (resource,key,kind)=when(view) {
                AccountLibraryView.AUDIO -> Triple("audio_cards","audiobook",BookKind.AUDIO)
                AccountLibraryView.COMIC -> Triple("comic_cards","comicbook",BookKind.COMIC)
                else -> throw CatalogFailure("invalid")
            }
            if((root.has("error") && !root.isNull("error")) ||
                (root.has("errors") && !root.isNull("errors") && root.optJSONArray("errors")?.length()!=0))
                throw CatalogFailure("invalid")
            val rows=root.optJSONArray(resource) ?: throw CatalogFailure("invalid")
            val cardIds=mutableSetOf<String>()
            val bookIds=mutableSetOf<String>()
            val items=mutableListOf<BookReference>()
            val states=if(view==AccountLibraryView.AUDIO) setOf("listening","pending","finished")
                else setOf("reading","pending","finished")
            for(i in 0 until rows.length()) {
                val row=rows.optJSONObject(i) ?: throw CatalogFailure("invalid")
                val cardId=row.opt("uuid") as? String ?: throw CatalogFailure("invalid")
                val hidden=row.opt("hidden") as? Boolean ?: throw CatalogFailure("invalid")
                if(!validId(cardId) || !cardIds.add(cardId)) throw CatalogFailure("invalid")
                if(hidden) continue
                val book=row.optJSONObject(key) ?: throw CatalogFailure("invalid")
                val uid=book.opt("uuid") as? String ?: throw CatalogFailure("invalid")
                val title=(book.opt("title") as? String)?.let(::clean) ?: throw CatalogFailure("invalid")
                val state=row.opt("state") as? String
                if(!validId(uid) || !bookIds.add(uid) || title.isBlank() || state !in states)
                    throw CatalogFailure("invalid")
                val item=normalizeSeriesItem(JSONObject().put("resource_type",key).put("resource",book),i+1)
                    ?.copy(position=null) ?: throw CatalogFailure("invalid")
                if(item.kind!=kind) throw CatalogFailure("invalid")
                items.add(item)
            }
            return AccountLibraryPage(items,limited=true)
        }
        fun normalizeRestLibrary(root: JSONObject,view: AccountLibraryView,page: Int,perPage: Int): AccountLibraryPage {
            if(page !in 1 until Int.MAX_VALUE || perPage !in 1..20 ||
                view !in setOf(AccountLibraryView.TEXT,AccountLibraryView.ADDED_TEXT,AccountLibraryView.FINISHED_TEXT))
                throw CatalogFailure("invalid")
            if((root.has("error") && !root.isNull("error")) ||
                (root.has("errors") && !root.isNull("errors") && root.optJSONArray("errors")?.length()!=0))
                throw CatalogFailure("invalid")
            val rows=root.optJSONArray("books") ?: throw CatalogFailure("invalid")
            if(rows.length()>perPage) throw CatalogFailure("invalid")
            val items=linkedMapOf<String,BookReference>()
            val states=when(view) {
                AccountLibraryView.ADDED_TEXT -> setOf("reading","pending")
                AccountLibraryView.FINISHED_TEXT -> setOf("finished")
                else -> setOf("reading","pending","finished")
            }
            for(i in 0 until rows.length()) {
                val row=rows.optJSONObject(i) ?: throw CatalogFailure("invalid")
                val uid=row.opt("uuid") as? String ?: throw CatalogFailure("invalid")
                val title=(row.opt("title") as? String)?.let(::clean) ?: throw CatalogFailure("invalid")
                val state=row.optJSONObject("library_card")?.opt("state") as? String
                if(!validId(uid) || title.isBlank() || row.opt("source_type")!="html" || state !in states)
                    throw CatalogFailure("invalid")
                val book=normalizeSeriesItem(JSONObject().put("resource_type","book").put("resource",row),i+1)
                    ?.copy(position=null) ?: throw CatalogFailure("invalid")
                if(items.putIfAbsent(book.id,book)!=null) throw CatalogFailure("invalid")
            }
            return AccountLibraryPage(items.values.toList(),if(rows.length()==perPage) (page+1).toString() else null)
        }
        /** Categorize errors using fixed output codes, not arbitrary server messages. */
        fun libraryGraphqlError(root: JSONObject): String? {
            val errors=root.optJSONArray("errors") ?: return null
            if(errors.length()==0) return null
            val categories=mutableSetOf<String>()
            for(i in 0 until minOf(errors.length(),20)) {
                val error=errors.optJSONObject(i) ?: continue
                val code=error.optJSONObject("extensions")?.opt("code") as? String
                val message=(error.opt("message") as? String).orEmpty().take(1000)
                categories.add(when {
                    code in setOf("UNAUTHENTICATED","UNAUTHORIZED","AUTHENTICATION_ERROR") -> "library_graphql_auth"
                    code in setOf("FORBIDDEN","PERMISSION_DENIED","ACCESS_DENIED") -> "library_graphql_denied"
                    code in setOf("GRAPHQL_VALIDATION_FAILED","GRAPHQL_PARSE_FAILED","BAD_USER_INPUT") ||
                        message.startsWith("Cannot query field ") || message.startsWith("Unknown argument ") ||
                        message.startsWith("Unknown type ") -> "library_graphql_schema"
                    message.equals("Whitelist: query not found",ignoreCase=true) -> "library_graphql_unsupported"
                    else -> "library_graphql_error"
                })
            }
            return listOf("library_graphql_auth","library_graphql_denied","library_graphql_schema","library_graphql_unsupported")
                .firstOrNull { it in categories } ?: "library_graphql_error"
        }
        fun normalizeLibrary(root: JSONObject,login: String,view: AccountLibraryView,
            requestedCursor: String?): AccountLibraryPage {
            libraryGraphqlError(root)?.let { throw CatalogFailure(it) }
            val user=root.optJSONObject("data")?.optJSONObject("user") ?: throw CatalogFailure("invalid")
            if(user.opt("login")!=login) throw CatalogFailure("auth")
            val page=user.optJSONObject("library")?.optJSONObject("books") ?: throw CatalogFailure("invalid")
            val rows=page.optJSONArray("page") ?: throw CatalogFailure("invalid")
            if(rows.length()>20 || !page.has("cursor")) throw CatalogFailure("invalid")
            val next=when(val value=page.opt("cursor")) {
                is String -> if(value.isEmpty()) null else value.takeIf {
                    it.isNotBlank() && it.length<=4096 && it.none { ch -> ch.isISOControl() } &&
                        it!=requestedCursor
                } ?: throw CatalogFailure("invalid")
                else -> throw CatalogFailure("invalid")
            }
            val requiredKind=when(view) {
                AccountLibraryView.ADDED_TEXT,AccountLibraryView.FINISHED_TEXT,AccountLibraryView.TEXT -> BookKind.TEXT
                AccountLibraryView.AUDIO -> BookKind.AUDIO
                AccountLibraryView.COMIC -> BookKind.COMIC
                AccountLibraryView.OPENED -> null
                AccountLibraryView.SERIES -> throw CatalogFailure("invalid")
            }
            for(i in 0 until rows.length()) {
                val kind=rows.optJSONObject(i)?.optString("__typename") ?: throw CatalogFailure("invalid")
                if(!BookKind.downloadable(kind) || (requiredKind!=null && kind!=requiredKind))
                    throw CatalogFailure("invalid")
            }
            // Reuse the normal GraphQL metadata parser. Availability and progress
            // are not export grants and do not alter the existing download policy.
            val result=normalize(JSONObject().put("data",JSONObject().put("search",
                JSONObject().put("page",rows).put("cursor",next ?: ""))))
            if(result.books.size!=rows.length() || (rows.length()==0 && next!=null))
                throw CatalogFailure("invalid")
            return AccountLibraryPage(result.books,next)
        }
        fun normalizeFollowedSeries(root: JSONObject): AccountLibraryPage {
            val rows=root.optJSONArray("series") ?: throw CatalogFailure("invalid")
            if(rows.length()>20) throw CatalogFailure("invalid")
            val items=linkedMapOf<String,BookReference>()
            for(i in 0 until rows.length()) {
                val row=rows.optJSONObject(i) ?: throw CatalogFailure("invalid")
                val uid=row.opt("uuid") as? String ?: throw CatalogFailure("invalid")
                val title=(row.opt("title") as? String)?.let(::clean) ?: throw CatalogFailure("invalid")
                if(!validId(uid) || title.isBlank() || row.opt("following")!=true)
                    throw CatalogFailure("invalid")
                val authors=row.optJSONArray("authors")
                val cover=row.optJSONObject("cover")
                val url=listOf("large","small").firstNotNullOfOrNull {
                    (cover?.opt(it) as? String)?.let(::publicCover)
                }
                val id="Series:"+uid
                if(items.putIfAbsent(id,BookReference("yandex",id,title,personNames(authors),url,
                    BookKind.SERIES,"https://books.yandex.ru/series/"+uid,
                    itemCount=(row.opt("parts_count") as? Int)?.takeIf { it>=0 },
                    personCredits=credits(authors,PersonRole.AUTHOR),
                    metadata=BookMetadata(annotation=displayAnnotation(row.opt("description")))))!=null)
                    throw CatalogFailure("invalid")
            }
            // Only page 1 was captured; do not claim a complete series collection.
            return AccountLibraryPage(items.values.toList(),limited=true)
        }
        // Minimal read-only selection of fields observed in the browser HAR.
        // Search document adapted from stepan163s/yandex-book-api (MIT).
        // Original notice bundled in assets/licenses/yandex-book-api.txt.
        private val QUERY = """
query Search(${'$'}query: SearchParamsInput!) {
    search(query: ${'$'}query) {
        page {
            __typename
            ...searchSnippetAudioBookFragment
            ...searchSnippetTextBookFragment
            ...searchSnippetComicBookFragment
            ...searchSnippetTextSerialFragment
            ...bookshelfFragment
            ...personFragment
            ...publisherFragment
            ...seriesFragment
            ...topicFragment
            ...userFragment
        }
        cursor
        rankedFilter { filterType }
        misspell { correctedText correctionType }
    }
}
fragment coverFragment on Cover { url ratio backgroundColorHex }
fragment personFragment on Person { avatar { __typename ...coverFragment } name uuid worksCount roles }
fragment bookFragment on Book { annotation name cover { __typename ...coverFragment } uuid authors { __typename ...personFragment } ageRestriction editorAnnotation }
fragment publisherFragment on Publisher { avatar { __typename ...coverFragment } name uuid worksCount }
fragment publisherBookFragment on Book { publisher { __typename ...publisherFragment } }
fragment translatorsBookFragment on Book { translators { __typename ...personFragment } }
fragment topicsBookFragment on Book { topics { name totalBook uuid } }
fragment subscriptionLevelsFragment on Book { subscriptionLevels }
fragment snippetBookFragment on Book { __typename ...bookFragment ...publisherBookFragment ...translatorsBookFragment ...topicsBookFragment ...subscriptionLevelsFragment }
fragment bookTagFragment on Tag { name value }
fragment narratorsAudioBookFragment on AudioBook { narrators { __typename ...personFragment } }
fragment progressFragment on Progress { finished inLibrary progress isPublic }
fragment progressAudioBookFragment on AudioBook { progress { __typename ...progressFragment } }
fragment listenersCountAudioBookFragment on AudioBook { listenersCount }
fragment searchSnippetAudioBookFragment on AudioBook { __typename book { __typename ...snippetBookFragment tags { __typename ...bookTagFragment } } ...narratorsAudioBookFragment ...progressAudioBookFragment ...listenersCountAudioBookFragment }
fragment progressTextBookFragment on TextBook { progress { __typename ...progressFragment } }
fragment readersCountTextBookFragment on TextBook { readersCount }
fragment searchSnippetTextBookFragment on TextBook { __typename book { __typename ...snippetBookFragment tags { __typename ...bookTagFragment } } ...progressTextBookFragment ...readersCountTextBookFragment }
fragment progressComicBookFragment on ComicBook { progress { __typename ...progressFragment } }
fragment readersCountComicBookFragment on ComicBook { readersCount }
fragment searchSnippetComicBookFragment on ComicBook { __typename book { __typename ...snippetBookFragment tags { __typename ...bookTagFragment } } ...progressComicBookFragment ...readersCountComicBookFragment }
fragment textSerialFragment on TextSerial { book { __typename ...bookFragment } }
fragment episodesTextSerialFragment on TextSerial { episodes { total } }
fragment readersCountTextSerialFragment on TextSerial { readersCount }
fragment searchSnippetTextSerialFragment on TextSerial { __typename book { __typename ...snippetBookFragment tags { __typename ...bookTagFragment } } ...textSerialFragment ...episodesTextSerialFragment ...readersCountTextSerialFragment }
fragment userFragment on User { avatar { __typename ...coverFragment } name uuid followersCount login }
fragment bookshelfFragment on Bookshelf { cover { __typename ...coverFragment } name uuid user { __typename ...userFragment } posts { total } followersCount description }
fragment seriesFragment on Series { authors { __typename ...personFragment } cover { __typename ...coverFragment } name uuid items { followersCount total } }
fragment topicFragment on Topic { name slug totalBook uuid parent { name slug totalBook uuid } }
"""
    }
}
