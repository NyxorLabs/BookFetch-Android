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
