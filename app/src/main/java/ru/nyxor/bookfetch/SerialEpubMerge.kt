package ru.nyxor.bookfetch

import java.io.File
import java.net.URI
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.Element
import kotlinx.coroutines.CancellationException

/** Fixed diagnostic fields only. Never include input text, paths, URLs,
 * credentials, identifiers or exception messages. Episode 0 is output/setup. */
internal data class SerialMergeDiagnostic(val episode: Int,val stage: String,val reason: String,
    val item: Int=0,val kind: String="none",val referenced: Boolean=false,val caseMatch: Boolean=false)

internal object SerialEpubMerge {
    private const val OPF="http://www.idpf.org/2007/opf"
    private const val DC="http://purl.org/dc/elements/1.1/"
    private const val NCX="http://www.daisy.org/z3986/2005/ncx/"
    private const val CONTAINER="urn:oasis:names:tc:opendocument:xmlns:container"
    private fun fail(): Nothing = throw EpubFailure("serial_merge")
    private fun children(root: Element,ns: String,name: String)=EpubArchive.children(root,ns,name)
    private fun one(root: Element,ns: String,name: String)=children(root,ns,name).singleOrNull() ?: fail()
    private fun root(ns: String,name: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument().let { doc ->
            doc.createElementNS(ns,name).also { doc.appendChild(it) }
        }
    private fun Element.add(ns: String,name: String,value: String?=null): Element =
        ownerDocument.createElementNS(ns,name).also { el -> appendChild(el); if(value!=null) el.textContent=value }
    private fun Element.attrs(vararg values: Pair<String,String>): Element=apply {
        values.forEach { (key,value)->setAttribute(key,value) }
    }
    private fun xml(element: Element): ByteArray=java.io.ByteArrayOutputStream().use { out ->
        TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING,"UTF-8")
        }.transform(DOMSource(element.ownerDocument),StreamResult(out))
        out.toByteArray().also { if(it.size>1048576) fail() }
    }
    private fun encoded(path: String)=URI(null,null,path,null).rawPath
    // Exceptional recovery for a static EPUB 2 with a stale raster declaration.
    // Refuse ambiguous/encoded references rather than guessing or rewriting text.
    private val staticText=setOf("application/xhtml+xml","text/html","text/css","application/x-dtbncx+xml")
    private val raster=mapOf("jpg" to "image/jpeg","jpeg" to "image/jpeg","png" to "image/png","gif" to "image/gif")
    private val ambiguous=Regex("""[&\\\x00]|%[0-9a-f]{2}|<\s*(?:script|svg|object|iframe|embed|applet)\b|\bon[a-z]+\s*=|javascript\s*:|data\s*:|@import\b""",RegexOption.IGNORE_CASE)

    private fun unusedRaster(zip: ZipFile,pkg: Element,item: Element,opf: String,
        names: Set<String>,check: ()->Unit): Boolean {
        val filename=item.getAttribute("href")
        val id=item.getAttribute("id")
        if(item.attributes.length!=3 ||
            !filename.matches(Regex("""[A-Za-z0-9][A-Za-z0-9._-]*\.(?:jpe?g|png|gif)""",RegexOption.IGNORE_CASE)) ||
            raster[filename.substringAfterLast('.').lowercase(java.util.Locale.ROOT)]!=item.getAttribute("media-type")) return false
        val path=EpubCover.resource(opf,filename) ?: return false
        val members=zip.entries()
        while(members.hasMoreElements()) {
            check()
            if(members.nextElement().name.removeSuffix("/").equals(path,ignoreCase=true)) return false
        }
        val nodes=pkg.getElementsByTagName("*")
        for(i in -1 until nodes.length) {
            check()
            val node=if(i==-1) pkg else nodes.item(i) as Element
            if(node===item) continue
            val attrs=node.attributes
            for(j in 0 until attrs.length) {
                val attr=attrs.item(j)
                val value=attr.nodeValue.orEmpty()
                if(value==id || value.contains(filename,ignoreCase=true) ||
                    (attr.namespaceURI=="http://www.w3.org/XML/1998/namespace" && attr.localName=="base") ||
                    (attr.localName in setOf("href","src") && ambiguous.containsMatchIn(value))) return false
            }
        }
        val declared=linkedMapOf<String,String>()
        for(other in children(one(pkg,OPF,"manifest"),OPF,"item")) {
            check()
            if(other===item) continue
            val name=EpubCover.resource(opf,other.getAttribute("href")) ?: return false
            val media=other.getAttribute("media-type")
            if(name !in names || name in declared || (media !in staticText && media !in raster.values)) return false
            declared[name]=media
        }
        val ignored=setOf("mimetype","META-INF/container.xml",opf,"meta.json","meta_encrypted.json")
        if((names-declared.keys-ignored).isNotEmpty()) return false
        var total=0L
        for((name,media) in declared) {
            check()
            if(media !in staticText) continue
            val entry=zip.getEntry(name) ?: return false
            total+=entry.size
            if(entry.size !in 0L..1048576L || total>16L*1024*1024) return false
            val bytes=zip.getInputStream(entry).use { it.readBytes() }
            val content=try {
                Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            } catch(_: java.nio.charset.CharacterCodingException) { return false }
            if(content.contains(filename,ignoreCase=true) || ambiguous.containsMatchIn(content)) return false
        }
        return true
    }

    private data class Item(val path: String,val media: String,val id: String,val original: Element)
    fun merge(episodes: List<Pair<String,File>>,target: File,details: EpubDetails,source: String,
        diagnostic: (SerialMergeDiagnostic)->Unit={},
        check: ()->Unit={}): File {
        if(episodes.size !in 1..200 || target.exists()) {
            diagnostic(SerialMergeDiagnostic(0,"setup","invalid_target_or_count"))
            fail()
        }
        var episodeNumber=0
        var stage="setup"
        var rejection: String?=null
        var itemNumber=0
        var itemKind="none"
        var itemReferenced=false
        var itemCaseMatch=false
        fun reject(reason: String): Nothing {
            rejection=reason
            fail()
        }
        fun report(reason: String) {
            diagnostic(SerialMergeDiagnostic(episodeNumber,stage,rejection ?: reason,
                itemNumber,itemKind,itemReferenced,itemCaseMatch))
        }
        var success=false
        try {
        val pkg=root(OPF,"package").attrs("version" to "2.0","unique-identifier" to "serial-id")
        val md=pkg.add(OPF,"metadata")
        md.add(DC,"dc:identifier",source).attrs("id" to "serial-id")
        md.add(DC,"dc:title",details.title.ifBlank { "Serial" })
        md.add(DC,"dc:language",details.language.ifBlank { "und" })
        val manifest=pkg.add(OPF,"manifest")
        manifest.add(OPF,"item").attrs("id" to "ncx","href" to "toc.ncx","media-type" to "application/x-dtbncx+xml")
        val spine=pkg.add(OPF,"spine").attrs("toc" to "ncx")
        val toc=root(NCX,"ncx").attrs("version" to "2005-1")
        val head=toc.add(NCX,"head")
        head.add(NCX,"meta").attrs("name" to "dtb:uid","content" to source)
        val depthMeta=head.add(NCX,"meta").attrs("name" to "dtb:depth","content" to "1")
        head.add(NCX,"meta").attrs("name" to "dtb:totalPageCount","content" to "0")
        head.add(NCX,"meta").attrs("name" to "dtb:maxPageNumber","content" to "0")
        toc.add(NCX,"docTitle").add(NCX,"text",details.title.ifBlank { "Serial" })
        val nav=toc.add(NCX,"navMap")
        val rights=linkedSetOf<String>()
        val playOrders=linkedMapOf<String,Int>()
        var navCount=0
        var depth=1
        var count=0
        var expanded=0L
        var cover=false
        fun addNav(parent: Element,label: String,href: String,level: Int): Element {
            check()
            if(level>20 || ++navCount>10000) reject("navigation_limit")
            depth=maxOf(depth,level)
            val order=playOrders.getOrPut(href){playOrders.size+1}
            val node=parent.add(NCX,"navPoint").attrs("id" to ("n"+navCount),"playOrder" to order.toString())
            node.add(NCX,"navLabel").add(NCX,"text",label)
            node.add(NCX,"content").attrs("src" to href)
            return node
        }
            stage="output_open"
            ZipOutputStream(target.outputStream().buffered()).use { out ->
                fun write(path: String,bytes: ByteArray,stored: Boolean=false) {
                    if(++count>5000 || bytes.size>300L*1024*1024-expanded) throw EpubFailure("epub_limit")
                    expanded+=bytes.size
                    val entry=ZipEntry(path)
                    if(stored) {
                        entry.method=ZipEntry.STORED
                        entry.size=bytes.size.toLong()
                        entry.compressedSize=entry.size
                        entry.crc=CRC32().apply { update(bytes) }.value
                    }
                    out.putNextEntry(entry);out.write(bytes);out.closeEntry()
                }
                write("mimetype","application/epub+zip".toByteArray(),true)
                write("META-INF/container.xml","""<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
                episodes.forEachIndexed { index,(title,file) ->
                    episodeNumber=index+1
                    stage="archive"
                    check()
                    EpubArchive.validate(file,check)
                    val prefix="e"+(index+1).toString().padStart(3,'0')+"/"
                    ZipFile(file).use { zip ->
                        stage="container"
                        val container=EpubArchive.xml(zip,"META-INF/container.xml")
                        val rootfile=one(one(container,CONTAINER,"rootfiles"),CONTAINER,"rootfile")
                        if(rootfile.getAttribute("media-type")!="application/oebps-package+xml") reject("rootfile_media")
                        val opf=rootfile.getAttribute("full-path")
                        stage="package"
                        val old=EpubArchive.xml(zip,opf)
                        if(old.namespaceURI!=OPF || old.localName!="package") reject("package_root")
                        val version=old.getAttribute("version")
                        if(!version.startsWith("2.")) reject(if(version.startsWith("3.")) "epub3_unsupported" else "package_version")
                        val oldMd=one(old,OPF,"metadata")
                        val oldManifest=one(old,OPF,"manifest")
                        val oldSpine=one(old,OPF,"spine")
                        children(oldMd,DC,"rights").map { it.textContent.trim() }.filter { it.isNotBlank() }.forEach {
                            if(rights.add(it)) md.add(DC,"dc:rights",it)
                        }
                        stage="manifest"
                        val items=linkedMapOf<String,Item>()
                        val seenIds=mutableSetOf<String>()
                        val sourceItems=children(oldManifest,OPF,"item")
                        // Use the enumerated central-directory names. Android ZipFile.getEntry
                        // may resolve a directory when queried without its trailing slash and
                        // return the requested name rather than the stored entry name.
                        val fileNames=mutableSetOf<String>()
                        val directoryNames=mutableSetOf<String>()
                        val members=zip.entries()
                        while(members.hasMoreElements()) {
                            check()
                            val member=members.nextElement()
                            if(member.isDirectory) directoryNames.add(member.name.removeSuffix("/"))
                            else fileNames.add(member.name)
                        }
                        // Fixed classifications only; never log an actual ID, media value or path.
                        val referencedIds=children(oldSpine,OPF,"itemref").map { it.getAttribute("idref") }.toMutableSet()
                        referencedIds.add(oldSpine.getAttribute("toc"))
                        referencedIds.addAll(children(oldMd,OPF,"meta").filter { it.getAttribute("name")=="cover" }
                            .map { it.getAttribute("content") })
                        sourceItems.forEach { node ->
                            for(attr in listOf("fallback","fallback-style")) {
                                if(node.hasAttribute(attr)) referencedIds.add(node.getAttribute(attr))
                            }
                        }
                        sourceItems.forEachIndexed { i,item ->
                            check()
                            itemNumber=i+1
                            itemCaseMatch=false
                            val id=item.getAttribute("id")
                            val media=item.getAttribute("media-type")
                            itemKind=when {
                                media.isBlank() -> "blank"
                                media in setOf("application/xhtml+xml","text/html") -> "text"
                                media=="application/x-dtbncx+xml" -> "ncx"
                                media=="text/css" -> "style"
                                media.startsWith("image/") -> "image"
                                media.startsWith("font/") || media in setOf("application/vnd.ms-opentype","application/font-sfnt","application/x-font-ttf","application/font-woff") -> "font"
                                else -> "other"
                            }
                            itemReferenced=id.isNotBlank() && id in referencedIds
                            val path=EpubCover.resource(opf,item.getAttribute("href")) ?: reject("manifest_href")
                            if(id.isBlank()) reject("manifest_id_blank")
                            if(!seenIds.add(id)) reject("manifest_id_duplicate")
                            if(media.isBlank()) reject("manifest_media_blank")
                            if(path==opf) reject("manifest_self_package")
                            if(path=="mimetype") reject("manifest_mimetype")
                            if(path=="META-INF/container.xml") reject("manifest_container")
                            if(path in directoryNames) reject("manifest_directory")
                            if(path !in fileNames) {
                                // A hint, not a repair: never change archive case or guess the intended resource.
                                itemCaseMatch=fileNames.any { candidate ->
                                    check()
                                    candidate.equals(path,ignoreCase=true)
                                }
                                if(!itemCaseMatch && !itemReferenced && unusedRaster(zip,old,item,opf,fileNames,check)) return@forEachIndexed
                                reject("manifest_resource_missing")
                            }
                            items[id]=Item(path,media,"e"+(index+1)+"_"+(i+1),item)
                        }
                        itemNumber=0
                        itemKind="none"
                        itemReferenced=false
                        itemCaseMatch=false
                        stage="toc_reference"
                        val tocId=oldSpine.getAttribute("toc")
                        val tocItem=items[tocId] ?: reject("ncx_missing")
                        if(tocItem.media!="application/x-dtbncx+xml") reject("ncx_media")
                        if(items.values.count { it.path==tocItem.path }!=1) reject("ncx_duplicate_path")
                        stage="manifest_mapping"
                        val textPaths=mutableSetOf<String>()
                        for((id,item) in items) {
                            if(id==tocId) continue
                            val entry=manifest.add(OPF,"item").attrs("id" to item.id,
                                "href" to encoded(prefix+item.path),"media-type" to item.media)
                            for(attr in listOf("fallback","fallback-style")) {
                                if(item.original.hasAttribute(attr)) {
                                    val oldId=item.original.getAttribute(attr)
                                    if(oldId==tocId) reject("fallback_ncx")
                                    entry.setAttribute(attr,items[oldId]?.id ?: reject("fallback_missing"))
                                }
                            }
                            if(item.media in setOf("application/xhtml+xml","text/html")) textPaths.add(item.path)
                        }
                        stage="spine"
                        var first: String?=null
                        for(ref in children(oldSpine,OPF,"itemref")) {
                            val item=items[ref.getAttribute("idref")] ?: reject("spine_reference")
                            if(item.path !in textPaths) reject("spine_media")
                            if(first==null) first=item.path
                            val newRef=spine.add(OPF,"itemref").attrs("idref" to item.id)
                            val linear=ref.getAttribute("linear")
                            if(linear in setOf("yes","no")) newRef.setAttribute("linear",linear)
                        }
                        val parent=addNav(nav,(index+1).toString()+". "+title.ifBlank { "Episode "+(index+1) },
                            encoded(prefix+(first ?: reject("spine_empty"))),1)
                        stage="ncx_xml"
                        val originalToc=EpubArchive.xml(zip,tocItem.path)
                        if(originalToc.namespaceURI!=NCX || originalToc.localName!="ncx") reject("ncx_root")
                        stage="navigation"
                        fun copyNav(from: Element,to: Element,level: Int) {
                            for(node in children(from,NCX,"navPoint")) {
                                val label=one(one(node,NCX,"navLabel"),NCX,"text").textContent
                                val raw=one(node,NCX,"content").getAttribute("src")
                                if(raw.isBlank()) reject("navigation_empty_href")
                                val uri=try { URI(raw) } catch(_: java.net.URISyntaxException) { reject("navigation_uri") }
                                if(uri.isAbsolute || uri.rawAuthority!=null || uri.rawQuery!=null) reject("navigation_external")
                                val path=if(uri.rawPath.isNullOrEmpty()) tocItem.path else
                                    EpubCover.resource(tocItem.path,uri.rawPath) ?: reject("navigation_path")
                                if(path !in textPaths) reject("navigation_target")
                                val href=encoded(prefix+path)+(uri.rawFragment?.let { "#"+it } ?: "")
                                copyNav(node,addNav(to,label.ifBlank { "Section" },href,level),level+1)
                            }
                        }
                        copyNav(one(originalToc,NCX,"navMap"),parent,2)
                        stage="cover"
                        if(!cover && EpubCover.normalize(zip,opf,old,oldMd)) {
                            val id=children(oldMd,OPF,"meta").firstOrNull { it.getAttribute("name")=="cover" }?.getAttribute("content")
                            val coverItem=items[id]
                            if(coverItem!=null && id!=tocId) {
                                md.add(OPF,"meta").attrs("name" to "cover","content" to coverItem.id)
                                cover=true
                            }
                        }
                        stage="resources"
                        val manifestPaths=items.values.map { it.path }.toSet()
                        val entries=zip.entries()
                        val buffer=ByteArray(65536)
                        while(entries.hasMoreElements()) {
                            check()
                            val entry=entries.nextElement()
                            if(entry.isDirectory || entry.name in setOf("mimetype","META-INF/container.xml",opf,tocItem.path)) continue
                            if(entry.name !in manifestPaths && entry.name.substringAfterLast('/') in setOf("meta.json","meta_encrypted.json")) continue
                            val name="OEBPS/"+prefix+entry.name
                            if(!EpubArchive.safeName(name) || ++count>5000 || entry.size>300L*1024*1024-expanded) throw EpubFailure("epub_limit")
                            expanded+=entry.size
                            out.putNextEntry(ZipEntry(name))
                            zip.getInputStream(entry).use { input ->
                                while(true) { check();val n=input.read(buffer);if(n<0) break;out.write(buffer,0,n) }
                            }
                            out.closeEntry()
                        }
                    }
                }
                episodeNumber=0
                stage="serialize_opf"
                depthMeta.setAttribute("content",depth.toString())
                write("OEBPS/content.opf",xml(pkg))
                stage="serialize_ncx"
                write("OEBPS/toc.ncx",xml(toc))
                stage="output_close"
            }
            stage="output_validate"
            EpubArchive.validate(target,check)
            success=true
            return target
        } catch(e: CancellationException) { throw e }
        catch(e: EpubFailure) {
            // Only internal fixed error codes, never the exception message.
            val safeCode=if(e.code in setOf("serial_merge","epub_limit","epub_unsafe","protected",
                "epub_crc","epub_container","epub_package","epub_mime_missing","epub_mime","epub_zip")) e.code else "epub_failure"
            report(safeCode)
            throw e
        }
        catch(e: Exception) {
            report(when(e) {
                is org.xml.sax.SAXException -> "xml_parse"
                is javax.xml.transform.TransformerException -> "xml_transform"
                is javax.xml.parsers.ParserConfigurationException -> "xml_configuration"
                is java.net.URISyntaxException -> "uri_syntax"
                is java.io.IOException -> "io"
                is IllegalArgumentException -> "invalid_argument"
                else -> "unexpected"
            })
            fail()
        }
        finally { if(!success) target.delete() }
    }
}
