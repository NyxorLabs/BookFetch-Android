package ru.nyxor.bookfetch.provider.litres

import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.SearchPage
import ru.nyxor.bookfetch.provider.SeriesContents
import ru.nyxor.bookfetch.provider.SearchRequest
import ru.nyxor.bookfetch.provider.SearchResponse
import ru.nyxor.bookfetch.provider.EbookFormat
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Native Foundation API session, distinct from legacy CataLit and WebView sessions.
 * Do not log, expose in UI, or serialize outside encrypted app-private storage.
 */
internal class FoundationSession(
    val appId: String,
    val sid: String,
    val supersid: String,
    val accountId: Long,
    val cookies: List<Cookie>
)

internal sealed interface FoundationAuthResult {
    class Verified(val session: FoundationSession) : FoundationAuthResult
    data object ConfigurationRequired : FoundationAuthResult
    data object InvalidInput : FoundationAuthResult
    data class Rejected(val status: Int) : FoundationAuthResult
    data object ChallengeRequired : FoundationAuthResult
    data object InvalidResponse : FoundationAuthResult
    data object TransportFailure : FoundationAuthResult
}

/** Synchronous, isolated transport. Call on Dispatchers.IO.
 * appId must be assigned to this application by LitRes.
 */
internal class LitresFoundationAuth(
    private val appId: String,
    private val execute: (Request) -> Response = defaultTransport()
) {
    private enum class Endpoint(val url: HttpUrl) {
        HOME("https://www.litres.ru/".toHttpUrl()),
        GUEST("https://api.litres.ru/foundation/api/auth/socials".toHttpUrl()),
        AVAILABLE("https://api.litres.ru/foundation/api/auth/login-available".toHttpUrl()),
        LOGIN("https://api.litres.ru/foundation/api/auth/login".toHttpUrl()),
        PROFILE("https://api.litres.ru/foundation/api/users/me".toHttpUrl()),
        LIBRARY("https://api.litres.ru/foundation/api/users/me/arts".toHttpUrl()),
        IN_PROGRESS("https://api.litres.ru/foundation/api/users/me/arts/in-progress".toHttpUrl()),
        SEARCH("https://api.litres.ru/foundation/api/search".toHttpUrl()),
        EBOOK_ART("https://api.litres.ru/foundation/api/arts".toHttpUrl()),
        EBOOK_GROUPED("https://api.litres.ru/foundation/api/arts".toHttpUrl()),
        EBOOK_LINK("https://api.litres.ru/foundation/api/arts/files".toHttpUrl()),
        SERIES_DETAIL("https://api.litres.ru/foundation/api/series".toHttpUrl()),
        SERIES_FACETS("https://api.litres.ru/foundation/api/series".toHttpUrl()),
        SERIES_AROUND("https://api.litres.ru/foundation/api/arts".toHttpUrl())
    }

    private class State {
        var sid = ""
        var supersid = ""
        val cookies = mutableListOf<Cookie>()

        fun receive(url: HttpUrl, response: Response) {
            for (cookie in Cookie.parseAll(url, response.headers)) {
                if (cookie.domain !in allowedDomains) continue
                cookies.removeAll {
                    it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path
                }
                if (cookie.expiresAt > System.currentTimeMillis()) cookies.add(cookie)
            }
        }

        fun cookiesFor(url: HttpUrl): List<Cookie> =
            cookies.filter { it.expiresAt > System.currentTimeMillis() && it.matches(url) }
                .sortedByDescending { it.path.length }
    }

    private class ProtocolError(val result: FoundationAuthResult) : Exception()

    private fun validAppId() = appId.matches(Regex("[1-9][0-9]{0,17}"))

    // Independent guest state, never populated from the authenticated account.
    private var guestSearchState: State? = null

    /** First page matches the verified Linux request. Subsequent offsets are server-provided.
     * Call from an IO dispatcher; serialize access to guest cookies and rotating SID.
     */
    @Synchronized fun search(query: String, offset: Int): SearchPage =
        searchPage(query, offset, listOf("types" to "text_book", "types" to "audiobook")) {
            FoundationSearchProtocol.normalize(it, offset)
        }

    @Synchronized fun search(request: SearchRequest, offset: Int): SearchResponse =
        searchPage(request.query, offset, FoundationSearchProtocol.parameters(request)) {
            FoundationSearchProtocol.normalizeUnified(it, offset, request)
        }

    private fun <T> searchPage(query: String, offset: Int, options: List<Pair<String,String>>,
        normalize: (JSONObject) -> T): T {
        if (!validAppId()) throw CatalogFailure("auth")
        if (query.trim().length !in 3..200 || offset < 0) throw CatalogFailure("invalid")
        return try {
            val state = guestState()
            val params = (listOf("q" to query.trim()) + options).toMutableList()
            if (offset > 0) params.add("offset" to offset.toString())
            normalize(apiPayload(request(state, Endpoint.SEARCH, query = params)))
        } catch (e: ProtocolError) {
            val code = when (val reason = e.result) {
                is FoundationAuthResult.Rejected -> when (reason.status) {
                    429 -> "rate"
                    401, 403 -> "auth"
                    else -> "unavailable"
                }
                FoundationAuthResult.ChallengeRequired -> "auth"
                else -> "invalid"
            }
            // No fallback, automatic reauthorization or replay after refusal.
            throw CatalogFailure(code)
        } catch (e: CatalogFailure) {
            throw e
        } catch (_: IOException) {
            throw CatalogFailure("network")
        } catch (_: JSONException) {
            throw CatalogFailure("invalid")
        } catch (_: IllegalArgumentException) {
            throw CatalogFailure("invalid")
        }
    }

    private fun guestState(): State = guestSearchState ?: State().also { fresh ->
                request(fresh, Endpoint.HOME)
                fresh.supersid = fresh.cookiesFor(Endpoint.HOME.url)
                    .firstOrNull { it.name == "supersid" }?.value ?: invalid()
                if (!headerValue(fresh.supersid)) invalid()
                request(fresh, Endpoint.GUEST)
                if (!headerValue(fresh.sid)) invalid()
                guestSearchState = fresh
            }

    /** Public catalog only. Continuation stays on the same facets endpoint. */
    @Synchronized fun seriesById(seriesId: String,offset: Int=0): SeriesContents {
        if (!validAppId()) throw CatalogFailure("auth")
        if (!seriesId.matches(Regex("[1-9][0-9]{0,17}")) ||
            offset<0 || offset%FoundationSeriesProtocol.PAGE_SIZE!=0) throw CatalogFailure("invalid")
        return try {
            val state=guestState()
            val detail=data(request(state,Endpoint.SERIES_DETAIL,segments=listOf(seriesId)))
            val raw=detail.opt("id")
            require((raw is Int || raw is Long) && raw.toString()==seriesId)
            val payload=apiPayload(request(state,Endpoint.SERIES_FACETS,
                segments=listOf(seriesId,"arts","facets"),
                query=listOf("is_for_pda" to "false","limit" to FoundationSeriesProtocol.PAGE_SIZE.toString(),
                    "o" to "order_in_series_asc","offset" to offset.toString(),"show_unavailable" to "true")))
            FoundationSeriesProtocol.normalizeFacets(detail,payload,seriesId,offset)
        } catch(e: ProtocolError) {
            throw CatalogFailure(when(val reason=e.result) {
                is FoundationAuthResult.Rejected -> when(reason.status) {
                    401,403 -> "auth"
                    429 -> "rate"
                    in 500..599 -> "network"
                    else -> "unavailable"
                }
                FoundationAuthResult.ChallengeRequired -> "auth"
                else -> "invalid"
            })
        } catch(e: CatalogFailure) { throw e }
        catch(_: IOException) { throw CatalogFailure("network") }
        catch(_: JSONException) { throw CatalogFailure("invalid") }
        catch(_: IllegalArgumentException) { throw CatalogFailure("invalid") }
    }

    fun login(login: String, password: String): FoundationAuthResult {
        if (!validAppId()) return FoundationAuthResult.ConfigurationRequired
        if (login.isBlank() || password.isEmpty()) return FoundationAuthResult.InvalidInput
        return guarded {
            val state = State()
            request(state, Endpoint.HOME)
            state.supersid = state.cookiesFor(Endpoint.HOME.url)
                .firstOrNull { it.name == "supersid" }?.value ?: invalid()
            if (!headerValue(state.supersid)) invalid()

            request(state, Endpoint.GUEST)
            if (!headerValue(state.sid)) invalid()
            val available = data(request(state, Endpoint.AVAILABLE, JSONObject().put("login", login)))
            if (available.opt("available") != false) invalid()
            val result = data(request(state, Endpoint.LOGIN,
                JSONObject().put("login", login).put("password", password)))
            state.sid = result.opt("sid") as? String ?: invalid()
            if (!headerValue(state.sid)) invalid()
            val uid = profile(state)
            verified(state, uid)
        }
    }

    /** Restore a session obtained by this adapter; never submit a password. */
    fun restore(session: FoundationSession): FoundationAuthResult {
        if (!validAppId()) return FoundationAuthResult.ConfigurationRequired
        if (session.appId != appId || session.accountId <= 0 ||
            !headerValue(session.sid) || !headerValue(session.supersid))
            return FoundationAuthResult.InvalidInput
        return guarded {
            val state = State()
            state.sid = session.sid
            state.supersid = session.supersid
            state.cookies.addAll(session.cookies.filter {
                it.domain in allowedDomains && it.expiresAt > System.currentTimeMillis()
            })
            val uid = profile(state)
            if (uid != session.accountId) invalid()
            verified(state, uid)
        }
    }

    /** Read the first page of each personal collection using a verified account session.
     * A non-null next_page marks an incomplete collection; never follow an arbitrary URL.
     */
    fun library(session: FoundationSession, query: FoundationLibraryQuery): FoundationLibraryResult {
        if (!validAppId()) return FoundationLibraryResult.Refused(FoundationAuthResult.ConfigurationRequired)
        if (session.appId != appId || session.accountId <= 0 ||
            !headerValue(session.sid) || !headerValue(session.supersid))
            return FoundationLibraryResult.Refused(FoundationAuthResult.InvalidInput)
        return try {
            val state = State()
            state.sid = session.sid
            state.supersid = session.supersid
            state.cookies.addAll(session.cookies.filter {
                it.domain in allowedDomains && it.expiresAt > System.currentTimeMillis()
            })
            if (profile(state) != session.accountId) invalid()
            val progress = FoundationLibraryProtocol.normalize(apiPayload(request(state, Endpoint.IN_PROGRESS,
                query = listOf("art_groups" to query.artGroups, "limit" to query.inProgressLimit.toString()))))
            val owned = FoundationLibraryProtocol.normalize(apiPayload(request(state, Endpoint.LIBRARY,
                query = listOf("limit" to query.libraryLimit.toString()))))
            FoundationLibraryResult.Loaded(verified(state, session.accountId).session,
                FoundationLibrary(progress, owned))
        } catch (e: ProtocolError) {
            FoundationLibraryResult.Refused(e.result)
        } catch (_: IOException) {
            FoundationLibraryResult.Refused(FoundationAuthResult.TransportFailure)
        } catch (_: JSONException) {
            FoundationLibraryResult.Refused(FoundationAuthResult.InvalidResponse)
        } catch (_: IllegalArgumentException) {
            FoundationLibraryResult.Refused(FoundationAuthResult.InvalidResponse)
        }
    }

    /** Fresh profile and purchased edition validation for both discovery and transfer.
     * Only the official grouped-files and export-link endpoints are used.
     */
    fun ebookExport(session: FoundationSession, bookId: String, selected: EbookFormat?): FoundationEbookResult {
        FoundationEbookExport.requireId(bookId)
        if (!validAppId() || session.appId != appId || session.accountId <= 0 ||
            !headerValue(session.sid) || !headerValue(session.supersid))
            throw CatalogFailure("auth")
        var phase = "profile"
        return try {
            val state = State()
            state.sid = session.sid
            state.supersid = session.supersid
            state.cookies.addAll(session.cookies.filter {
                it.domain in allowedDomains && it.expiresAt > System.currentTimeMillis()
            })
            if (profile(state) != session.accountId) invalid()
            phase = "metadata"
            val art = data(request(state, Endpoint.EBOOK_ART, segments = listOf(bookId)))
            val pdf = art.opt("art_type") == 4
            if (selected == EbookFormat.PDF && !pdf) throw CatalogFailure("unavailable")
            if (pdf && selected != null && selected != EbookFormat.PDF) throw CatalogFailure("unavailable")
            val release = try {
                if (pdf) FoundationEbookExport.pdfCandidateRelease(art,bookId)
                else FoundationEbookExport.exportCandidateRelease(art,bookId)
            } catch (e: CatalogFailure) {
                if (e.code == "unavailable") throw CatalogFailure("ebook_local_access")
                throw e
            }
            phase = "formats"
            val grouped = apiPayload(request(state,Endpoint.EBOOK_GROUPED,segments=listOf(bookId,"files","grouped")))
            if (pdf) {
                val bytes = try { FoundationEbookExport.pdfBytes(grouped,release) }
                catch (e: CatalogFailure) {
                    if (e.code == "unavailable") throw CatalogFailure("ebook_local_format")
                    throw e
                }
                val url = selected?.let {
                    phase = "link"
                    FoundationEbookExport.pdfLink(data(request(state,Endpoint.EBOOK_LINK,
                        segments=listOf(release,"link"))),bookId,release)
                }
                return FoundationEbookResult(verified(state,session.accountId).session,
                    listOf(EbookFormat.PDF),url,selected,bytes,release)
            }
            val formats = FoundationEbookExport.formats(grouped,
                release,FoundationExportPermission.epubPending(art))
            val transferFormat = selected?.let { FoundationEbookExport.transferFormat(formats,it) }
            val link = transferFormat?.let {
                phase = "link"
                FoundationEbookExport.link(data(request(state,Endpoint.EBOOK_LINK,
                    query=listOf("extension" to it.id),segments=listOf(release,"link"))))
            }
            FoundationEbookResult(verified(state,session.accountId).session,
                FoundationEbookExport.outputFormats(formats),link,transferFormat)
        } catch (e: ProtocolError) {
            throw CatalogFailure(when(val reason=e.result) {
                is FoundationAuthResult.Rejected -> when(reason.status) {
                    401 -> "auth"
                    403 -> if (phase == "formats" || phase == "link") "ebook_source_denied" else "auth"
                    404 -> if (phase == "formats" || phase == "link") "ebook_source_unavailable" else "unavailable"
                    429 -> "rate"
                    in 500..599 -> "network"
                    else -> "unavailable"
                }
                FoundationAuthResult.ChallengeRequired -> "auth"
                else -> "invalid"
            })
        } catch (e: CatalogFailure) { throw e }
        catch (_: IOException) { throw CatalogFailure("network") }
        catch (_: JSONException) { throw CatalogFailure("invalid") }
        catch (_: IllegalArgumentException) { throw CatalogFailure("invalid") }
    }

    /** Discover original chapters or resolve one fresh official export link.
     * Revalidate account and candidate for each call. Refusal is terminal.
     */
    fun audioExport(session: FoundationSession, bookId: String, chapterId: String?,
        variant: String? = null, discover: Boolean = false): FoundationAudioResult {
        if (discover && (chapterId != null || variant != null)) throw CatalogFailure("invalid")
        FoundationEbookExport.requireId(bookId)
        chapterId?.let { FoundationEbookExport.requireId(it) }
        if (!validAppId() || session.appId != appId || session.accountId <= 0 ||
            !headerValue(session.sid) || !headerValue(session.supersid))
            throw CatalogFailure("auth")
        var phase = "audio_access_profile"
        return try {
            val state = State()
            state.sid = session.sid
            state.supersid = session.supersid
            state.cookies.addAll(session.cookies.filter {
                it.domain in allowedDomains && it.expiresAt > System.currentTimeMillis()
            })
            if (profile(state) != session.accountId) throw CatalogFailure("auth")
            phase = "audio_access_art"
            val art = data(request(state, Endpoint.EBOOK_ART, segments = listOf(bookId)))
            FoundationAudioDiagnostics.at("audio_access") {
                FoundationAudioExport.requireCandidate(art, bookId,
                    allowUntakenSubscription = BuildConfig.DEBUG && BuildConfig.LITRES_AUTH_QA)
            }
            phase = "audio_manifest"
            val grouped = FoundationAudioDiagnostics.at(phase) {
                apiPayload(request(state, Endpoint.EBOOK_GROUPED, segments = listOf(bookId, "files", "grouped")))
            }
            if (discover) {
                val variants = FoundationAudioDiagnostics.at(phase) { FoundationAudioExport.variants(grouped) }
                return FoundationAudioResult(verified(state, session.accountId).session, emptyList(),
                    variants = variants)
            }
            val chapters = FoundationAudioDiagnostics.at(phase) {
                FoundationAudioExport.chapters(grouped, true, variant)
            }
            val link = chapterId?.let { id ->
                phase = "audio_link"
                FoundationAudioDiagnostics.at(phase) {
                    val chapter = chapters.singleOrNull { it.id == id } ?: throw CatalogFailure("unavailable")
                    FoundationAudioExport.link(data(request(state, Endpoint.EBOOK_LINK,
                        segments = listOf(id, "link"))), bookId, chapter)
                }
            }
            FoundationAudioResult(verified(state, session.accountId).session, chapters, link,
                FoundationAudioExport.metadata(art, bookId))
        } catch (e: ProtocolError) {
            throw CatalogFailure(when(val reason=e.result) {
                is FoundationAuthResult.Rejected -> when(reason.status) {
                    401,403 -> "auth"
                    429 -> "rate"
                    in 500..599 -> "network"
                    else -> phase
                }
                FoundationAuthResult.ChallengeRequired -> "auth"
                else -> phase
            })
        } catch (e: CatalogFailure) { throw e }
        catch (_: IOException) { throw CatalogFailure("network") }
        catch (_: JSONException) { throw CatalogFailure(phase) }
        catch (_: IllegalArgumentException) { throw CatalogFailure(phase) }
    }

    /** Read-only catalog discovery, independent of export authorization. */
    fun seriesMemberships(session: FoundationSession, bookId: String): FoundationSeriesMembershipResult {
        FoundationEbookExport.requireId(bookId)
        if (!validAppId() || session.appId != appId || session.accountId <= 0 ||
            !headerValue(session.sid) || !headerValue(session.supersid))
            throw CatalogFailure("auth")
        return try {
            val state = State()
            state.sid = session.sid
            state.supersid = session.supersid
            state.cookies.addAll(session.cookies.filter {
                it.domain in allowedDomains && it.expiresAt > System.currentTimeMillis()
            })
            if (profile(state) != session.accountId) throw CatalogFailure("auth")
            val art = data(request(state,Endpoint.EBOOK_ART,segments=listOf(bookId)))
            val id=art.opt("id")
            if ((id !is Int && id !is Long) || id.toString() != bookId)
                throw CatalogFailure("invalid")
            FoundationSeriesMembershipResult(verified(state,session.accountId).session,
                FoundationSeriesProtocol.memberships(art))
        } catch (e: ProtocolError) {
            throw CatalogFailure(when(val reason=e.result) {
                is FoundationAuthResult.Rejected -> when(reason.status) {
                    401,403 -> "auth"
                    429 -> "rate"
                    in 500..599 -> "network"
                    else -> "unavailable"
                }
                FoundationAuthResult.ChallengeRequired -> "auth"
                else -> "invalid"
            })
        } catch (e: CatalogFailure) { throw e }
        catch (_: IOException) { throw CatalogFailure("network") }
        catch (_: JSONException) { throw CatalogFailure("invalid") }
        catch (_: IllegalArgumentException) { throw CatalogFailure("invalid") }
    }

    fun seriesForBook(session: FoundationSession, bookId: String, seriesId: String): FoundationSeriesResult {
        FoundationEbookExport.requireId(bookId)
        FoundationEbookExport.requireId(seriesId)
        if (!validAppId() || session.appId != appId || session.accountId <= 0 ||
            !headerValue(session.sid) || !headerValue(session.supersid))
            throw CatalogFailure("auth")
        return try {
            val state = State()
            state.sid = session.sid
            state.supersid = session.supersid
            state.cookies.addAll(session.cookies.filter {
                it.domain in allowedDomains && it.expiresAt > System.currentTimeMillis()
            })
            if (profile(state) != session.accountId) throw CatalogFailure("auth")
            val art = data(request(state,Endpoint.EBOOK_ART,segments=listOf(bookId)))
            if (art.opt("id").toString() != bookId ||
                FoundationSeriesProtocol.memberships(art).none { it.id == seriesId })
                throw CatalogFailure("unavailable")
            val detail = data(request(state,Endpoint.SERIES_DETAIL,segments=listOf(seriesId)))
            val payload = apiPayload(request(state,Endpoint.SERIES_AROUND,
                segments=listOf(bookId,"series","arts","around")))
            FoundationSeriesResult(verified(state,session.accountId).session,
                FoundationSeriesProtocol.normalize(detail,payload,seriesId))
        } catch (e: ProtocolError) {
            throw CatalogFailure(when(val reason=e.result) {
                is FoundationAuthResult.Rejected -> when(reason.status) {
                    401,403 -> "auth"
                    429 -> "rate"
                    in 500..599 -> "network"
                    else -> "unavailable"
                }
                FoundationAuthResult.ChallengeRequired -> "auth"
                else -> "invalid"
            })
        } catch (e: CatalogFailure) { throw e }
        catch (_: IOException) { throw CatalogFailure("network") }
        catch (_: JSONException) { throw CatalogFailure("invalid") }
        catch (_: IllegalArgumentException) { throw CatalogFailure("invalid") }
    }

    private fun profile(state: State): Long {
        val raw = data(request(state, Endpoint.PROFILE)).opt("id")
        val id = when (raw) {
            is Int -> raw.toLong()
            is Long -> raw
            else -> invalid()
        }
        if (id <= 0) invalid()
        return id
    }

    private fun verified(state: State, uid: Long) =
        FoundationAuthResult.Verified(FoundationSession(appId, state.sid, state.supersid,
            uid, state.cookies.filter { it.expiresAt > System.currentTimeMillis() }))

    private fun request(state: State, endpoint: Endpoint, payload: JSONObject? = null,
        query: List<Pair<String, String>> = emptyList(),
        segments: List<String> = emptyList()): String {
        val url = endpoint.url.newBuilder().apply {
            segments.forEach { addPathSegment(it) }
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val builder = Request.Builder().url(url)
            .header("User-Agent", "BookFetch-Android/1.0")
            .header("Accept-Language", "ru-RU,ru;q=0.9")
            .header("Accept", if (endpoint == Endpoint.HOME) "text/html,application/xhtml+xml"
                else "application/json")
        if (endpoint != Endpoint.HOME && endpoint != Endpoint.GUEST) {
            if (!headerValue(state.sid) || !headerValue(state.supersid)) invalid()
            builder.header("Accept", "application/json, text/plain, */*")
                .header("Content-Type", "application/json")
                .header("Session-Id", state.sid)
                .header("supersid", state.supersid)
                .header("app-id", appId)
        }
        if (endpoint == Endpoint.SEARCH || endpoint == Endpoint.SERIES_FACETS)
            builder.header("accept-version", "2")
        val cookies = state.cookiesFor(url)
        if (cookies.isNotEmpty())
            builder.header("Cookie", cookies.joinToString("; ") { it.name + "=" + it.value })
        if (payload != null) builder.post(payload.toString().toRequestBody(jsonType))
        else builder.get()
        return execute(builder.build()).use { response ->
            if (response.header("Captcha-Required") != null || response.header("MFA-Required") != null)
                throw ProtocolError(FoundationAuthResult.ChallengeRequired)
            if (response.code != 200)
                throw ProtocolError(FoundationAuthResult.Rejected(response.code))
            state.receive(url, response)
            if (endpoint != Endpoint.HOME) response.header("Request-Session-Id")?.let {
                if (!headerValue(it)) invalid()
                state.sid = it
            }
            val source = response.body?.source() ?: invalid()
            if (source.request(MAX_RESPONSE_BYTES + 1)) invalid()
            source.readUtf8()
        }
    }

    private fun data(raw: String): JSONObject =
        apiPayload(raw).optJSONObject("data") ?: invalid()

    private fun apiPayload(raw: String): JSONObject {
        val root = JSONObject(raw)
        val status = root.opt("status")
        if (status !is Int) invalid()
        if (status != 200) {
            if (status in 400..599) throw ProtocolError(FoundationAuthResult.Rejected(status))
            invalid()
        }
        if (!root.isNull("error")) invalid()
        return root.optJSONObject("payload") ?: invalid()
    }

    private inline fun guarded(block: () -> FoundationAuthResult): FoundationAuthResult =
        try { block() }
        catch (e: ProtocolError) { e.result }
        catch (_: IOException) { FoundationAuthResult.TransportFailure }
        catch (_: JSONException) { FoundationAuthResult.InvalidResponse }
        catch (_: IllegalArgumentException) { FoundationAuthResult.InvalidResponse }

    private fun invalid(): Nothing = throw ProtocolError(FoundationAuthResult.InvalidResponse)

    private companion object {
        val allowedDomains = setOf("www.litres.ru", "api.litres.ru", "litres.ru")
        val jsonType = "application/json; charset=utf-8".toMediaType()
        const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024
        fun headerValue(value: String) = value.length in 1..4096 &&
            value.all { it.code in 33..126 }
        fun defaultTransport(): (Request) -> Response {
            val http = OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .callTimeout(30, TimeUnit.SECONDS)
                .build()
            return { request -> http.newCall(request).execute() }
        }
    }
}
