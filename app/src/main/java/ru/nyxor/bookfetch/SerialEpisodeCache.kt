package ru.nyxor.bookfetch

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import ru.nyxor.bookfetch.provider.SerialEpisode

internal class SerialEpisodeCache(private val root: File) {
    private val digestPattern=Regex("[0-9a-f]{64}")
    private fun dir(id: String): File {
        require(UUID.fromString(id).toString()==id)
        return File(root,id)
    }
    private fun hash(vararg fields: String): String {
        val md=MessageDigest.getInstance("SHA-256")
        fields.forEach { value ->
            val bytes=value.toByteArray(Charsets.UTF_8)
            md.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array());md.update(bytes)
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    private fun fileHash(file: File,check: ()->Unit): String {
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf=ByteArray(65536)
            while(true) { check();val n=input.read(buf);if(n<0) break;md.update(buf,0,n) }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    private fun read(file: File): JSONObject?=try {
        if(file.isFile && file.length() in 1..4096) JSONObject(file.readText()) else null
    } catch(_: Exception) { null }
    private fun write(file: File,data: JSONObject) {
        val temp=File.createTempFile("record-",".tmp",file.parentFile)
        try {
            temp.outputStream().use { out -> out.write(data.toString().toByteArray(Charsets.UTF_8));out.fd.sync() }
            if(!temp.renameTo(file)) throw EpubFailure("serial_cache")
        } finally { temp.delete() }
    }
    private fun remove(file: File) { if(file.exists() && !file.delete()) throw EpubFailure("serial_cache") }
    private fun target(id: String,position: Int): File {
        require(position in 1..200)
        return File(dir(id),position.toString().padStart(3,'0')+".epub")
    }
    private fun record(file: File)=File(file.parentFile,file.name+".json")
    fun clear(id: String) {
        val d=dir(id)
        if(d.exists() && !d.deleteRecursively()) throw EpubFailure("serial_cache")
    }
    fun prepare(id: String,uid: String,token: String,episodes: List<SerialEpisode>): String {
        require(episodes.size in 1..200)
        val owner=hash("serial-epub-v1",uid,token,*episodes.flatMap {
            listOf(it.id,it.position.toString(),it.title)
        }.toTypedArray())
        val d=dir(id)
        val plan=File(d,"plan.json")
        if(read(plan)?.optString("owner")!=owner) {
            clear(id)
            if(!d.mkdirs()) throw EpubFailure("serial_cache")
            write(plan,JSONObject().put("owner",owner).put("count",episodes.size))
        }
        d.listFiles().orEmpty().filter { it.name.endsWith(".part") || it.name.endsWith(".tmp") }.forEach(::remove)
        return owner
    }
    fun identity(owner: String,episode: SerialEpisode)=hash(owner,episode.id,episode.position.toString(),episode.title)
    fun temporary(id: String)=File.createTempFile("serial-",".part",dir(id))
    data class Hit(val file: File,val etag: String?)
    fun load(id: String,position: Int,key: String,check: ()->Unit): Hit? {
        val file=target(id,position);val meta=read(record(file))
        val size=meta?.optLong("bytes",-1) ?: -1
        if(meta!=null && meta.optString("identity")==key && file.isFile &&
            size in 1..EpubArchive.MAX_BYTES && size==file.length() &&
            digestPattern.matches(meta.optString("sha256")) && fileHash(file,check)==meta.optString("sha256"))
            return Hit(file,etag(meta.optString("etag")))
        remove(record(file));remove(file)
        return null
    }
    fun commit(id: String,position: Int,key: String,temp: File,validator: String?,check: ()->Unit): File {
        require(temp.parentFile==dir(id) && digestPattern.matches(key) && temp.length() in 1..EpubArchive.MAX_BYTES)
        val digest=fileHash(temp,check)
        val file=target(id,position)
        remove(record(file));remove(file)
        if(!temp.renameTo(file)) throw EpubFailure("serial_cache")
        write(record(file),JSONObject().put("identity",key).put("bytes",file.length())
            .put("sha256",digest).put("etag",etag(validator).orEmpty()))
        return file
    }
    // Inventory is advisory; identity, digest and server validators are rechecked on resume.
    fun snapshot(id: String): AudioCacheProgress? {
        val d=dir(id);val plan=read(File(d,"plan.json")) ?: return null
        val count=plan.optInt("count")
        if(count !in 1..200 || !digestPattern.matches(plan.optString("owner"))) return null
        var done=0;var bytes=0L
        for(i in 1..count) {
            val file=target(id,i);val meta=read(record(file)) ?: continue
            val size=meta.optLong("bytes",-1)
            if(file.isFile && file.length()==size && size in 1..EpubArchive.MAX_BYTES &&
                digestPattern.matches(meta.optString("sha256")) && digestPattern.matches(meta.optString("identity"))) {
                done++;bytes+=size
                if(bytes>EpubArchive.MAX_BYTES) return null
            }
        }
        return AudioCacheProgress(bytes,done,count)
    }
    companion object {
        internal fun etag(raw: String?): String? = raw?.takeIf {
            it.length in 2..256 && Regex("(?:W/)?\"[!#-~]*\"").matches(it)
        }
    }
}
