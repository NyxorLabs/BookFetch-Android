package ru.nyxor.bookfetch

import java.net.URI
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

/** Ordinary source-provided archives, including public HTTPS media origins.
 * No reconstruction of reader pages or guessed URLs. Account credentials are
 * confined to the API and the exact authenticated comic archive origin. */
internal object YandexComicExport {
    private const val HOST = AudioExport.API_HOST
    private const val COMIC_CDN = "comicbook.bookmate.ru"

    private fun guard(obj: JSONObject) {
        AudioExport.checkAccess(obj)
        val export=obj.optJSONObject("export")
        if(obj.has("export") && !obj.isNull("export") && export==null)
            throw EpubFailure("cbz_metadata_invalid")
        export?.let(AudioExport::checkAccess)
    }

    fun requireReadable(root: JSONObject, uid: String) {
        if(!uid.matches(Regex("[A-Za-z0-9_-]{1,160}"))) throw EpubFailure("cbz_metadata_invalid")
        val comic=root.optJSONObject("comicbook") ?: root
        guard(root)
        guard(comic)
        if(comic.opt("can_be_read")!=true) throw EpubFailure("denied")
        if(comic.has("uuid") && comic.opt("uuid")!=uid) throw EpubFailure("cbz_metadata_invalid")
    }

    private fun parse(raw: String): HttpUrl {
        if(raw.length !in 1..8192 || raw.any { it.code<=32 || it.code>=127 || it=='\\' })
            throw EpubFailure("cbz_origin")
        val uri=try { URI(raw) } catch(_: Exception) { throw EpubFailure("cbz_origin") }
        val url=raw.toHttpUrlOrNull() ?: throw EpubFailure("cbz_origin")
        if(!raw.startsWith("https://",true) || !uri.scheme.equals("https",true) ||
            uri.host.isNullOrBlank() || !uri.host.equals(url.host,true) || uri.rawUserInfo!=null ||
            uri.rawFragment!=null || uri.port !in setOf(-1,443) ||
            !url.isHttps || url.port!=443 || url.username.isNotEmpty() ||
            url.password.isNotEmpty() || url.fragment!=null || url.host.endsWith(".") ||
            !url.host.contains('.') || url.host.matches(Regex("[0-9.]+")))
            throw EpubFailure("cbz_origin")
        return url
    }

    /** As with audio, prefer a specifically allowed original-file export. */
    fun directArchive(resource: JSONObject, uid: String): String? {
        requireReadable(resource,uid)
        val exports=listOfNotNull(resource.optJSONObject("export"),
            resource.optJSONObject("comicbook")?.optJSONObject("export"))
        val links=exports.filter { it.opt("allowed")==true && it.has("url") }.map {
            (it.opt("url") as? String)?.takeIf(String::isNotBlank)
                ?: throw EpubFailure("cbz_metadata_invalid")
        }.distinct()
        if(links.size>1) throw EpubFailure("cbz_metadata_invalid")
        val raw=links.singleOrNull() ?: return null
        if(exports.any { it.has("url") && it.opt("url")!=raw })
            throw EpubFailure("cbz_metadata_invalid")
        parse(raw)
        return raw
    }

    fun archiveUrl(resource: JSONObject, metadata: JSONObject, uid: String): String {
        requireReadable(resource,uid)
        guard(metadata)
        val uris=metadata.optJSONObject("uris")
        val raw=(uris?.opt("zip") as? String)?.takeIf(String::isNotBlank)
            ?: throw EpubFailure("cbz_no_archive")
        for(obj in listOf(resource,resource.optJSONObject("comicbook"),metadata)) {
            val export=obj?.optJSONObject("export")
            if(export?.has("url")==true && export.opt("url")!=raw)
                throw EpubFailure("cbz_metadata_invalid")
        }
        parse(raw)
        return raw
    }

    fun usesAuthenticatedCdn(raw: String): Boolean = parse(raw).host==COMIC_CDN

    /**
     * Only used for a source-explicit export (allowed=true and a matching URL).
     * Follow normal HTTPS redirects, not authentication challenges or denials.
     * Never forward credentials across origins or a range to a new representation.
     * The caller uses the DNS-filtered, TLS-verifying archive client.
     */
    fun followArchiveRedirects(initial: Request, proceed: (Request) -> Response): Response {
        var request=initial
        val visited=mutableSetOf(initial.url)
        var hops=0
        while(true) {
            val response=proceed(request)
            if(response.code !in setOf(301,302,303,307,308)) return response
            // Authenticated comic CDN is direct-only, even for an explicit export.
            if(request.url.host==COMIC_CDN) { response.close(); throw EpubFailure("cbz_redirect") }
            try {
                if(hops>=3) throw EpubFailure("cbz_redirect")
                val location=response.header("Location") ?: throw EpubFailure("cbz_redirect")
                if(location.length !in 1..8192 || location.any { it.code<=32 || it.code>=127 || it=='\\' })
                    throw EpubFailure("cbz_redirect")
                val next=try { parse(URI(request.url.toString()).resolve(URI(location)).toString()) }
                    catch(_: Exception) { throw EpubFailure("cbz_redirect") }
                if(!visited.add(next)) throw EpubFailure("cbz_redirect")
                // No return from an uncredentialed media origin to the account API.
                if((request.url.host!=HOST && next.host==HOST) || next.host==COMIC_CDN)
                    throw EpubFailure("cbz_redirect")
                request=request.newBuilder().url(next)
                    .removeHeader("Range").removeHeader("If-Range")
                    .removeHeader("Cookie").removeHeader("Authorization")
                    .apply { if(next.host!=request.url.host) removeHeader("auth-token") }
                    .build()
                hops++
            } finally { response.close() }
        }
    }

    /** Called only with a source-provided URL, after access and protection checks. */
    fun archiveRequest(raw: String, token: String, exportAuthorized: Boolean = false): Request {
        val url=parse(raw)
        if(url.host==COMIC_CDN && !exportAuthorized) throw EpubFailure("consent")
        return Request.Builder().url(url)
            .header("User-Agent","BookFetch-Android/1")
            .header("Accept-Encoding","identity")
            .header("Accept","application/vnd.comicbook+zip, application/zip, application/octet-stream")
            .apply { if(url.host==HOST || url.host==COMIC_CDN) header("auth-token",token) }.build()
    }
}
