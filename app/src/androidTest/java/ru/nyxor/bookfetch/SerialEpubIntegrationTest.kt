package ru.nyxor.bookfetch

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class SerialEpubIntegrationTest {
    private val opf="http://www.idpf.org/2007/opf"
    private val ncx="http://www.daisy.org/z3986/2005/ncx/"
    private val dc="http://purl.org/dc/elements/1.1/"
    private val source="https://fixture.invalid/serial"
    private fun directory()=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
        "serial-qa-"+UUID.randomUUID()).apply { check(mkdir()) }

    private fun fixture(file: File,index: Int,version: String="2.0",protected: Boolean=false,
        extraManifest: String="",extraEntry: String?=null): ByteArray {
        val content="""<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Fixture</title><link rel="stylesheet" href="../style.css"/></head><body><p id="section">Эпизод $index</p></body></html>""".toByteArray(Charsets.UTF_8)
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(name: String,bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name));zip.write(bytes);zip.closeEntry()
            }
            fun text(name: String,value: String)=put(name,value.toByteArray(Charsets.UTF_8))
            text("mimetype","application/epub+zip")
            text("META-INF/container.xml","""<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            text("OPS/book.opf","""<package xmlns="$opf" xmlns:dc="$dc" version="$version" unique-identifier="id"><metadata><dc:identifier id="id">fixture-$index</dc:identifier><dc:title>Fixture</dc:title><dc:rights>Fixture rights</dc:rights></metadata><manifest><item id="toc" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="chapter" href="text/ch%20one.xhtml" media-type="application/xhtml+xml"/><item id="style" href="style.css" media-type="text/css"/>$extraManifest</manifest><spine toc="toc"><itemref idref="chapter"/></spine></package>""")
            text("OPS/toc.ncx","""<ncx xmlns="$ncx"><navMap><navPoint id="a"><navLabel><text>Section</text></navLabel><content src="text/ch%20one.xhtml#section"/><navPoint id="b"><navLabel><text>Nested</text></navLabel><content src="text/ch%20one.xhtml#section"/></navPoint></navPoint></navMap></ncx>""")
            put("OPS/text/ch one.xhtml",content)
            text("OPS/style.css","p { color: black; }")
            if(extraEntry!=null) {
                if(extraEntry.endsWith("/")) put(extraEntry,byteArrayOf())
                else text(extraEntry,"Synthetic resource")
            }
            if(protected) text("META-INF/encryption.xml","<encrypted/>")
        }
        return content
    }

    @Test fun nineEpisodesMergeAndPrepareOnAndroid() {
        val dir=directory()
        try {
            val expected=mutableListOf<ByteArray>()
            val episodes=(1..9).map { index ->
                val file=File(dir,"input-$index.epub")
                expected.add(fixture(file,index))
                "Эпизод $index" to file
            }
            val details=EpubDetails(title="Сериал",authors=listOf("Fixture author"),language="ru")
            val merged=File(dir,"merged.epub")
            val diagnostics=mutableListOf<SerialMergeDiagnostic>()
            SerialEpubMerge.merge(episodes,merged,details,source,diagnostic={ diagnostics.add(it) })
            assertTrue(diagnostics.isEmpty())
            val prepared=EpubMetadata.prepare(merged,details,source,"Fixture")
            EpubArchive.validate(prepared.file)
            ZipFile(prepared.file).use { zip ->
                val pkg=EpubArchive.xml(zip,"OEBPS/content.opf")
                val spine=EpubArchive.children(pkg,opf,"spine").single()
                assertEquals(9,EpubArchive.children(spine,opf,"itemref").size)
                assertEquals(1,pkg.getElementsByTagNameNS(dc,"rights").length)
                assertEquals("Fixture author",pkg.getElementsByTagNameNS(dc,"creator").item(0).textContent)
                val nav=EpubArchive.children(EpubArchive.xml(zip,"OEBPS/toc.ncx"),ncx,"navMap").single()
                val points=EpubArchive.children(nav,ncx,"navPoint")
                assertEquals(9,points.size)
                for(index in 1..9) {
                    val prefix="e"+index.toString().padStart(3,'0')+"/OPS/"
                    val item=zip.getEntry("OEBPS/"+prefix+"text/ch one.xhtml")
                    assertArrayEquals(expected[index-1],zip.getInputStream(item).use { it.readBytes() })
                    val nested=EpubArchive.children(points[index-1],ncx,"navPoint").single()
                    val child=EpubArchive.children(nested,ncx,"navPoint").single()
                    assertEquals(prefix+"text/ch%20one.xhtml#section",
                        EpubArchive.children(child,ncx,"content").single().getAttribute("src"))
                }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun manifestRejectionsIdentifyExactConditionWithoutPublishingOutput() {
        val dir=directory()
        try {
            val file=File(dir,"input.epub")
            val target=File(dir,"output.epub")
            data class Case(val item: String,val reason: String,val kind: String="other",
                val referenced: Boolean=false,val extraEntry: String?=null,val caseMatch: Boolean=false)
            val cases=listOf(
                Case("""<item id="" href="style.css" media-type="text/css"/>""","manifest_id_blank","style"),
                Case("""<item id="chapter" href="style.css" media-type="text/css"/>""","manifest_id_duplicate","style",true),
                Case("""<item id="extra" href="style.css" media-type=""/>""","manifest_media_blank","blank"),
                Case("""<item id="extra" href="book.opf" media-type="application/oebps-package+xml"/>""","manifest_self_package"),
                Case("""<item id="extra" href="../mimetype" media-type="text/plain"/>""","manifest_mimetype"),
                Case("""<item id="extra" href="../META-INF/container.xml" media-type="application/xml"/>""","manifest_container"),
                Case("""<item id="extra" href="folder" media-type="text/css"/>""","manifest_directory","style",extraEntry="OPS/folder/"),
                Case("""<item id="extra" href="missing.jpg" media-type="image/jpeg"/>""","manifest_resource_missing","image"),
                Case("""<item id="extra" href="STYLE.CSS" media-type="text/css"/>""","manifest_resource_missing","style",caseMatch=true),
                Case("""<item id="extra" href="../../escape" media-type="text/css"/>""","manifest_href","style")
            )
            for(case in cases) {
                fixture(file,1,extraManifest=case.item,extraEntry=case.extraEntry)
                if(case.extraEntry?.endsWith("/")==true) {
                    ZipFile(file).use { zip ->
                        val entries=zip.entries().toList()
                        assertTrue(entries.any { it.name==case.extraEntry && it.isDirectory })
                        assertFalse(entries.any { it.name==case.extraEntry.removeSuffix("/") && !it.isDirectory })
                    }
                }
                val trace=mutableListOf<SerialMergeDiagnostic>()
                assertThrows(case.reason,EpubFailure::class.java) {
                    SerialEpubMerge.merge(listOf("Fixture" to file),target,EpubDetails(),source,
                        diagnostic={ trace.add(it) })
                }
                assertEquals(case.reason,listOf(SerialMergeDiagnostic(1,"manifest",case.reason,4,
                    case.kind,case.referenced,case.caseMatch)),trace)
                assertFalse(case.reason,target.exists())
            }
        } finally { dir.deleteRecursively() }
    }

    private fun staticEpisode(file: File,index: Int,mode: String="orphan"): Map<String,ByteArray> {
        val pages=if(index==1) 2 else if(index==9) 4 else 1
        val content=linkedMapOf<String,ByteArray>()
        val manifest=StringBuilder()
        val spine=StringBuilder()
        for(n in 0 until pages) {
            val name="page$n.html"
            val fallback=if(mode=="fallback" && n==0) """ fallback="stale"""" else ""
            manifest.append("""<item id="p$n" href="$name" media-type="application/xhtml+xml"$fallback/>""")
            spine.append("""<itemref idref="p$n"/>""")
            val link=when(mode) {
                "html" -> """<img src="absent.jpg">"""
                "encoded" -> """<img src="absent%2ejpg">"""
                else -> ""
            }
            content[name]="""<html xmlns="http://www.w3.org/1999/xhtml"><head><meta charset="utf-8"><link rel="stylesheet" href="style.css"></head><body><p>Fixture $index.$n</p>$link</body></html>""".toByteArray()
        }
        val coverId=if(mode=="cover") "stale" else "cover"
        val coverHref=if(mode=="guide") "absent.jpg" else "cover.jpg"
        val md=if(index==1) """<meta name="cover" content="$coverId"/>""" else ""
        val guide=if(index==1) """<guide><reference type="cover" title="Fixture" href="$coverHref"/></guide>""" else ""
        val media=if(mode=="missing_text") "application/xhtml+xml" else "image/jpeg"
        val extra=if(index==1) """<item id="cover" href="cover.jpg" media-type="image/jpeg"/><item id="stale" href="absent.jpg" media-type="$media"/>""" else ""
        val duplicate=if(mode=="duplicate") """<item id="stale" href="style.css" media-type="text/css"/>""" else ""
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(name: String,bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name));zip.write(bytes);zip.closeEntry()
            }
            fun text(name: String,value: String)=put(name,value.toByteArray())
            text("META-INF/","")
            text("META-INF/container.xml","""<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            text("OEBPS/","")
            text("OEBPS/content.opf","""<package xmlns="$opf" version="2.0"><metadata>$md</metadata><manifest><item id="toc" href="toc.ncx" media-type="application/x-dtbncx+xml"/>$extra$manifest$duplicate<item id="css" href="style.css" media-type="text/css"/></manifest><spine toc="toc">$spine</spine>$guide</package>""")
            text("OEBPS/toc.ncx","""<ncx xmlns="$ncx"><navMap><navPoint id="n"><navLabel><text>Fixture</text></navLabel><content src="page0.html"/></navPoint></navMap></ncx>""")
            text("OEBPS/style.css",if(mode=="css") "p { background: url(absent.jpg); }" else "p { color: black; }")
            for((name,data) in content) put("OEBPS/"+name,data)
            if(index==1) {
                val bitmap=android.graphics.Bitmap.createBitmap(8,8,android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    val bytes=java.io.ByteArrayOutputStream().use { out ->
                        assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,90,out))
                        out.toByteArray()
                    }
                    put("OEBPS/cover.jpg",bytes)
                    if(mode=="case") put("OEBPS/Absent.jpg",bytes)
                } finally { bitmap.recycle() }
            }
            text("meta.json","{}")
            text("meta_encrypted.json","{}")
        }
        return content
    }

    @Test fun staleUnusedRasterInNineStaticEpisodesIsOmittedWithoutChangingText() {
        val dir=directory()
        try {
            val raw=(1..9).map { File(dir,"raw-$it.epub") }
            val expected=raw.mapIndexed { i,file -> staticEpisode(file,i+1) }
            val original=raw.map { it.readBytes() }
            val episodes=raw.mapIndexed { i,file -> "Episode "+(i+1) to EpubArchive.normalize(file) }
            val target=File(dir,"merged.epub")
            val details=EpubDetails(title="Fixture")
            val trace=mutableListOf<SerialMergeDiagnostic>()
            SerialEpubMerge.merge(episodes,target,details,source,diagnostic={ trace.add(it) })
            assertTrue(trace.isEmpty())
            val prepared=EpubMetadata.prepare(target,details,source,"Fixture")
            EpubArchive.validate(prepared.file)
            ZipFile(prepared.file).use { zip ->
                val first=zip.entries().nextElement()
                assertEquals("mimetype",first.name)
                assertEquals(ZipEntry.STORED,first.method)
                val pkg=EpubArchive.xml(zip,"OEBPS/content.opf")
                assertEquals(13,EpubArchive.children(EpubArchive.children(pkg,opf,"spine").single(),opf,"itemref").size)
                val nav=EpubArchive.children(EpubArchive.xml(zip,"OEBPS/toc.ncx"),ncx,"navMap").single()
                assertEquals(9,EpubArchive.children(nav,ncx,"navPoint").size)
                for(item in EpubArchive.children(EpubArchive.children(pkg,opf,"manifest").single(),opf,"item")) {
                    val name=EpubCover.resource("OEBPS/content.opf",item.getAttribute("href"))
                    assertNotNull(name)
                    assertFalse(name!!.endsWith("absent.jpg"))
                    assertNotNull(zip.getEntry(name))
                }
                for((i,pages) in expected.withIndex()) {
                    val prefix="OEBPS/e"+(i+1).toString().padStart(3,'0')+"/OEBPS/"
                    for((name,data) in pages) {
                        assertArrayEquals(data,zip.getInputStream(zip.getEntry(prefix+name)).use { it.readBytes() })
                    }
                }
                assertFalse(zip.entries().toList().any { it.name.endsWith("meta.json") || it.name.endsWith("meta_encrypted.json") })
            }
            for((i,file) in raw.withIndex()) assertArrayEquals(original[i],file.readBytes())
        } finally { dir.deleteRecursively() }
    }

    @Test fun referencedOrAmbiguousMissingRasterStillRejectsEntireSerial() {
        val dir=directory()
        try {
            for(mode in listOf("html","encoded","css","cover","guide","fallback","duplicate","missing_text","case")) {
                val input=File(dir,"raw-$mode.epub")
                staticEpisode(input,1,mode)
                val normalized=EpubArchive.normalize(input)
                val target=File(dir,"rejected.epub")
                val trace=mutableListOf<SerialMergeDiagnostic>()
                assertThrows(mode,EpubFailure::class.java) {
                    SerialEpubMerge.merge(listOf("Fixture" to normalized),target,EpubDetails(),source,
                        diagnostic={ trace.add(it) })
                }
                assertEquals(mode,"manifest_resource_missing",trace.single().reason)
                assertFalse(mode,target.exists())
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun unsupportedAndProtectedEpisodesReportPositionWithoutOutput() {
        val dir=directory()
        try {
            val good=File(dir,"good.epub").also { fixture(it,1) }
            val bad=File(dir,"bad.epub")
            val target=File(dir,"output.epub")
            val trace=mutableListOf<SerialMergeDiagnostic>()
            fixture(bad,2,version="3.0")
            assertThrows(EpubFailure::class.java) {
                SerialEpubMerge.merge(listOf("One" to good,"Two" to bad),target,EpubDetails(),source,
                    diagnostic={ trace.add(it) })
            }
            assertEquals(listOf(SerialMergeDiagnostic(2,"package","epub3_unsupported")),trace)
            assertFalse(target.exists())
            trace.clear()
            fixture(bad,2,protected=true)
            assertThrows(EpubFailure::class.java) {
                SerialEpubMerge.merge(listOf("One" to good,"Two" to bad),target,EpubDetails(),source,
                    diagnostic={ trace.add(it) })
            }
            assertEquals(listOf(SerialMergeDiagnostic(2,"archive","protected")),trace)
            assertFalse(target.exists())
        } finally { dir.deleteRecursively() }
    }
}
