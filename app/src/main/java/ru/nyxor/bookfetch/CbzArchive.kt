package ru.nyxor.bookfetch

import android.graphics.BitmapFactory
import java.io.File
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import kotlinx.coroutines.CancellationException
import org.w3c.dom.Element

/** Preserve original page payloads, names and archive order; omit only verified preview variants. Never extract files. */
internal object CbzArchive {
    private const val MAX_EXPANDED = 300L*1024*1024
    private const val MAX_IMAGE = 32L*1024*1024
    private const val MAX_PIXELS = 32_000_000L
    private const val MAX_ENTRIES = 5000
    private val types=mapOf("jpg" to "image/jpeg","jpeg" to "image/jpeg","png" to "image/png",
        "webp" to "image/webp","gif" to "image/gif")

    private fun media(name: String): String? =
        if(name.startsWith("__MACOSX/")) null else types[name.substringAfterLast('.', "").lowercase(Locale.ROOT)]

    // Observed source convention: page00000000.jpeg and
    // preview/page00000000_preview.jpeg. Never infer identity from pixel
    // similarity, file size, alternating positions or a generic preview folder.
    private val previewName = Regex("preview/(page[0-9]{8})_preview[.](jpeg|jpg)")

    private fun bounds(zip: ZipFile, entry: ZipEntry): Pair<Int,Int>? {
        val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        zip.getInputStream(entry).use { BitmapFactory.decodeStream(it,null,options) }
        return if(options.outMimeType=="image/jpeg" && options.outWidth>0 && options.outHeight>0 &&
            options.outWidth.toLong()*options.outHeight<=MAX_PIXELS) options.outWidth to options.outHeight else null
    }

    /** Called only after full ZIP validation (including discarded preview CRCs).
     * A preview is redundant only when the exact original exists, both axes
     * are smaller, and aspect ratios agree within integer resize rounding. */
    fun redundantPreviews(zip: ZipFile, check: ()->Unit = {}): Set<String> {
        val redundant=mutableSetOf<String>()
        val entries=zip.entries()
        while(entries.hasMoreElements()) {
            check()
            val preview=entries.nextElement()
            if(preview.isDirectory) continue
            val match=previewName.matchEntire(preview.name) ?: continue
            val original=zip.getEntry(match.groupValues[1]+"."+match.groupValues[2]) ?: continue
            if(original.isDirectory || original.size !in 1..MAX_IMAGE || preview.size !in 1..MAX_IMAGE) continue
            val (ow,oh)=bounds(zip,original) ?: continue
            val (pw,ph)=bounds(zip,preview) ?: continue
            if(pw<ow && ph<oh && kotlin.math.abs(ow.toLong()*ph-oh.toLong()*pw)<=maxOf(ow,oh).toLong())
                redundant.add(preview.name)
        }
        return redundant
    }

    fun pageEntries(zip: ZipFile, check: ()->Unit = {}): List<ZipEntry> {
        val excluded=redundantPreviews(zip,check)
        return zip.entries().asSequence().filter {
            check()
            !it.isDirectory && media(it.name)!=null && it.name !in excluded
        }.toList()
    }

    private fun image(zip: ZipFile, entry: ZipEntry, mime: String) {
        if(entry.size !in 1..MAX_IMAGE) throw EpubFailure("epub_limit")
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        zip.getInputStream(entry).use { BitmapFactory.decodeStream(it,null,bounds) }
        val pixels=bounds.outWidth.toLong()*bounds.outHeight
        if(bounds.outWidth<=0 || bounds.outHeight<=0 || pixels>MAX_PIXELS || bounds.outMimeType!=mime)
            throw EpubFailure("cbz_invalid")
        var sample=1
        while(pixels/(sample.toLong()*sample)>1_000_000) sample*=2
        val options=BitmapFactory.Options().apply { inSampleSize=sample }
        val bitmap=zip.getInputStream(entry).use { BitmapFactory.decodeStream(it,null,options) }
            ?: throw EpubFailure("cbz_invalid")
        bitmap.recycle()
    }

    fun validate(file: File, check: () -> Unit = {}): Int = inspect(file,true,check)

    private fun inspect(file: File, decode: Boolean, check: () -> Unit): Int {
        if(file.length() !in 1..EpubArchive.MAX_BYTES) throw EpubFailure("epub_limit")
        try {
            ZipFile(file).use { zip ->
                val names=mutableSetOf<String>()
                var count=0
                var pages=0
                var expanded=0L
                val buffer=ByteArray(65536)
                val entries=zip.entries()
                while(entries.hasMoreElements()) {
                    check()
                    val entry=entries.nextElement()
                    val lower=entry.name.removeSuffix("/").lowercase(Locale.ROOT)
                    if(++count>MAX_ENTRIES) throw EpubFailure("epub_limit")
                    if(!EpubArchive.safeName(entry.name) || !names.add(lower)) throw EpubFailure("epub_unsafe")
                    if(lower.substringAfterLast('/') in setOf("encryption.xml","rights.xml","license.lcpl"))
                        throw EpubFailure("protected")
                    if(lower=="meta-inf/container.xml" || lower=="mimetype" || lower.endsWith(".opf"))
                        throw EpubFailure("cbz_invalid")
                    if(entry.size<0 || entry.size>MAX_EXPANDED-expanded) throw EpubFailure("epub_limit")
                    if(entry.isDirectory) {
                        if(entry.size!=0L) throw EpubFailure("cbz_invalid")
                        continue
                    }
                    val mime=media(entry.name)
                    if(mime!=null && entry.size !in 1..MAX_IMAGE) throw EpubFailure("epub_limit")
                    var size=0L
                    val crc=CRC32()
                    zip.getInputStream(entry).use { input ->
                        while(true) {
                            check()
                            val n=input.read(buffer)
                            if(n<0) break
                            size+=n
                            expanded+=n
                            if(size>entry.size || expanded>MAX_EXPANDED) throw EpubFailure("epub_limit")
                            crc.update(buffer,0,n)
                        }
                    }
                    if(size!=entry.size || crc.value!=entry.crc) throw EpubFailure("epub_crc")
                    if(mime!=null) {
                        if(decode) image(zip,entry,mime)
                        pages++
                    }
                }
                if(pages==0) throw EpubFailure("cbz_invalid")
                return pageEntries(zip,check).size.also { if(it==0) throw EpubFailure("cbz_invalid") }
            }
        } catch(e: EpubFailure) { throw e }
        catch(e: CancellationException) { throw e }
        catch(_: Exception) { throw EpubFailure("cbz_invalid") }
    }

    fun prepare(file: File, details: EpubDetails, sourceUrl: String, fallbackTitle: String,
                check: () -> Unit): PreparedBook {
        val pageCount=inspect(file,false,check)
        val temp=File.createTempFile("cbz-meta-",".part",file.parentFile)
        var success=false
        try {
            ZipFile(file).use { zip ->
                val excluded=redundantPreviews(zip,check)
                val existing=zip.entries().asSequence().firstOrNull { it.name.equals("ComicInfo.xml",true) }
                val root=if(existing!=null) EpubArchive.xml(zip,existing.name) else
                    DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument().let { doc ->
                        doc.createElement("ComicInfo").also { doc.appendChild(it) }
                    }
                if(root.tagName!="ComicInfo" || !root.namespaceURI.isNullOrEmpty())
                    throw EpubFailure("cbz_invalid")
                fun put(tag: String,value: String) {
                    if(value.isBlank()) return
                    val children=(0 until root.childNodes.length).mapNotNull { root.childNodes.item(it) as? Element }
                        .filter { it.tagName==tag }
                    if(children.size>1) throw EpubFailure("cbz_invalid")
                    val el=children.singleOrNull() ?: root.ownerDocument.createElement(tag).also { root.appendChild(it) }
                    el.textContent=value
                }
                val title=details.title.ifBlank { fallbackTitle }
                put("Title",title)
                put("Writer",details.authors.joinToString(", "))
                put("Summary",details.annotation)
                put("Publisher",details.publishers.joinToString(", "))
                put("Genre",details.genres.joinToString(", "))
                put("LanguageISO",details.language)
                put("Web",sourceUrl)
                put("PageCount",pageCount.toString())
                details.series.singleOrNull()?.let { put("Series",it.title); put("Number",it.position) }
                val xml=java.io.ByteArrayOutputStream()
                TransformerFactory.newInstance().newTransformer().apply {
                    setOutputProperty(OutputKeys.ENCODING,"UTF-8")
                }.transform(DOMSource(root.ownerDocument),StreamResult(xml))
                if(xml.size()>1048576) throw EpubFailure("cbz_invalid")
                ZipOutputStream(temp.outputStream().buffered()).use { dst ->
                    val entries=zip.entries()
                    val buffer=ByteArray(65536)
                    while(entries.hasMoreElements()) {
                        check()
                        val e=entries.nextElement()
                        if(e.name.equals("ComicInfo.xml",true) || e.name in excluded) continue
                        dst.putNextEntry(ZipEntry(e.name))
                        if(!e.isDirectory) zip.getInputStream(e).use { input ->
                            while(true) {
                                check()
                                val n=input.read(buffer)
                                if(n<0) break
                                dst.write(buffer,0,n)
                            }
                        }
                        dst.closeEntry()
                    }
                    dst.putNextEntry(ZipEntry("ComicInfo.xml"))
                    xml.writeTo(dst)
                    dst.closeEntry()
                }
                if(inspect(temp,false,check)!=pageCount) throw EpubFailure("cbz_invalid")
                success=true
                return PreparedBook(temp,EpubMetadata.fileStem(title,details.authors))
            }
        } catch(e: EpubFailure) { throw e }
        catch(e: CancellationException) { throw e }
        catch(_: Exception) { throw EpubFailure("cbz_invalid") }
        finally { if(!success) temp.delete() }
    }
}
