package ru.nyxor.bookfetch

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import kotlinx.coroutines.CancellationException

data class AudioCacheProgress(val bytes: Long, val chaptersDone: Int, val chaptersTotal: Int)

/** Fully received, media-validated chapters are committed separately from a single
 * in-progress chapter per job. Cache is app-private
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
        // Keep only the named resumable partial; random temporary files from
        // earlier versions and uncommitted metadata are never reusable.
        dir.listFiles()?.filter { (it.name.endsWith(".part") && it.name != "active.part") || it.name.endsWith(".tmp") }
            ?.forEach(::remove)
        for (name in listOf("tagged","merged")) {
            val work = File(dir,name)
            if (work.exists() && !work.deleteRecursively()) throw EpubFailure("audio_cache")
        }
        // Only committed transcoding checkpoints survive prepare; abandoned
        // working output and record temp files cannot be reused.
        File(dir,"transcoded").listFiles()?.filter { it.name.endsWith(".part") || it.name.endsWith(".tmp") }
            ?.forEach(::remove)
        return owner
    }

    fun legacyIdentity(owner: String, chapter: AudioChapter, name: String): String =
        hash("audio-chapter-v1", owner, chapter.number.toString(), chapter.title,
            chapter.url.toString(), name, chapter.extension)

    // Match server/resume_cache.py's narrowly recognized Bookmate CDN layout.
    // Normalize cache identities only, never the URL actually used for requests.
    fun identity(owner: String, chapter: AudioChapter, name: String): String {
        val url = chapter.url
        val volatile = setOf("sig","sign","signature","expires","expiration","exp","token",
            "access_token","auth_token","auth-token","policy","key-pair-id","hdnea","hdnts","timestamp")
        val query = (0 until url.querySize).map { url.queryParameterName(it) to url.queryParameterValue(it) }
            .filter { (key,_) ->
                val lower = key.lowercase(java.util.Locale.ROOT)
                lower !in volatile && !lower.startsWith("x-amz-") && !lower.startsWith("x-goog-")
            }.sortedWith(compareBy<Pair<String,String?>> { it.first }.thenBy { it.second })
        val parts = url.encodedPath.split("/").toMutableList()
        if (url.isHttps && url.host == "audio.bookmate.ru" && url.port == 443 &&
            parts.size == 8 && listOf(0,1,2,3,4,6,7).map { parts[it].length } ==
                listOf(0,2,5,1,12,12,8) && parts[5].length in 128..512 &&
            parts.last().lowercase(java.util.Locale.ROOT).let { it.endsWith(".m4a") || it.endsWith(".mp3") } &&
            chapter.variant in setOf("export","direct","max_bit_rate","min_bit_rate")) {
            parts[5] = "<renewed-path-component>"
        }
        // Length-prefixed hash inputs prevent ambiguities between query values.
        val queryFields = query.flatMap { (key,value) -> listOf(key, if (value == null) "null" else "value", value.orEmpty()) }
        return hash("audio-chapter-v2", owner, chapter.number.toString(), chapter.title, chapter.variant,
            name, chapter.extension, url.scheme, url.host, url.port.toString(), parts.joinToString("/"),
            *queryFields.toTypedArray())
    }

    private fun target(id: String, name: String): File {
        require(namePattern.matches(name))
        return File(directory(id), name)
    }
    private fun record(file: File) = File(file.parentFile, file.name + ".json")

    fun temporary(id: String): File = File.createTempFile("chapter-", ".part", directory(id))

    fun partialFile(id: String): File = File(directory(id), "active.part")
    private fun partialRecord(id: String): File = File(directory(id), "active.json")

    fun discardPartial(id: String) {
        remove(partialRecord(id))
        remove(partialFile(id))
    }

    private fun partialInfo(id: String, name: String? = null, identity: String? = null): Pair<String, PartialTransfer>? {
        val meta = read(partialRecord(id)) ?: return null
        val storedName = meta.optString("name")
        val key = meta.optString("identity")
        val tag = ResumeProtocol.strongEtag(meta.optString("etag")) ?: return null
        val total = meta.optLong("total",-1)
        val part = partialFile(id)
        val bytes = part.length()
        if (!namePattern.matches(storedName) || !hashPattern.matches(key) ||
            (name != null && storedName != name) || (identity != null && identity != key) ||
            !part.isFile || total !in 1..AudioExport.MAX_CHAPTER_BYTES || bytes !in 1 until total) return null
        return storedName to PartialTransfer(bytes,total,tag)
    }

    fun hasMatchingPartial(id: String, name: String, identity: String, legacy: String): Boolean =
        partialInfo(id,name,identity) != null || partialInfo(id,name,legacy) != null

    fun loadPartial(id: String, name: String, identity: String, legacy: String? = null): PartialTransfer? {
        val current = partialInfo(id,name,identity)?.second
        if (current != null) return current
        val old = legacy?.let { partialInfo(id,name,it)?.second }
        if (old != null) {
            write(partialRecord(id),JSONObject().put("name",name).put("identity",identity)
                .put("etag",old.etag).put("total",old.total))
            return old
        }
        discardPartial(id)
        return null
    }

    // Write the identity and strong validator before receiving any bytes. A
    // partial without a reliable validator or length is never appended to.
    fun beginPartial(id: String, name: String, identity: String, etag: String?, total: Long?): File {
        require(namePattern.matches(name) && hashPattern.matches(identity))
        discardPartial(id)
        val file = partialFile(id)
        if (!file.createNewFile()) throw EpubFailure("audio_cache")
        val tag = ResumeProtocol.strongEtag(etag)
        if (tag != null && total != null && total in 1..AudioExport.MAX_CHAPTER_BYTES) {
            write(partialRecord(id),JSONObject().put("name",name).put("identity",identity)
                .put("etag",tag).put("total",total))
        }
        return file
    }


    fun load(id: String, name: String, identity: String, legacy: String? = null, check: () -> Unit): File? {
        val file = target(id,name)
        val meta = read(record(file))
        val size = meta?.optLong("bytes",-1) ?: -1
        val valid = meta != null && (meta.optString("identity") == identity ||
            (legacy != null && meta.optString("identity") == legacy)) &&
            size in 1..AudioExport.MAX_CHAPTER_BYTES && file.isFile && file.length() == size &&
            hashPattern.matches(meta.optString("sha256")) && fileHash(file,check) == meta.optString("sha256")
        if (valid) {
            if (meta!!.optString("identity") != identity)
                write(record(file),JSONObject().put("identity",identity).put("bytes",size).put("sha256",meta.optString("sha256")))
            return file
        }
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

    /** Separate from the transient merged/tagged directories. Input files have
     * already passed the normal source cache identity and integrity checks. */
    fun transcodeIdentity(id: String, owner: String, mode: AudioSaveMode, encoding: Mp3Encoding,
        count: Int, index: Int, sources: List<File>, keys: List<String>, check: () -> Unit): String {
        require(mode.transcodes && count in 1..AudioExport.MAX_CHAPTERS && index in 0 until count &&
            sources.isNotEmpty() && sources.size == keys.size && hashPattern.matches(owner))
        require(if (mode.merge) index == 0 && sources.size == count else sources.size == 1)
        val fields = sources.zip(keys).flatMap { (file,key) ->
            require(file.parentFile == directory(id) && namePattern.matches(file.name) &&
                file.isFile && hashPattern.matches(key))
            listOf(file.name,key,fileHash(file,check))
        }
        return hash("mp3-checkpoint-v1",id,owner,mode.name,encoding.stored,count.toString(),index.toString(),*fields.toTypedArray())
    }

    private fun transcodeTarget(id: String, name: String): File {
        require(namePattern.matches(name) && name.endsWith(".mp3"))
        return File(File(directory(id),"transcoded"),name)
    }

    fun loadTranscoded(id: String, name: String, identity: String, limit: Long, check: () -> Unit): File? {
        val file = transcodeTarget(id,name)
        val meta = read(record(file))
        val size = meta?.optLong("bytes",-1) ?: -1
        if (meta != null && meta.optString("identity") == identity && size in 1..limit &&
            file.isFile && file.length() == size && hashPattern.matches(meta.optString("sha256")) &&
            fileHash(file,check) == meta.optString("sha256")) return file
        remove(record(file))
        remove(file)
        return null
    }

    fun transcodeTemporary(id: String, name: String): File {
        val target = transcodeTarget(id,name)
        val dir = target.parentFile ?: throw EpubFailure("audio_cache")
        if (!dir.isDirectory && !dir.mkdirs()) throw EpubFailure("audio_cache")
        return File(dir,name+".part").also(::remove)
    }

    /** Caller must finalize, sync and media-validate the encoder output first.
     * A crash before the atomic record rename leaves an untrusted file. */
    fun commitTranscoded(id: String, name: String, identity: String, temp: File, limit: Long, check: () -> Unit): File {
        val target = transcodeTarget(id,name)
        require(temp == File(target.parentFile,name+".part") && temp.isFile && hashPattern.matches(identity))
        val size = temp.length()
        if (size !in 1..limit) throw EpubFailure("audio_transcode_limit")
        val digest = fileHash(temp,check)
        check()
        remove(record(target))
        remove(target)
        if (!temp.renameTo(target)) throw EpubFailure("audio_cache")
        write(record(target),JSONObject().put("identity",identity).put("bytes",size).put("sha256",digest))
        return target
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
        val partial = partialInfo(id)
        if (partial != null) {
            val index = partial.first.substringBefore('.').toIntOrNull()
            if (index != null && index in 1..count && index !in found) {
                val combined = bytes + partial.second.bytes
                if (combined <= AudioExport.MAX_SOURCE_BYTES) bytes = combined
            }
        }
        return AudioCacheProgress(bytes,found.size,count)
    }
}
