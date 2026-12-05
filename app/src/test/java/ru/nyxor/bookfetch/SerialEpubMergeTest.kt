package ru.nyxor.bookfetch

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.SerialEpisode

class SerialEpubMergeTest {
    private fun fixture(file: File,text: String,protected: Boolean=false,badNav: Boolean=false) {
        ZipOutputStream(file.outputStream()).use { out ->
            fun put(name: String,value: String) {
                out.putNextEntry(ZipEntry(name));out.write(value.toByteArray());out.closeEntry()
            }
            put("mimetype","application/epub+zip")
            put("META-INF/container.xml","""<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            put("OPS/book.opf","""<package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" version="2.0" unique-identifier="id"><metadata><dc:identifier id="id">fixture</dc:identifier><dc:title>Fixture</dc:title><dc:rights>Fixture rights</dc:rights></metadata><manifest><item id="toc" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="chapter" href="text/ch.xhtml" media-type="application/xhtml+xml"/><item id="style" href="style.css" media-type="text/css"/></manifest><spine toc="toc"><itemref idref="chapter"/></spine></package>""")
            val href=if(badNav) "../../escape.xhtml" else "text/ch.xhtml#section"
            put("OPS/toc.ncx","""<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap><navPoint id="a"><navLabel><text>Section</text></navLabel><content src="$href"/><navPoint id="b"><navLabel><text>Nested</text></navLabel><content src="text/ch.xhtml#section"/></navPoint></navPoint></navMap></ncx>""")
            put("OPS/text/ch.xhtml","""<html xmlns="http://www.w3.org/1999/xhtml"><head><link rel="stylesheet" href="../style.css"/></head><body><p id="section">$text</p></body></html>""")
            put("OPS/style.css","p { color: black; }")
            if(protected) put("META-INF/encryption.xml","<encrypted/>")
        }
    }
    @Test fun mergeKeepsOriginalResourcesAndNestedNavigation() {
        val dir=java.nio.file.Files.createTempDirectory("serial-test").toFile()
        try {
            val one=File(dir,"one.epub");val two=File(dir,"two.epub")
            fixture(one,"First");fixture(two,"Second")
            val output=File(dir,"out.epub")
            SerialEpubMerge.merge(listOf("One" to one,"Two" to two),output,EpubDetails(title="Serial"),"https://fixture.invalid/serial")
            EpubArchive.validate(output)
            ZipFile(output).use { zip ->
                assertEquals(ZipEntry.STORED,zip.entries().nextElement().method)
                assertEquals("p { color: black; }",zip.getInputStream(zip.getEntry("OEBPS/e001/OPS/style.css")).reader().readText())
                assertTrue(zip.getInputStream(zip.getEntry("OEBPS/e002/OPS/text/ch.xhtml")).reader().readText().contains("Second"))
                val ncx=EpubArchive.xml(zip,"OEBPS/toc.ncx")
                val ns="http://www.daisy.org/z3986/2005/ncx/"
                val nav=EpubArchive.children(ncx,ns,"navMap").single()
                val points=EpubArchive.children(nav,ns,"navPoint")
                assertEquals(2,points.size)
                val nested=EpubArchive.children(EpubArchive.children(points[0],ns,"navPoint").single(),ns,"navPoint").single()
                assertEquals("e001/OPS/text/ch.xhtml#section",EpubArchive.children(nested,ns,"content").single().getAttribute("src"))
                val opf=EpubArchive.xml(zip,"OEBPS/content.opf")
                assertEquals(1,opf.getElementsByTagNameNS("http://purl.org/dc/elements/1.1/","rights").length)
            }
        } finally { dir.deleteRecursively() }
    }
    @Test fun invalidOrProtectedEpisodeNeverPublishesOutput() {
        val dir=java.nio.file.Files.createTempDirectory("serial-invalid").toFile()
        try {
            val file=File(dir,"source.epub");val out=File(dir,"out.epub")
            for(protected in listOf(false,true)) {
                fixture(file,"Test",protected,badNav=!protected)
                assertThrows(EpubFailure::class.java) {
                    SerialEpubMerge.merge(listOf("One" to file),out,EpubDetails(),"fixture")
                }
                assertFalse(out.exists())
            }
        } finally { dir.deleteRecursively() }
    }
    @Test fun cacheRejectsChangedBytesAndAccountAndKeepsValidators() {
        val dir=java.nio.file.Files.createTempDirectory("serial-cache").toFile()
        try {
            val id=java.util.UUID.randomUUID().toString()
            val cache=SerialEpisodeCache(dir)
            val episode=SerialEpisode("ep",1,"One",true)
            val owner=cache.prepare(id,"parent","token",listOf(episode))
            val key=cache.identity(owner,episode)
            val temp=cache.temporary(id).apply { writeBytes(byteArrayOf(1,2,3)) }
            val file=cache.commit(id,1,key,temp,"W/\"v1\"") {}
            assertEquals("W/\"v1\"",cache.load(id,1,key) {}?.etag)
            assertEquals(1,cache.snapshot(id)?.chaptersDone)
            file.writeBytes(byteArrayOf(1,2,4))
            assertNull(cache.load(id,1,key) {})
            val next=cache.prepare(id,"parent","other-token",listOf(episode))
            assertNotEquals(owner,next)
            assertEquals(0,cache.snapshot(id)?.chaptersDone)
            assertNull(SerialEpisodeCache.etag("bad\r\nheader"))
        } finally { dir.deleteRecursively() }
    }
}
