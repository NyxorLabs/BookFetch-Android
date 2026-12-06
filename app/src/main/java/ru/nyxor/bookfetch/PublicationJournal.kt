package ru.nyxor.bookfetch

import android.util.AtomicFile
import java.io.File
import org.json.JSONObject

/** A private, durable receipt, written at the storage boundary before returning
 * to a cancellable caller. Room's committed save stage is the intent marker.
 * A missing receipt after an interrupted save is not proof of rollback. */
class PublicationJournal internal constructor(private val root: File) {
    internal sealed interface State {
        data object None : State
        data object Uncertain : State
        data class Published(val output: SavedEpub) : State
    }

    private fun valid(id: String) = id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
    private fun file(id: String): AtomicFile {
        require(valid(id))
        return AtomicFile(File(root, "$id.json"))
    }

    @Synchronized internal fun record(id: String, output: SavedEpub) {
        try {
            check(root.isDirectory || root.mkdirs() || root.isDirectory)
            require(output.bytes > 0 && output.uri.length in 1..5*1024*1024)
            val bytes = JSONObject().put("id",id).put("uri",output.uri)
                .put("bytes",output.bytes).put("warning",output.warning ?: JSONObject.NULL)
                .toString().toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_BYTES)
            val receipt = file(id)
            val stream = receipt.startWrite()
            try { stream.write(bytes); receipt.finishWrite(stream) }
            catch(e: Exception) { receipt.failWrite(stream); throw e }
            // AtomicFile's finishWrite may log a rename/fsync failure rather
            // than throw. Never acknowledge a receipt that cannot be read back.
            check(read(id) == State.Published(output))
        } catch (_: Exception) {
            throw EpubFailure("publication_uncertain")
        }
    }

    @Synchronized internal fun read(id: String): State {
        if (!valid(id)) return State.None
        val receipt = file(id)
        val base = receipt.baseFile
        val backup = File(base.path + ".bak")
        if (!base.exists() && !backup.exists()) return State.None
        return try {
            val obj = receipt.openRead().use {
                val data = it.readNBytesCompat(MAX_BYTES + 1)
                require(data.size <= MAX_BYTES)
                JSONObject(data.toString(Charsets.UTF_8))
            }
            require(obj.getString("id") == id)
            val uri = obj.getString("uri")
            val bytes = obj.getLong("bytes")
            require(uri.length in 1..5*1024*1024 && bytes > 0)
            if (AudioOutput.isGroup(uri)) AudioOutput.decode(uri,bytes)
            else require(uri.startsWith("content://") || uri.startsWith("file:///"))
            State.Published(SavedEpub(uri,bytes,if(obj.isNull("warning")) null else obj.getString("warning")))
        } catch (_: Exception) { State.Uncertain }
    }

    @Synchronized internal fun clear(id: String) {
        if (valid(id)) file(id).delete()
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while(out.size() < limit) {
            val n = read(buffer,0,minOf(buffer.size,limit-out.size()))
            if(n < 0) break
            if(n == 0) throw java.io.IOException("Empty read")
            out.write(buffer,0,n)
        }
        return out.toByteArray()
    }

    private companion object { const val MAX_BYTES = 16*1024*1024 }
}
