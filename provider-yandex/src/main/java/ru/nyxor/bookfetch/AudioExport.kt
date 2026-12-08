package ru.nyxor.bookfetch

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.InetAddress
import java.util.Locale

data class AudioChapter(val number: Int, val title: String, val url: HttpUrl, val extension: String, val variant: String = "direct")
object AudioExport {
    const val API_HOST = "api.bookmate.yandex.net"
    const val MAX_CHAPTERS = AudioLimits.MAX_CHAPTERS
    const val MAX_CHAPTER_BYTES = AudioLimits.MAX_CHAPTER_BYTES
    const val MAX_SOURCE_BYTES = AudioLimits.MAX_SOURCE_BYTES

    fun checkAccess(obj: JSONObject) {
        if (obj.opt("drm") == true || obj.opt("encrypted") == true) throw EpubFailure("protected")
        if (listOf("allowed", "can_be_read", "can_be_listened", "can_be_downloaded").any { obj.opt(it) == false })
            throw EpubFailure("denied")
    }
    fun book(root: JSONObject, uid: String): JSONObject {
        val book = root.optJSONObject("audiobook") ?: root
        checkAccess(root)
        checkAccess(book)
        if (book.optString("uuid", uid) != uid ||
            (book.opt("can_be_read") != true && book.opt("can_be_listened") != true))
            throw EpubFailure("denied")
        book.optJSONObject("export")?.let(::checkAccess)
        return book
    }

    private fun chapter(number: Int, title: String, link: Any?, offline: Boolean = false, variant: String = "direct"): AudioChapter? {
        val raw = (link as? String)?.takeIf { it.isNotBlank() } ?: return null
        if (raw.length !in 1..8192 || raw.any { it.code <= 32 || it.code >= 127 || it == '\\' })
            throw EpubFailure("audio_origin")
        val url = raw.toHttpUrlOrNull() ?: throw EpubFailure("audio_origin")
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.fragment != null || !raw.startsWith("https://", true) || url.host.endsWith(".") ||
            !url.host.contains('.') || url.host.matches(Regex("[0-9.]+"))) throw EpubFailure("audio_origin")
        val ext = url.encodedPath.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in setOf("mp3","m4a")) return AudioChapter(number, title, url, ext, variant)
        // Compatibility with server BookFetch's provider-specific offline-file
        // convention. Never apply this to ordinary streaming or export URLs.
        if (offline && ext == "m3u8") {
            val file = url.newBuilder().encodedPath(url.encodedPath.dropLast(5) + ".m4a").build()
            return AudioChapter(number, title, file, "m4a", variant)
        }
        return null
    }

    private fun AudioQuality.tiers(): List<String> = if (this == AudioQuality.MIN) listOf("min_bit_rate", "max_bit_rate")
        else listOf("max_bit_rate", "min_bit_rate")

    /** Authorized export jobs: direct files or the source-provided offline convention. */
    fun chapters(book: JSONObject, playlist: JSONObject? = null, quality: AudioQuality = AudioQuality.MAX): List<AudioChapter> {
        checkAccess(book)
        val export = book.optJSONObject("export")
        export?.let(::checkAccess)
        val explicit = export?.opt("allowed") == true
        if (!explicit) playlist?.let(::checkAccess)
        val items = if (explicit) export?.optJSONArray("chapters") else playlist?.optJSONArray("tracks")
        if (items == null || items.length() !in 1..MAX_CHAPTERS) throw EpubFailure("audio_export_unavailable")
        val result = (0 until items.length()).map { i ->
            val item = items.optJSONObject(i) ?: throw EpubFailure("audio_incomplete")
            checkAccess(item)
            val n = item.opt("number")
            if (n !is Int || n !in 0..1000000) throw EpubFailure("audio_incomplete")
            val title = item.optString("title").take(300)
            if (explicit) {
                chapter(n, title, item.opt("url"), variant = "export") ?: throw EpubFailure("audio_export_unavailable")
            } else {
                val download = item.optJSONObject("download")
                download?.let(::checkAccess)
                val direct = if (download?.opt("allowed") == true) chapter(n, title, download.opt("url")) else null
                direct ?: run {
                    val offline = item.optJSONObject("offline") ?: throw EpubFailure("audio_export_unavailable")
                    checkAccess(offline)
                    // Source-supplied offline variants, not guessed chapters or
                    // arbitrary streaming URLs. Explicit denial always stops the job.
                    var chosen: AudioChapter? = null
                    for (tier in quality.tiers()) {
                        val variant = offline.optJSONObject(tier) ?: continue
                        checkAccess(variant)
                        val candidate = chapter(n, title, variant.opt("url"), offline = true, variant = tier)
                        if (candidate != null) {
                            chosen = candidate
                            break
                        }
                    }
                    chosen ?: throw EpubFailure("audio_export_unavailable")
                }
            }
        }.sortedBy { it.number }
        if (result.map { it.number }.distinct().size != result.size ||
            result.zipWithNext().any { (a,b) -> b.number != a.number + 1 })
            throw EpubFailure("audio_incomplete")
        return result
    }

    // Conservative public IPv4 only for remote media; no private, loopback,
    // multicast, documentation, CGNAT or reserved addresses. The DNS result is
    // handed directly to OkHttp, avoiding a second DNS lookup.
    fun publicAddress(address: InetAddress): Boolean {
        val b = address.address.map { it.toInt() and 255 }
        if (b.size != 4) return false
        val a = b[0]; val c = b[1]; val d = b[2]
        return a in 1..223 && a !in setOf(10,127) &&
            !(a == 100 && c in 64..127) && !(a == 169 && c == 254) &&
            !(a == 172 && c in 16..31) && !(a == 192 && c in setOf(0,168)) &&
            !(a == 192 && c == 88 && d == 99) && !(a == 198 && c in setOf(18,19)) &&
            !(a == 198 && c == 51 && d == 100) && !(a == 203 && c == 0 && d == 113)
    }
}
