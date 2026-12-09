package ru.nyxor.bookfetch

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject

data class PartialTransfer(val bytes: Long, val total: Long, val etag: String)
object ResumeProtocol {
    fun strongEtag(value: String?): String? = value?.takeIf {
        it.length in 2..512 && it.first() == '"' && it.last() == '"' &&
            it.substring(1, it.length - 1).all { c -> c.code in 33..126 && c != '"' }
    }

    fun validRange(partial: PartialTransfer, etag: String?, range: String?, length: Long): Boolean {
        if (strongEtag(etag) != partial.etag) return false
        val match = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(range.orEmpty()) ?: return false
        val (start, end, total) = match.groupValues.drop(1).map { it.toLongOrNull() ?: return false }
        return start == partial.bytes && total == partial.total && start in 1 until total &&
            end == total - 1 && (length == -1L || length == total - start)
    }
}

/** App-private, evictable partial cache. No raw account token or signed URL is saved. */
class EpubPartialCache(private val root: File) {
    private fun key(id: String): String {
        require(UUID.fromString(id).toString() == id)
        return id
    }
    fun file(id: String) = File(root, key(id) + ".part")
    private fun meta(id: String) = File(root, key(id) + ".json")
    fun identity(uid: String, token: String): String =
        MessageDigest.getInstance("SHA-256").digest(("bookfetch-epub-v1\u0000" + uid + "\u0000" + token).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    fun load(id: String, binding: String? = null): PartialTransfer? = try {
        val path = meta(id)
        if (!path.isFile || path.length() !in 1..4096) null else {
            val obj = JSONObject(path.readText(Charsets.UTF_8))
            val total = obj.optLong("total", -1)
            val bytes = file(id).length()
            val etag = ResumeProtocol.strongEtag(obj.optString("etag"))
            val owner = obj.optString("binding")
            if (etag == null || !owner.matches(Regex("[a-f0-9]{64}")) ||
                (binding != null && binding != owner) ||
                total <= 0 || bytes !in 1 until total) null
            else PartialTransfer(bytes, total, etag)
        }
    } catch (_: Exception) { null }

    fun begin(id: String, binding: String, etag: String?, total: Long?) {
        clear(id)
        if (!root.isDirectory && !root.mkdirs()) throw EpubFailure("epub_prepare")
        file(id).outputStream().close()
        val tag = ResumeProtocol.strongEtag(etag)
        if (tag != null && total != null && total > 0) {
            val target = meta(id)
            val temp = File.createTempFile("partial-", ".tmp", root)
            try {
                temp.writeText(JSONObject().put("binding", binding).put("etag", tag).put("total", total).toString())
                if (!temp.renameTo(target)) throw EpubFailure("epub_prepare")
            } finally { temp.delete() }
        }
    }

    fun clear(id: String) {
        // Remove the validator before the bytes so a crash cannot reuse stale metadata.
        val descriptor = meta(id)
        if (descriptor.exists() && !descriptor.delete()) throw EpubFailure("epub_prepare")
        val part = file(id)
        val pdf = File(root, part.name+".pdf.part")
        if (pdf.exists() && !pdf.delete()) throw EpubFailure("epub_prepare")
        val fb2 = File(root, part.name+".fb2.part")
        if (fb2.exists() && !fb2.delete()) throw EpubFailure("epub_prepare")
        if (part.exists() && !part.delete()) throw EpubFailure("epub_prepare")
    }
}
