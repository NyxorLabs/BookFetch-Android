package ru.nyxor.bookfetch

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DownloadStorage(context: Context, private val settings: SettingsRepository) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver

    fun requiresLegacyPermission(folder: String?): Boolean =
        folder == null && Build.VERSION.SDK_INT <= 28 &&
            app.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    fun hasAccess(folder: String?): Boolean =
        if (folder == null) !requiresLegacyPermission(null)
        else settings.hasFolderAccess(folder)

    private fun treeDirectory(folder: String): Uri {
        val tree = Uri.parse(folder)
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    }

    private fun writeDocument(folder: String, name: String, mime: String, keep: Boolean,
        write: (OutputStream) -> Unit): Uri {
        val uri = DocumentsContract.createDocument(resolver, treeDirectory(folder), mime, name)
            ?: throw EpubFailure("folder")
        var success = false
        try {
            (resolver.openOutputStream(uri, "w") ?: throw EpubFailure("folder")).use(write)
            if (!keep) {
                if (!DocumentsContract.deleteDocument(resolver, uri)) throw EpubFailure("folder")
            }
            success = true
            return uri
        } finally {
            if (!success) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
        }
    }

    @RequiresApi(29)
    private fun writeDownloads(name: String, mime: String, keep: Boolean,
        write: (OutputStream) -> Unit): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw EpubFailure("folder")
        var success = false
        try {
            (resolver.openOutputStream(uri, "w") ?: throw EpubFailure("folder")).use(write)
            if (keep) {
                val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                if (resolver.update(uri, published, null, null) != 1) throw EpubFailure("folder")
            } else if (resolver.delete(uri, null, null) != 1) throw EpubFailure("folder")
            success = true
            return uri
        } finally {
            if (!success) runCatching { resolver.delete(uri, null, null) }
        }
    }

    @Suppress("DEPRECATION")
    private fun writeLegacy(name: String, keep: Boolean, write: (OutputStream) -> Unit): Uri {
        if (requiresLegacyPermission(null)) throw EpubFailure("folder")
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.isDirectory && !dir.mkdirs()) throw EpubFailure("folder")
        val stem = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var index = 0
        var file: File
        do {
            val suffix = if (index == 0) "" else " ($index)"
            file = File(dir, stem + suffix + if (ext.isEmpty()) "" else ".$ext")
            if (++index > 10000) throw EpubFailure("folder")
        } while (!file.createNewFile())
        var success = false
        try {
            file.outputStream().use(write)
            if (!keep && !file.delete()) throw EpubFailure("folder")
            success = true
            return Uri.fromFile(file)
        } finally {
            if (!success) file.delete()
        }
    }

    private fun write(folder: String?, name: String, mime: String, keep: Boolean,
        content: (OutputStream) -> Unit): Uri {
        if (!hasAccess(folder)) throw EpubFailure("folder")
        return try {
            when {
                folder != null -> writeDocument(folder, name, mime, keep, content)
                Build.VERSION.SDK_INT >= 29 -> writeDownloads(name, mime, keep, content)
                else -> writeLegacy(name, keep, content)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { throw EpubFailure("folder") }
    }

    fun saveEpub(folder: String?, fileStem: String, file: File, check: () -> Unit): SavedEpub =
        saveFile(folder, fileStem, file, ".epub", "application/epub+zip", check)

    fun saveAudioZip(folder: String?, fileStem: String, file: File, check: () -> Unit): SavedEpub =
        saveFile(folder, fileStem, file, ".zip", "application/zip", check)

    private fun saveFile(folder: String?, fileStem: String, file: File, extension: String, mime: String, check: () -> Unit): SavedEpub {
        val size = file.length()
        val uri = write(folder, EpubMetadata.fileStem(fileStem, emptyList()) + extension, mime, true) { output ->
            file.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    check()
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                }
                check()
            }
        }
        return SavedEpub(uri.toString(), size)
    }

    /** Delete only the exact persisted output reference; never search by title. */
    @Suppress("DEPRECATION")
    suspend fun deleteSavedOutput(reference: String, expectedBytes: Long) = withContext(Dispatchers.IO) {
        try {
            val uri = Uri.parse(reference)
            when {
                uri.scheme == "content" && uri.authority == "media" -> {
                    val segments = uri.pathSegments
                    if (segments.size != 3 || segments[1] != "downloads" ||
                        segments[2].toLongOrNull() == null) throw EpubFailure("delete_file")
                    val removed = resolver.delete(uri, null, null)
                    if (removed != 1) throw EpubFailure("delete_file")
                }
                uri.scheme == "content" && DocumentsContract.isDocumentUri(app, uri) -> {
                    if (!DocumentsContract.deleteDocument(resolver, uri)) throw EpubFailure("delete_file")
                }
                uri.scheme == "file" && Build.VERSION.SDK_INT <= 28 -> {
                    val path = uri.path ?: throw EpubFailure("delete_file")
                    val directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
                    val file = File(path)
                    val canonical = file.canonicalFile
                    // Refuse links, changed sizes, directories and non-output paths.
                    if (canonical != file.absoluteFile || canonical.parentFile != directory ||
                        !(file.name.endsWith(".epub", ignoreCase = true) || file.name.endsWith(".zip", ignoreCase = true)) ||
                        !file.isFile || file.length() != expectedBytes || !file.delete())
                        throw EpubFailure("delete_file")
                }
                else -> throw EpubFailure("delete_file")
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { throw EpubFailure("delete_file") }
        Unit
    }

    suspend fun probe(folder: String?) = withContext(Dispatchers.IO) {
        write(folder, "BookFetch-test-" + UUID.randomUUID() + ".txt", "text/plain", false) {
            it.write("BookFetch storage test".toByteArray(Charsets.UTF_8))
        }
        Unit
    }

    suspend fun folderLabel(folder: String): String = withContext(Dispatchers.IO) {
        try {
            val directory = treeDirectory(folder)
            resolver.query(directory, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                ?.takeIf { it.isNotBlank() } ?: DocumentsContract.getTreeDocumentId(Uri.parse(folder))
        } catch (_: Exception) { folder }
    }
}
