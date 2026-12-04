package ru.nyxor.bookfetch

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import kotlinx.coroutines.CancellationException

data class AudioCacheProgress(val bytes: Long, val chaptersDone: Int, val chaptersTotal: Int)

/** Only fully received, media-validated chapters are committed. Cache is app-private
 * and evictable. Neither credentials nor signed URLs are stored in plaintext. */
internal class AudioChapterCache(private val root: File) {
    private val hashPattern = Regex("[a-f0-9]{64}")
    private val namePattern = Regex("[0-9]{2,3}\\.(mp3|m4a)")
    private fun directory(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(root, id)
    }
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun hash(vararg fields: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fields.forEach {
            val bytes = it.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        return hex(digest.digest())
    }
    private fun fileHash(file: File, check: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                check()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return hex(digest.digest())
    }
    private fun read(file: File): JSONObject? = try {
        if (file.isFile && file.length() in 1..4096) JSONObject(file.readText()) else null
    } catch (_: Exception) { null }
    private fun write(file: File, data: JSONObject) {
        val tmp = File.createTempFile("record-", ".tmp", file.parentFile)
        try {
            tmp.outputStream().use { out ->
                out.write(data.toString().toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) throw EpubFailure("audio_cache")
        } finally { tmp.delete() }
    }
    private fun remove(file: File) {
        if (file.exists() && !file.delete()) throw EpubFailure("audio_cache")
    }
    fun clear(id: String) {
        val dir = directory(id)
        if (dir.exists() && !dir.deleteRecursively()) throw EpubFailure("audio_cache")
    }

    fun prepare(id: String, uid: String, token: String, count: Int): String {
        require(count in 1..AudioExport.MAX_CHAPTERS)
        val owner = hash("audio-cache-v1", uid, token)
        val dir = directory(id)
        val plan = File(dir, "plan.json")
        val previous = read(plan)
        if (previous?.optString("owner") != owner || previous.optInt("count") != count) {
            clear(id)
            if (!dir.mkdirs()) throw EpubFailure("audio_cache")
            write(plan, JSONObject().put("owner",owner).put("count",count))
        }
        // Interrupted transfers and uncommitted metadata are never reusable.
        dir.listFiles()?.filter { it.name.endsWith(".part") || it.name.endsWith(".tmp") }
            ?.forEach(::remove)
        return owner
    }

    fun identity(owner: String, chapter: AudioChapter, name: String): String =
        hash("audio-chapter-v1", owner, chapter.number.toString(), chapter.title,
            chapter.url.toString(), name, chapter.extension)

    private fun target(id: String, name: String): File {
        require(namePattern.matches(name))
        return File(directory(id), name)
    }
    private fun record(file: File) = File(file.parentFile, file.name + ".json")

    fun temporary(id: String): File = File.createTempFile("chapter-", ".part", directory(id))

    fun load(id: String, name: String, identity: String, check: () -> Unit): File? {
        val file = target(id,name)
        val meta = read(record(file))
        val size = meta?.optLong("bytes",-1) ?: -1
        val valid = meta?.optString("identity") == identity &&
            size in 1..AudioExport.MAX_CHAPTER_BYTES && file.isFile && file.length() == size &&
            hashPattern.matches(meta.optString("sha256")) && fileHash(file,check) == meta.optString("sha256")
        if (valid) return file
        remove(record(file))
        remove(file)
        return null
    }

    /** Caller must have validated the audio before committing. A crash before
     * the final record is written leaves an untrusted file that will be replaced. */
    fun commit(id: String, name: String, identity: String, temp: File, check: () -> Unit): File {
        val size = temp.length()
        require(temp.parentFile == directory(id) && temp.isFile && size in 1..AudioExport.MAX_CHAPTER_BYTES)
        require(hashPattern.matches(identity))
        val digest = fileHash(temp,check)
        check()
        val file = target(id,name)
        remove(record(file))
        remove(file)
        if (!temp.renameTo(file)) throw EpubFailure("audio_cache")
        write(record(file),JSONObject().put("identity",identity).put("bytes",size).put("sha256",digest))
        return file
    }

    /** Cheap inventory for the UI, not authorization or integrity validation.
     * Each candidate is hashed and matched to fresh source metadata on resume. */
    fun snapshot(id: String): AudioCacheProgress? {
        val dir = directory(id)
        val plan = read(File(dir,"plan.json")) ?: return null
        val count = plan.optInt("count")
        if (count !in 1..AudioExport.MAX_CHAPTERS || !hashPattern.matches(plan.optString("owner"))) return null
        val found = mutableSetOf<Int>()
        var bytes = 0L
        for (file in dir.listFiles().orEmpty()) {
            if (!namePattern.matches(file.name) || !file.isFile) continue
            val index = file.name.substringBefore('.').toIntOrNull() ?: continue
            if (index !in 1..count) continue
            val info = read(record(file)) ?: continue
            val size = info.optLong("bytes",-1)
            if (size !in 1..AudioExport.MAX_CHAPTER_BYTES || file.length() != size ||
                !hashPattern.matches(info.optString("identity")) || !hashPattern.matches(info.optString("sha256"))) continue
            if (!found.add(index)) return null
            bytes += size
            if (bytes > AudioExport.MAX_SOURCE_BYTES) return null
        }
        return AudioCacheProgress(bytes,found.size,count)
    }
}
