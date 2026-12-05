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
    private data class Item(val path: String,val media: String,val id: String,val original: Element)
    fun merge(episodes: List<Pair<String,File>>,target: File,details: EpubDetails,source: String,
        check: ()->Unit={}): File {
        if(episodes.size !in 1..200 || target.exists()) fail()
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
        var success=false
        fun addNav(parent: Element,label: String,href: String,level: Int): Element {
            check()
            if(level>20 || ++navCount>10000) fail()
            depth=maxOf(depth,level)
            val order=playOrders.getOrPut(href){playOrders.size+1}
            val node=parent.add(NCX,"navPoint").attrs("id" to ("n"+navCount),"playOrder" to order.toString())
            node.add(NCX,"navLabel").add(NCX,"text",label)
            node.add(NCX,"content").attrs("src" to href)
            return node
        }
        try {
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
                    check()
                    EpubArchive.validate(file,check)
                    val prefix="e"+(index+1).toString().padStart(3,'0')+"/"
                    ZipFile(file).use { zip ->
                        val container=EpubArchive.xml(zip,"META-INF/container.xml")
                        val rootfile=one(one(container,CONTAINER,"rootfiles"),CONTAINER,"rootfile")
                        if(rootfile.getAttribute("media-type")!="application/oebps-package+xml") fail()
                        val opf=rootfile.getAttribute("full-path")
                        val old=EpubArchive.xml(zip,opf)
                        if(old.namespaceURI!=OPF || old.localName!="package" || !old.getAttribute("version").startsWith("2.")) fail()
                        val oldMd=one(old,OPF,"metadata")
                        val oldManifest=one(old,OPF,"manifest")
                        val oldSpine=one(old,OPF,"spine")
                        children(oldMd,DC,"rights").map { it.textContent.trim() }.filter { it.isNotBlank() }.forEach {
                            if(rights.add(it)) md.add(DC,"dc:rights",it)
                        }
                        val items=linkedMapOf<String,Item>()
                        children(oldManifest,OPF,"item").forEachIndexed { i,item ->
                            val id=item.getAttribute("id")
                            val path=EpubCover.resource(opf,item.getAttribute("href")) ?: fail()
                            val media=item.getAttribute("media-type")
                            if(id.isBlank() || id in items || media.isBlank() || zip.getEntry(path)?.isDirectory!=false ||
                                path==opf || path=="mimetype" || path=="META-INF/container.xml") fail()
                            items[id]=Item(path,media,"e"+(index+1)+"_"+(i+1),item)
                        }
                        val tocId=oldSpine.getAttribute("toc")
                        val tocItem=items[tocId] ?: fail()
                        if(tocItem.media!="application/x-dtbncx+xml") fail()
                        if(items.values.count { it.path==tocItem.path }!=1) fail()
                        val textPaths=mutableSetOf<String>()
                        for((id,item) in items) {
                            if(id==tocId) continue
                            val entry=manifest.add(OPF,"item").attrs("id" to item.id,
                                "href" to encoded(prefix+item.path),"media-type" to item.media)
                            for(attr in listOf("fallback","fallback-style")) {
                                if(item.original.hasAttribute(attr)) {
                                    val oldId=item.original.getAttribute(attr)
                                    if(oldId==tocId) fail()
                                    entry.setAttribute(attr,items[oldId]?.id ?: fail())
                                }
                            }
                            if(item.media in setOf("application/xhtml+xml","text/html")) textPaths.add(item.path)
                        }
                        var first: String?=null
                        for(ref in children(oldSpine,OPF,"itemref")) {
                            val item=items[ref.getAttribute("idref")] ?: fail()
                            if(item.path !in textPaths) fail()
                            if(first==null) first=item.path
                            val newRef=spine.add(OPF,"itemref").attrs("idref" to item.id)
                            val linear=ref.getAttribute("linear")
                            if(linear in setOf("yes","no")) newRef.setAttribute("linear",linear)
                        }
                        val parent=addNav(nav,(index+1).toString()+". "+title.ifBlank { "Episode "+(index+1) },
                            encoded(prefix+(first ?: fail())),1)
                        val originalToc=EpubArchive.xml(zip,tocItem.path)
                        if(originalToc.namespaceURI!=NCX || originalToc.localName!="ncx") fail()
                        fun copyNav(from: Element,to: Element,level: Int) {
                            for(node in children(from,NCX,"navPoint")) {
                                val label=one(one(node,NCX,"navLabel"),NCX,"text").textContent
                                val raw=one(node,NCX,"content").getAttribute("src")
                                if(raw.isBlank()) fail()
                                val uri=URI(raw)
                                if(uri.isAbsolute || uri.rawAuthority!=null || uri.rawQuery!=null) fail()
                                val path=if(uri.rawPath.isNullOrEmpty()) tocItem.path else
                                    EpubCover.resource(tocItem.path,uri.rawPath) ?: fail()
                                if(path !in textPaths) fail()
                                val href=encoded(prefix+path)+(uri.rawFragment?.let { "#"+it } ?: "")
                                copyNav(node,addNav(to,label.ifBlank { "Section" },href,level),level+1)
                            }
                        }
                        copyNav(one(originalToc,NCX,"navMap"),parent,2)
                        if(!cover && EpubCover.normalize(zip,opf,old,oldMd)) {
                            val id=children(oldMd,OPF,"meta").firstOrNull { it.getAttribute("name")=="cover" }?.getAttribute("content")
                            val coverItem=items[id]
                            if(coverItem!=null && id!=tocId) {
                                md.add(OPF,"meta").attrs("name" to "cover","content" to coverItem.id)
                                cover=true
                            }
                        }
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
                depthMeta.setAttribute("content",depth.toString())
                write("OEBPS/content.opf",xml(pkg));write("OEBPS/toc.ncx",xml(toc))
            }
            EpubArchive.validate(target,check)
            success=true
            return target
        } catch(e: CancellationException) { throw e }
        catch(e: EpubFailure) { throw e }
        catch(_: Exception) { fail() }
        finally { if(!success) target.delete() }
    }
}
