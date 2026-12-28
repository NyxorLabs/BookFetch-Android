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
import android.provider.OpenableColumns
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.annotation.RequiresApi
import java.io.File
import java.io.OutputStream
import java.util.UUID
import ru.nyxor.bookfetch.provider.EbookFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DownloadStorage(context: Context, private val settings: SettingsRepository,
    private val publicationJournal: PublicationJournal? = null) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val audioPublishLock = Mutex()
    private val singleFileCreateLock = Any()
    // Immutable per-job plans registered only for the lifetime of a transfer.
    // Key by queue identity, never use a global current plan or thread-local.
    private val exportPlans = java.util.concurrent.ConcurrentHashMap<String, ExportJobSnapshot>()

    suspend fun <T> withExportSnapshot(jobId: String, snapshot: ExportJobSnapshot?, transfer: suspend () -> T): T {
        if(snapshot==null) return transfer()
        check(exportPlans.putIfAbsent(jobId,snapshot)==null)
        try { return transfer() }
        finally { exportPlans.remove(jobId,snapshot) }
    }

    private fun singleFilePlan(folder:String?, jobId:String?, extension:String, fallback:String):ExportPathTemplate.Result? {
        val snapshot=jobId?.let { exportPlans[it] } ?: return null
        if(snapshot.root!=folder) throw EpubFailure("folder")
        if(!snapshot.rule.custom) return null
        return try {
            ExportPathTemplate.resolve(snapshot.rule.folders,snapshot.rule.name,snapshot.metadata,
                extension.removePrefix("."),fallback)
        } catch(_:IllegalArgumentException) { throw EpubFailure("folder") }
    }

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

    private fun visibleNames(uri: Uri, column: String, selection: String? = null,
        selectionArgs: Array<String>? = null): Set<String> =
        resolver.query(uri,arrayOf(column),selection,selectionArgs,null)?.use { cursor ->
            val names=mutableSetOf<String>()
            while(cursor.moveToNext()) cursor.getString(0)?.let { names.add(it) }
            if(cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false) ||
                cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)) throw EpubFailure("folder")
            names
        } ?: throw EpubFailure("folder")

    private fun checkPublishedName(uri: Uri,requested: String) {
        val actual=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
            if(it.moveToFirst()) it.getString(0) else null
        }
        SingleFileNames.checkExtension(requested,actual)
    }

    private fun writeDocument(folder: String, name: String, mime: String, keep: Boolean,
        folders:List<String>, write: (OutputStream) -> Unit): Uri {
        val uri = synchronized(singleFileCreateLock) {
            val tree=Uri.parse(folder)
            var parent=treeDirectory(folder)
            // Empty newly created ancestors may remain after a failed transfer.
            // Never recursively delete a shared export directory.
            val created=mutableListOf<String>()
            for(part in folders) parent=safParent(tree,parent,part,created)
            val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getDocumentId(parent))
            val free=SingleFileNames.available(name,visibleNames(children,DocumentsContract.Document.COLUMN_DISPLAY_NAME))
            publicationCreate { DocumentsContract.createDocument(resolver,parent,mime,free) }
        }
        var success = false
        try {
            checkPublishedName(uri,name)
            (resolver.openOutputStream(uri, "w") ?: throw EpubFailure("folder")).use(write)
            if (keep) checkPublishedName(uri,name)
            if (!keep) {
                if (!DocumentsContract.deleteDocument(resolver, uri)) throw EpubFailure("folder")
            }
            success = true
            return uri
        } finally {
            if (!success) rollbackPublication(listOf(uri)) { DocumentsContract.deleteDocument(resolver, it) }
        }
    }

    @RequiresApi(29)
    private fun writeDownloads(name: String, mime: String, keep: Boolean,
        folders:List<String>, write: (OutputStream) -> Unit): Uri {
        val collection=MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val relative=(listOf(Environment.DIRECTORY_DOWNLOADS)+folders).joinToString("/")+"/"
        val uri=synchronized(singleFileCreateLock) {
            val occupied=visibleNames(collection,MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH+"=?",arrayOf(relative))
            val free=SingleFileNames.available(name,occupied)
            val values=ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME,free)
                put(MediaStore.MediaColumns.MIME_TYPE,mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH,relative)
                put(MediaStore.MediaColumns.IS_PENDING,1)
            }
            publicationCreate { resolver.insert(collection,values) }
        }
        var success = false
        try {
            checkPublishedName(uri,name)
            (resolver.openOutputStream(uri, "w") ?: throw EpubFailure("folder")).use(write)
            if (keep) {
                val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                if (resolver.update(uri, published, null, null) != 1) throw EpubFailure("folder")
                checkPublishedName(uri,name)
            } else if (resolver.delete(uri, null, null) != 1) throw EpubFailure("folder")
            success = true
            return uri
        } finally {
            if (!success) rollbackPublication(listOf(uri)) { resolver.delete(it, null, null) == 1 }
        }
    }

    @Suppress("DEPRECATION")
    private fun writeLegacy(name: String, keep: Boolean, folders:List<String>, write: (OutputStream) -> Unit): Uri {
        if (requiresLegacyPermission(null)) throw EpubFailure("folder")
        val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
        if (!root.isDirectory && !root.mkdirs()) throw EpubFailure("folder")
        val dir=synchronized(singleFileCreateLock) {
            var parent=root
            for(part in folders) {
                val child=File(parent,part)
                if(child.canonicalFile!=child.absoluteFile || !child.path.startsWith(root.path+File.separator))
                    throw EpubFailure("folder")
                if(!child.isDirectory && !child.mkdir() && !child.isDirectory) throw EpubFailure("folder")
                if(child.canonicalFile!=child.absoluteFile) throw EpubFailure("folder")
                parent=child
            }
            parent
        }
        var index = 0
        var file: File
        do {
            file = File(dir,SingleFileNames.candidate(name,index++))
        } while (!publicationCreate { file.createNewFile() })
        var success = false
        try {
            file.outputStream().use(write)
            if (!keep && !file.delete()) throw EpubFailure("folder")
            success = true
            return Uri.fromFile(file)
        } finally {
            if (!success) rollbackPublication(listOf(file)) { it.delete() }
        }
    }

    private fun write(folder: String?, name: String, mime: String, keep: Boolean,
        folders:List<String> = emptyList(),content: (OutputStream) -> Unit): Uri {
        if (!hasAccess(folder)) throw EpubFailure("folder")
        return try {
            when {
                folder != null -> writeDocument(folder, name, mime, keep, folders, content)
                Build.VERSION.SDK_INT >= 29 -> writeDownloads(name, mime, keep, folders, content)
                else -> writeLegacy(name, keep, folders, content)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { throw e }
        catch (_: Exception) { throw EpubFailure("folder") }
    }

    fun saveEpub(folder: String?, fileStem: String, file: File, jobId: String? = null, check: () -> Unit): SavedEpub =
        saveFile(folder, fileStem, file, ".epub", "application/epub+zip", jobId, check).also {
            recordPublication(jobId,it)
        }

    /** Publish only validated original ebook bytes through the existing journal and rollback path.
     * Caller owns an immutable, private staging file. No archive extraction or conversion.
     */
    suspend fun saveEbook(folder: String?, fileStem: String, file: File, format: EbookFormat,
        jobId: String? = null, beforePublish: suspend () -> Unit = {}, check: () -> Unit): SavedEpub {
        EbookValidation.validate(file,format,check)
        if (format == EbookFormat.PDF) validateOriginalPdf(file,check)
        check()
        beforePublish()
        check()
        return saveFile(folder,fileStem,file,format.extension,format.mediaType,jobId,check).also {
            recordPublication(jobId,it)
        }
    }

    private fun validateOriginalPdf(file: File, check: () -> Unit) {
        try {
            android.os.ParcelFileDescriptor.open(file,android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                android.graphics.pdf.PdfRenderer(fd).use { reader ->
                    if (reader.pageCount <= 0) throw EpubFailure("pdf_invalid")
                    for (i in 0 until reader.pageCount) {
                        check()
                        reader.openPage(i).use { page ->
                            if (page.width <= 0 || page.height <= 0) throw EpubFailure("pdf_invalid")
                        }
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { throw e }
        catch (_: SecurityException) { throw EpubFailure("protected") }
        catch (_: Exception) { throw EpubFailure("pdf_invalid") }
    }

    fun saveCbz(folder: String?, fileStem: String, file: File, jobId: String? = null, check: () -> Unit): SavedEpub =
        saveFile(folder,fileStem,file,".cbz","application/vnd.comicbook+zip",jobId,check).also {
            recordPublication(jobId,it)
        }

    fun savePdf(folder: String?, fileStem: String, file: File, jobId: String? = null, check: () -> Unit): SavedEpub =
        saveFile(folder,fileStem,file,".pdf","application/pdf",jobId,check).also { recordPublication(jobId,it) }

    /** Publish an already validated original audio archive. No extraction. */
    fun saveAudioZip(folder: String?, fileStem: String, file: File, jobId: String? = null,
        check: () -> Unit): SavedEpub {
        if (!file.isFile || file.name != "01.zip" || file.length() <= 0) throw EpubFailure("audio_invalid")
        return saveFile(folder,fileStem,file,".zip","application/zip",jobId,check).also { recordPublication(jobId,it) }
    }

    private fun recordPublication(jobId: String?, output: SavedEpub) {
        if (publicationJournal != null) publicationJournal.record(requireNotNull(jobId),output)
    }

    private fun saveFile(folder: String?, fileStem: String, file: File, extension: String, mime: String, jobId:String?,check: () -> Unit): SavedEpub {
        val size = file.length()
        val legacyStem=EpubMetadata.fileStem(fileStem,emptyList())
        val plan=singleFilePlan(folder,jobId,extension,legacyStem)
        check()
        val uri = write(folder,plan?.fileName ?: legacyStem+extension,mime,true,plan?.folders.orEmpty()) { output ->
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

    private fun copyFile(file: File, out: OutputStream, check: () -> Unit) {
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                check()
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
        }
        check()
    }

    private data class AudioMember(val file:File,val name:String)

    private fun audioMime(file: File): String = when {
        file.name == "cover.jpg" -> "image/jpeg"
        file.name == "metadata.json" -> "application/json"
        file.extension == "mp3" -> "audio/mpeg"
        else -> "audio/mp4"
    }

    // Reuse only unambiguous directories in the selected document tree.
    private fun safParent(tree: Uri, parent: Uri, name: String, created: MutableList<String>): Uri {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val fields = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        val matches = mutableListOf<Pair<String, String>>()
        resolver.query(children, fields, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1).equals(name,ignoreCase=true)) matches.add(cursor.getString(0) to cursor.getString(2))
            }
            if(cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false) ||
                cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)) throw EpubFailure("folder")
        } ?: throw EpubFailure("folder")
        if (matches.size > 1 || matches.any { it.second != DocumentsContract.Document.MIME_TYPE_DIR })
            throw EpubFailure("folder")
        return if (matches.isNotEmpty())
            DocumentsContract.buildDocumentUriUsingTree(tree, matches.single().first)
        else publicationCreate {
            DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
        }.also { created.add(it.toString()) }
    }

    private fun saveSafAudio(folder: String, path: List<String>, files: List<AudioMember>,
        published: MutableList<AudioOutputFile>, created: MutableList<String>, directories: MutableList<String>, check: () -> Unit) {
        val tree = Uri.parse(folder)
        var parent = treeDirectory(folder)
        for (part in path.dropLast(1)) {
            check()
            parent = safParent(tree, parent, part, created)
            directories.add(parent.toString())
        }
        // Reserve a new group directory even when another edition uses the same name.
        val book = synchronized(singleFileCreateLock) {
            val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getDocumentId(parent))
            val occupied=visibleNames(children,DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                .mapTo(hashSetOf()) { it.lowercase(java.util.Locale.ROOT) }
            val name=(0..9999).asSequence().map { index ->
                path.last()+if(index==0) "" else " ($index)"
            }.firstOrNull { it.lowercase(java.util.Locale.ROOT) !in occupied } ?: throw EpubFailure("folder")
            publicationCreate {
                DocumentsContract.createDocument(resolver,parent,DocumentsContract.Document.MIME_TYPE_DIR,name)
            }
        }
        created.add(book.toString())
        directories.add(book.toString())
        for (member in files) {
            check()
            val file=member.file
            val uri = publicationCreate { DocumentsContract.createDocument(resolver, book, audioMime(file), member.name) }
            published.add(AudioOutputFile(uri.toString(), file.length()))
            checkPublishedName(uri,member.name)
            (resolver.openOutputStream(uri, "w") ?: throw EpubFailure("folder")).use { copyFile(file, it, check) }
            checkPublishedName(uri,member.name)
        }
    }

    @RequiresApi(29)
    private fun saveMediaAudio(path: List<String>, files: List<AudioMember>, published: MutableList<AudioOutputFile>, created: MutableList<String>, directories: MutableList<String>,
        check: () -> Unit) {
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val base = (listOf(Environment.DIRECTORY_DOWNLOADS)+path.dropLast(1)).joinToString("/")+"/"
        var index = 0
        var relative: String
        // Check visible rows and the directory when accessible. MediaStore insertion
        // itself never overwrites existing content; deletion uses the returned IDs.
        while (true) {
            check()
            val name = path.last() + if (index == 0) "" else " ($index)"
            relative = base + name + "/"
            val exists = resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID),
                MediaStore.MediaColumns.RELATIVE_PATH + "=?", arrayOf(relative), null)
                ?.use { it.moveToFirst() } ?: throw EpubFailure("folder")
            @Suppress("DEPRECATION")
            val local = File(Environment.getExternalStorageDirectory(), relative)
            if (!exists && !local.exists()) break
            if (++index > 10000) throw EpubFailure("folder")
        }
        // Store the exact selected book directory and only ancestors whose absence
        // was positively observed in a readable parent. Scoped storage may deny deletion.
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
        var parent = root
        for (part in path.dropLast(1)) {
            val child = File(parent, part)
            if (parent.list()?.contains(part) == false && child.canonicalFile == child.absoluteFile)
                created.add(Uri.fromFile(child).toString())
            else if (created.lastOrNull() == Uri.fromFile(parent).toString() && !child.exists() && child.canonicalFile == child.absoluteFile)
                created.add(Uri.fromFile(child).toString())
            parent = child
        }
        val book = File(root.parentFile, relative)
        if (book.canonicalFile == book.absoluteFile && book.path.startsWith(root.path + File.separator))
            created.add(Uri.fromFile(book).toString())
        directories.addAll(AudioDirectoryChain.local(root,book,1..12).map { Uri.fromFile(it).toString() })
        for (member in files) {
            check()
            val file=member.file
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, member.name)
                // MediaStore appends .m4a if this Android version has no .m4b mapping.
                // Keep the literal filename; BookFetch opens/shares M4B as audio/mp4.
                val mime = if (file.extension == "m4b")
                    android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension("m4b")
                        ?: "application/octet-stream"
                else audioMime(file)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = publicationCreate { resolver.insert(collection, values) }
            published.add(AudioOutputFile(uri.toString(), file.length()))
            checkPublishedName(uri,member.name)
            (resolver.openOutputStream(uri, "w") ?: throw EpubFailure("folder")).use { copyFile(file, it, check) }
        }
        for ((i,entry) in published.withIndex()) {
            check()
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(Uri.parse(entry.reference), values, null, null) != 1) throw EpubFailure("folder")
            checkPublishedName(Uri.parse(entry.reference),files[i].name)
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacyAudio(path: List<String>, files: List<AudioMember>, published: MutableList<AudioOutputFile>, created: MutableList<String>, directories: MutableList<String>,
        check: () -> Unit) {
        if (requiresLegacyPermission(null)) throw EpubFailure("folder")
        val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
        if (!root.isDirectory && !root.mkdirs()) throw EpubFailure("folder")
        var parent = root
        for (part in path.dropLast(1)) {
            check()
            val child = File(parent, part)
            if (child.canonicalFile != child.absoluteFile) throw EpubFailure("folder")
            if (!child.isDirectory) {
                if (!child.mkdir()) throw EpubFailure("folder")
                created.add(Uri.fromFile(child).toString())
            }
            if (child.canonicalFile != child.absoluteFile) throw EpubFailure("folder")
            parent = child
        }
        var index = 0
        var book: File
        do {
            check()
            book = File(parent, path.last() + if (index == 0) "" else " ($index)")
            if (++index > 10000) throw EpubFailure("folder")
        } while (!book.mkdir() && book.exists())
        if (!book.isDirectory || book.canonicalFile != book.absoluteFile) throw EpubFailure("folder")
        created.add(Uri.fromFile(book).toString())
        directories.addAll(AudioDirectoryChain.local(root,book,1..12).map { Uri.fromFile(it).toString() })
        for (member in files) {
            check()
            val file=member.file
            val target = File(book, member.name)
            if(target.canonicalFile!=target.absoluteFile) throw EpubFailure("folder")
            if (!publicationCreate { target.createNewFile() }) throw EpubFailure("folder")
            published.add(AudioOutputFile(Uri.fromFile(target).toString(), file.length()))
            target.outputStream().use { copyFile(file, it, check) }
        }
    }

    suspend fun saveAudioFolder(folder: String?, path: List<String>, files: List<File>,
        cover: File? = null, metadata: File? = null, merged: Boolean = false,
        jobId: String? = null, warning: String? = null, chapterTitles:List<String?> = emptyList(),
        check: () -> Unit): SavedEpub = withContext(Dispatchers.IO) {
        audioPublishLock.withLock {
            if (!hasAccess(folder) || path.size !in 2..3 ||
                path.any { it.isBlank() || !EpubArchive.safeName(it) || it.contains('/') } ||
                files.size !in 1..AudioLimits.MAX_CHAPTERS ||
                (merged && (files.size != 1 || files.single().name !in setOf("01.m4a","01.m4b","01.mp3"))) ||
                files.any { !it.isFile || !AudioOutput.isAudioName(it.name) ||
                    (!merged && it.extension == "m4b") ||
                    it.length() <= 0 }) throw EpubFailure("folder")
            if (cover != null && (!cover.isFile || cover.name != "cover.jpg" || cover.length() !in 1..AudioLimits.MAX_COVER_BYTES))
                throw EpubFailure("folder")
            if (metadata != null && (!metadata.isFile || metadata.name != "metadata.json" || metadata.length() !in 1..AudioMetadata.MAX_BYTES))
                throw EpubFailure("folder")
            val snapshot=jobId?.let { exportPlans[it] }
            if(snapshot!=null && snapshot.root!=folder) throw EpubFailure("folder")
            val plan=if(snapshot?.rule?.custom==true) try {
                AudioExportNaming.plan(snapshot,files.map { it.extension },merged,chapterTitles)
            } catch(_:IllegalArgumentException) { throw EpubFailure("folder") } else null
            val publishPath=plan?.folders ?: path
            val outputs=files.mapIndexed { i,file -> AudioMember(file,plan?.names?.get(i) ?: file.name) } +
                listOfNotNull(cover,metadata).map { AudioMember(it,it.name) }
            val expectedBytes = TransferBytes.sum(outputs.map { it.file.length() })
            val published = mutableListOf<AudioOutputFile>()
            val created = mutableListOf<String>()
            val directories = mutableListOf<String>()
            var success = false
            try {
                when {
                    folder != null -> saveSafAudio(folder, publishPath, outputs, published, created, directories, check)
                    Build.VERSION.SDK_INT >= 29 -> saveMediaAudio(publishPath, outputs, published, created, directories, check)
                    else -> saveLegacyAudio(publishPath, outputs, published, created, directories, check)
                }
                check()
                val bytes = TransferBytes.sum(published.map { it.bytes })
                if (bytes != expectedBytes) throw EpubFailure("folder")
                val result = SavedEpub(AudioOutput.encode(published,directories), bytes,warning)
                // The external result is already complete. Never roll it back
                // solely because writing the private receipt failed.
                success = true
                recordPublication(jobId,result)
                result
            } catch (e: CancellationException) { throw e }
            catch (e: EpubFailure) { throw e }
            catch (_: Exception) { throw EpubFailure("folder") }
            finally {
                // Roll back only entries created in this attempt; never recursively
                // remove a user-visible directory or files added by another app.
                if (!success) {
                    rollbackPublication(published) { entry ->
                        val uri = Uri.parse(entry.reference)
                        if (uri.scheme == "file") File(requireNotNull(uri.path)).delete()
                        else if (uri.authority == "media") resolver.delete(uri, null, null) == 1
                        else DocumentsContract.deleteDocument(resolver, uri)
                    }
                    pruneDirectories(created)
                }
            }
        }
    }

    private fun deleteAudioMember(entry: AudioOutputFile) {
        val uri = Uri.parse(entry.reference)
        when {
            uri.scheme == "content" && uri.authority == "media" -> {
                val parts = uri.pathSegments
                if (parts.size != 3 || parts[1] != "downloads" || parts[2].toLongOrNull() == null)
                    throw EpubFailure("delete_file")
                val exists = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor ->
                        if (!cursor.moveToFirst()) false
                        else {
                            if (!cursor.isNull(0) && cursor.getLong(0) != entry.bytes) throw EpubFailure("delete_file")
                            true
                        }
                    } ?: throw EpubFailure("delete_file")
                if (exists && resolver.delete(uri, null, null) != 1) throw EpubFailure("delete_file")
            }
            uri.scheme == "content" && DocumentsContract.isDocumentUri(app, uri) -> {
                val exists = resolver.query(uri, arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_MIME_TYPE),
                    null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) false
                    else {
                        if (cursor.getString(1) == DocumentsContract.Document.MIME_TYPE_DIR ||
                            (!cursor.isNull(0) && cursor.getLong(0) != entry.bytes)) throw EpubFailure("delete_file")
                        true
                    }
                } ?: throw EpubFailure("delete_file")
                if (exists && !DocumentsContract.deleteDocument(resolver, uri)) throw EpubFailure("delete_file")
            }
            uri.scheme == "file" && Build.VERSION.SDK_INT <= 28 -> {
                @Suppress("DEPRECATION")
                val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
                val file = File(uri.path ?: throw EpubFailure("delete_file"))
                val canonical = file.canonicalFile
                if (canonical != file.absoluteFile || !canonical.path.startsWith(root.path + File.separator) ||
                    !(file.name in setOf("cover.jpg","metadata.json") || AudioExportNaming.isPublishedName(file.name))) throw EpubFailure("delete_file")
                if (file.exists() && (!file.isFile || file.length() != entry.bytes || !file.delete()))
                    throw EpubFailure("delete_file")
            }
            else -> throw EpubFailure("delete_file")
        }
    }

    /** File.delete is non-recursive and refuses nonempty directories. Never
     * request broad storage access to clean up a folder. */
    @Suppress("DEPRECATION")
    private fun pruneLocalDirectory(uri: Uri) {
        val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
        val directory = File(uri.path ?: return)
        if (directory.canonicalFile != directory.absoluteFile ||
            !directory.path.startsWith(root.path + File.separator) ||
            directory.relativeTo(root).invariantSeparatorsPath.split('/').size !in 1..12 ||
            !directory.isDirectory) return
        directory.delete()
    }

    /** SAF providers can delete directories recursively. Check the actual
     * children immediately before deletion, and fail closed on unknown state. */
    private fun pruneSafDirectory(uri: Uri) {
        if (!DocumentsContract.isTreeUri(uri) || !DocumentsContract.isDocumentUri(app,uri)) return
        val id = DocumentsContract.getDocumentId(uri)
        if (id == DocumentsContract.getTreeDocumentId(uri)) return
        val type = resolver.query(uri,arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE),null,null,null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        if (type != DocumentsContract.Document.MIME_TYPE_DIR) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri,id)
        val empty = resolver.query(children,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),null,null,null)
            ?.use { !it.moveToFirst() && !it.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false) &&
                !it.extras.containsKey(DocumentsContract.EXTRA_ERROR) } == true
        if (empty) DocumentsContract.deleteDocument(resolver,uri)
    }

    private fun pruneDirectories(created: List<String>) {
        // Never scan or recursively remove folders. A provider can refuse
        // directory deletion; successful file deletion is not rolled back.
        for (reference in created.asReversed()) runCatching {
            val uri = Uri.parse(reference)
            when (uri.scheme) {
                "file" -> pruneLocalDirectory(uri)
                "content" -> pruneSafDirectory(uri)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun localDirectoryChain(book: File): List<String> {
        val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
        return AudioDirectoryChain.local(root, book).map { Uri.fromFile(it).toString() }
    }

    private fun safDirectoryChain(uri: Uri, member: Boolean): List<String> {
        if (!DocumentsContract.isTreeUri(uri) || !DocumentsContract.isDocumentUri(app, uri)) return emptyList()
        val root = DocumentsContract.getTreeDocumentId(uri)
        val leaf = DocumentsContract.getDocumentId(uri)
        val path = runCatching { DocumentsContract.findDocumentPath(resolver, uri)?.path }.getOrNull()
        val ids = AudioDirectoryChain.fromPath(path.orEmpty(), root, leaf, member).ifEmpty {
            // ExternalStorageProvider uses volume-relative document IDs. Some
            // devices do not implement findDocumentPath for tree documents.
            if (uri.authority == "com.android.externalstorage.documents")
                AudioDirectoryChain.external(root, leaf, member)
            else emptyList()
        }
        return ids.map { DocumentsContract.buildDocumentUriUsingTree(uri, it).toString() }
    }

    /** Recover the complete bounded directory chain from exact file references
     * before deleting them. Never search the storage tree by book or author name. */
    @Suppress("DEPRECATION")
    private fun oldDirectoryChain(members: List<AudioOutputFile>): List<String> {
        return runCatching {
            val chains = members.map { entry ->
                val uri = Uri.parse(entry.reference)
                when {
                    uri.scheme == "file" && Build.VERSION.SDK_INT <= 28 ->
                        File(uri.path ?: return emptyList()).parentFile?.let(::localDirectoryChain).orEmpty()
                    uri.scheme == "content" && uri.authority == "media" && Build.VERSION.SDK_INT >= 29 -> {
                        val relative = resolver.query(uri,arrayOf(MediaStore.MediaColumns.RELATIVE_PATH,MediaStore.MediaColumns.VOLUME_NAME),null,null,null)
                            ?.use { if (it.moveToFirst() && it.getString(1) == MediaStore.VOLUME_EXTERNAL_PRIMARY) it.getString(0) else null }
                        if (relative == null || !relative.startsWith(Environment.DIRECTORY_DOWNLOADS + "/")) emptyList()
                        else {
                            val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
                            localDirectoryChain(File(root.parentFile, relative.trimEnd('/')))
                        }
                    }
                    uri.scheme == "content" -> safDirectoryChain(uri, true)
                    else -> emptyList()
                }
            }
            chains.distinct().singleOrNull().orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun deletionDirectories(reference: String, members: List<AudioOutputFile>): List<String> {
        val recorded = AudioOutput.directories(reference)
        // v2 previously recorded only newly created directories, but its final
        // entry is the exact book folder. Expand it even if some files are gone.
        val expanded = runCatching {
            val book = Uri.parse(recorded.lastOrNull() ?: return@runCatching emptyList<String>())
            when (book.scheme) {
                "file" -> localDirectoryChain(File(book.path ?: return@runCatching emptyList<String>()))
                "content" -> safDirectoryChain(book, false)
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
        return expanded.ifEmpty { oldDirectoryChain(members) }.ifEmpty { recorded }
    }

    /** Delete only the exact persisted output reference; never search by title. */
    @Suppress("DEPRECATION")
    suspend fun deleteSavedOutput(reference: String, expectedBytes: Long) = withContext(Dispatchers.IO) {
        try {
            if (AudioOutput.isGroup(reference)) {
                val members = AudioOutput.decode(reference, expectedBytes)
                audioPublishLock.withLock {
                    val dirs = deletionDirectories(reference, members)
                    for (member in members) deleteAudioMember(member)
                    pruneDirectories(dirs)
                }
                return@withContext
            }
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
                    if (canonical != file.absoluteFile || !canonical.path.startsWith(directory.path + File.separator) ||
                        !(file.name.endsWith(".epub", ignoreCase = true) || file.name.endsWith(".fb2", ignoreCase = true) || file.name.endsWith(".cbz", ignoreCase = true) || file.name.endsWith(".pdf", ignoreCase = true) || file.name.endsWith(".zip", ignoreCase = true)) ||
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
