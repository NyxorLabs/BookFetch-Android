package ru.nyxor.bookfetch

import java.net.URI
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** The server's ordinary archive contract. No reader pages, cache or DRM path. */
internal object YandexComicExport {
    private const val HOST = "api.bookmate.yandex.net"

    private fun guard(obj: JSONObject) {
        if(obj.opt("can_be_read")==false || obj.opt("can_be_downloaded")==false)
            throw EpubFailure("denied")
        if(obj.opt("encrypted")==true || obj.opt("drm")==true) throw EpubFailure("protected")
        val export=obj.optJSONObject("export")
        if(obj.has("export") && !obj.isNull("export") && export==null)
            throw EpubFailure("cbz_unavailable")
        if(export?.opt("allowed")==false) throw EpubFailure("denied")
        if(export?.opt("encrypted")==true || export?.opt("drm")==true) throw EpubFailure("protected")
    }

    fun requireReadable(root: JSONObject, uid: String) {
        if(!uid.matches(Regex("[A-Za-z0-9_-]{1,160}"))) throw EpubFailure("cbz_unavailable")
        val comic=root.optJSONObject("comicbook") ?: root
        guard(root)
        guard(comic)
        if(comic.opt("can_be_read")!=true) throw EpubFailure("denied")
        if(comic.has("uuid") && comic.opt("uuid")!=uid) throw EpubFailure("cbz_unavailable")
    }

    fun archiveUrl(resource: JSONObject, metadata: JSONObject, uid: String): String {
        requireReadable(resource,uid)
        guard(metadata)
        val raw=(metadata.optJSONObject("uris")?.opt("zip") as? String)
            ?.takeIf { it.length in 1..4096 && it.all { c -> c.code in 33..126 } }
            ?: throw EpubFailure("cbz_unavailable")
        val uri=try { URI(raw) } catch(_: Exception) { throw EpubFailure("cbz_unavailable") }
        val url=raw.toHttpUrlOrNull() ?: throw EpubFailure("cbz_unavailable")
        if(uri.scheme!="https" || uri.host!=HOST || uri.rawUserInfo!=null || uri.rawFragment!=null ||
            uri.port !in setOf(-1,443) || !url.isHttps || url.host!=HOST || url.port!=443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment!=null)
            throw EpubFailure("cbz_unavailable")
        for(obj in listOf(resource,resource.optJSONObject("comicbook"),metadata)) {
            val export=obj?.optJSONObject("export")
            if(export?.has("url")==true && export.opt("url")!=raw)
                throw EpubFailure("cbz_unavailable")
        }
        return raw
    }
}
