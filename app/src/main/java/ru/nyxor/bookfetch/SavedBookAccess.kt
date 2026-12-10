package ru.nyxor.bookfetch

import android.content.ClipData
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.provider.MediaStore
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale
import ru.nyxor.bookfetch.provider.EbookFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun savedKindLabel(job: DownloadJobEntity): Int = when {
    job.isAudio -> R.string.kind_audio
    job.isSerial -> R.string.kind_serial
    job.isComic -> R.string.kind_comic
    else -> R.string.kind_text
}

internal data class SavedBookMember(val uri: Uri,val name: String,val mime: String,val bytes: Long,
    val originalAudioZip: Boolean = false)
internal data class SavedBookMembers(val files: List<SavedBookMember>,val missing: Boolean)

internal enum class SavedOutputPresence {
    PRESENT, MISSING, PARTIAL, UNKNOWN;
    val allowsRedownload: Boolean get() = this==MISSING || this==PARTIAL
}

internal object SavedBookAccess {
    /** Metadata only. A null cursor, invalid reference, inaccessible volume or
     * revoked grant is not evidence that the file has been deleted. */
    private fun entryPresence(context: Context,entry: AudioOutputFile): SavedOutputPresence {
        return try {
            val uri=Uri.parse(entry.reference)
            require(uri.encodedQuery==null && uri.encodedFragment==null && uri.userInfo==null)
            when(uri.scheme) {
                "content" -> {
                    if(uri.authority=="media") {
                        val parts=uri.pathSegments
                        require(Build.VERSION.SDK_INT>=29 && parts.size==3 && parts[1]=="downloads" &&
                            (parts[2].toLongOrNull() ?: -1)>0)
                        val volumes=MediaStore.getExternalVolumeNames(context)
                        if(volumes.isEmpty() || (parts[0]!="external" && parts[0] !in volumes))
                            return SavedOutputPresence.UNKNOWN
                    } else {
                        require(DocumentsContract.isDocumentUri(context,uri))
                        // A revoked SAF grant may look like an empty query on some providers.
                        if(context.checkUriPermission(uri,Process.myPid(),Process.myUid(),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION)!=PackageManager.PERMISSION_GRANTED)
                            return SavedOutputPresence.UNKNOWN
                    }
                    context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)
                        ?.use { if(it.moveToFirst()) SavedOutputPresence.PRESENT else SavedOutputPresence.MISSING }
                        ?: SavedOutputPresence.UNKNOWN
                }
                "file" -> {
                    require(Build.VERSION.SDK_INT<=28 && uri.authority.isNullOrEmpty())
                    @Suppress("DEPRECATION")
                    val root=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
                    val file=File(requireNotNull(uri.path))
                    require(file.absoluteFile==file.canonicalFile && file.path.startsWith(root.path+File.separator))
                    if(!root.isDirectory || !root.canRead()) return SavedOutputPresence.UNKNOWN
                    try {
                        if(Files.readAttributes(file.toPath(),BasicFileAttributes::class.java).isRegularFile)
                            SavedOutputPresence.PRESENT else SavedOutputPresence.MISSING
                    } catch(_: NoSuchFileException) { SavedOutputPresence.MISSING }
                }
                else -> SavedOutputPresence.UNKNOWN
            }
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { SavedOutputPresence.UNKNOWN }
    }

    /** Group entries include recorded audio sidecars; do not scan unrecorded paths. */
    suspend fun presence(context: Context,job: DownloadJobEntity): SavedOutputPresence=withContext(Dispatchers.IO) {
        try {
            var present=false
            var missing=false
            for(entry in recordedFiles(job)) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                when(entryPresence(context,entry)) {
                    SavedOutputPresence.PRESENT -> present=true
                    SavedOutputPresence.MISSING -> missing=true
                    else -> return@withContext SavedOutputPresence.UNKNOWN
                }
            }
            when {
                missing && present -> SavedOutputPresence.PARTIAL
                missing -> SavedOutputPresence.MISSING
                present -> SavedOutputPresence.PRESENT
                else -> SavedOutputPresence.UNKNOWN
            }
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { SavedOutputPresence.UNKNOWN }
    }

    fun mime(name: String,audio: Boolean,comic: Boolean=false,ebookFormat: String?=null, audioZip: Boolean=false): String? {
        if (ebookFormat != null) {
            val format=EbookFormat.fromId(ebookFormat) ?: return null
            return format.mediaType.takeIf { !audio && comic == (format == EbookFormat.PDF) &&
                name.length > format.extension.length && name.endsWith(format.extension,ignoreCase=true) }
        }
        return when(name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "epub" -> if(!audio && !comic) "application/epub+zip" else null
            "cbz" -> if(!audio && comic) "application/vnd.comicbook+zip" else null
            "pdf" -> if(!audio && comic) "application/pdf" else null
            "zip" -> if(audio && !comic && audioZip && name.length > 4 && !name.endsWith(".fb2.zip",ignoreCase=true)) "application/zip" else null
            "mp3" -> if(audio) "audio/mpeg" else null
            "m4a","m4b" -> if(audio) "audio/mp4" else null
            else -> null
        }
    }

    private fun recordedFiles(job: DownloadJobEntity): List<AudioOutputFile> {
        require(job.state==QueueStates.COMPLETED && job.bytesDownloaded>0)
        val ref=requireNotNull(job.outputUri)
        require(ref.isNotBlank())
        return if(AudioOutput.isGroup(ref)) {
            require(job.isAudio)
            AudioOutput.decode(ref,job.bytesDownloaded)
        } else listOf(AudioOutputFile(ref,job.bytesDownloaded))
    }

    private fun readMember(context: Context,entry: AudioOutputFile,audio: Boolean,comic: Boolean,ebookFormat: String?,audioZip: Boolean): SavedBookMember? {
        val uri=Uri.parse(entry.reference)
        val name: String
        val safeUri: Uri
        val resolver=context.contentResolver
        when(uri.scheme) {
            "content" -> {
                require(uri.encodedQuery==null && uri.encodedFragment==null && uri.userInfo==null)
                if(uri.authority=="media") {
                    val parts=uri.pathSegments
                    require(parts.size==3 && parts[1]=="downloads" && (parts[2].toLongOrNull() ?: -1)>0)
                } else require(DocumentsContract.isDocumentUri(context,uri))
                val fields=arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
                name=resolver.query(uri,fields,null,null,null)?.use { cursor ->
                    require(cursor.moveToFirst())
                    if(!cursor.isNull(1)) require(cursor.getLong(1)==entry.bytes)
                    cursor.getString(0)
                } ?: throw EpubFailure("folder")
                safeUri=uri
            }
            "file" -> {
                require(Build.VERSION.SDK_INT<=28 && uri.authority.isNullOrEmpty() &&
                    uri.encodedQuery==null && uri.encodedFragment==null)
                @Suppress("DEPRECATION")
                val root=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
                val file=File(requireNotNull(uri.path))
                require(file.absoluteFile==file.canonicalFile && file.path.startsWith(root.path+File.separator))
                require(file.isFile && file.length()==entry.bytes)
                name=file.name
                if(audio && name in setOf("cover.jpg","metadata.json")) return null
                safeUri=FileProvider.getUriForFile(context,context.packageName+".savedfiles",file)
            }
            else -> throw EpubFailure("folder")
        }
        // Sidecars are not playable and must never be granted to a reader/player.
        if(audio && name in setOf("cover.jpg","metadata.json")) return null
        require(name.isNotBlank() && name.length<=500 && name.none { it.isISOControl() || it=='/' || it=='\\' })
        val media=mime(name,audio,comic,ebookFormat,audioZip) ?: throw EpubFailure("folder")
        if (audioZip && media != "application/zip") throw EpubFailure("folder")
        return SavedBookMember(safeUri,name,media,entry.bytes,originalAudioZip=audioZip)
    }

    suspend fun inspect(context: Context,job: DownloadJobEntity): SavedBookMembers=withContext(Dispatchers.IO) {
        val audio=job.isAudio
        val audioZip=audio && job.providerId=="litres" && job.audioQuality=="zip_with_mp3"
        if (audioZip) require(!AudioOutput.isGroup(requireNotNull(job.outputUri)))
        var missing=false
        val files=recordedFiles(job).mapNotNull { entry ->
            try { readMember(context,entry,audio,job.isComic,job.ebookFormat,audioZip) }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { missing=true;null }
        }
        SavedBookMembers(files,missing)
    }

    suspend fun verify(context: Context,member: SavedBookMember): Boolean=withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openFileDescriptor(member.uri,"r")?.use { fd ->
                val size=fd.statSize
                size<0 || size==member.bytes
            } ?: false
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { false }
    }

    private fun validateIntentMember(member: SavedBookMember) {
        require(member.uri.scheme=="content")
        if (member.originalAudioZip) {
            require(member.mime == "application/zip" && mime(member.name,true,audioZip=true) == member.mime)
            require(!member.name.endsWith(".fb2.zip",ignoreCase=true))
            return
        }
        require(member.mime in setOf("application/epub+zip","application/vnd.comicbook+zip","application/pdf","audio/mpeg","audio/mp4") ||
            (member.mime == EbookFormat.FB2.mediaType && mime(member.name,false,false,EbookFormat.FB2.id) == member.mime) ||
            (member.mime == EbookFormat.FB2_ZIP.mediaType && mime(member.name,false,false,EbookFormat.FB2_ZIP.id) == member.mime))
    }

    fun viewIntent(member: SavedBookMember): Intent {
        validateIntentMember(member)
        return Intent(Intent.ACTION_VIEW).setDataAndType(member.uri,member.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData=ClipData.newRawUri("BookFetch",member.uri) }
    }

    fun shareIntent(member: SavedBookMember): Intent {
        validateIntentMember(member)
        val send=Intent(Intent.ACTION_SEND).setType(member.mime)
            .putExtra(Intent.EXTRA_STREAM,member.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData=ClipData.newRawUri("BookFetch",member.uri) }
        return Intent.createChooser(send,null)
    }
}
