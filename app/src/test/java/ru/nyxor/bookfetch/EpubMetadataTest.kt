package ru.nyxor.bookfetch

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EpubMetadataTest {
    @Test fun normalizesServerFields() {
        val details = EpubMetadata.fromYandex(JSONObject("""{"book":{"title":" Title ","authors_objects":[{"name":"Author"}],"authors":"Author, Other","topics":[{"name":"Fantasy"},{"name":"Аудио"}],"original_year":1998,"series_list":[{"title":"Series","position":2}]}}"""))
        assertEquals("Title", details.title)
        assertEquals(listOf("Author", "Other"), details.authors)
        assertEquals(listOf("Fantasy"), details.genres)
        assertEquals("1998", details.date)
        assertEquals(listOf(EpubSeries("Series","2")), details.series)
    }

    @Test fun safeNameUsesAuthorsAndBoundsUtf8() {
        assertEquals("Author - A_B", EpubMetadata.fileStem("A/B", listOf("Author")))
        assertTrue(EpubMetadata.fileStem("Я".repeat(200), listOf("Автор")).toByteArray(Charsets.UTF_8).size <= 180)
        assertEquals("Book", EpubMetadata.fileStem("CON", emptyList()))
    }

    @Test fun addsMetadataAndPreservesContentAndCover() {
        val file = File.createTempFile("meta-test", ".epub")
        var output: File? = null
        try {
            val entries = linkedMapOf(
                "mimetype" to "application/epub+zip",
                "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
                "OPS/book.opf" to """<package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" version="3.0"><metadata><dc:title>Old</dc:title><dc:identifier id="id">original</dc:identifier><dc:rights>Rights</dc:rights><dc:creator>Author</dc:creator><dc:date>2001</dc:date><meta name="cover" content="cover"/></metadata><manifest><item id="chapter" href="chapter.xhtml"/><item id="cover" href="cover.jpg" properties="cover-image" media-type="image/jpeg"/></manifest><spine><itemref idref="chapter"/></spine></package>""",
                "OPS/chapter.xhtml" to "<html>Unchanged</html>", "OPS/cover.jpg" to "fixture-cover")
            ZipOutputStream(file.outputStream()).use { zip ->
                entries.forEach { (name, value) ->
                    zip.putNextEntry(ZipEntry(name)); zip.write(value.toByteArray()); zip.closeEntry()
                }
            }
            val prepared = EpubMetadata.prepare(file, EpubDetails(title = "New", authors = listOf("Author", "Other"),
                date = "1998", series = listOf(EpubSeries("Series", "2"))), "https://example.org/book", "Fallback")
            output = prepared.file
            assertEquals("Author, Other - New", prepared.fileStem)
            ZipFile(prepared.file).use { zip ->
                val pkg = EpubArchive.xml(zip, "OPS/book.opf")
                val md = EpubArchive.children(pkg, "http://www.idpf.org/2007/opf", "metadata").single()
                fun values(key: String) = EpubArchive.children(md, "http://purl.org/dc/elements/1.1/", key).map { it.textContent }
                assertEquals(listOf("New"), values("title"))
                assertEquals(listOf("Author", "Other"), values("creator"))
                assertEquals(listOf("2001"), values("date"))
                assertEquals(listOf("Rights"), values("rights"))
                assertEquals(listOf("original"), values("identifier"))
                assertTrue(EpubArchive.children(md,"http://www.idpf.org/2007/opf","meta").any { it.getAttribute("name") == "cover" })
                for (name in listOf("OPS/chapter.xhtml", "OPS/cover.jpg")) {
                    assertEquals(entries[name], zip.getInputStream(zip.getEntry(name)).use { it.readBytes().toString(Charsets.UTF_8) })
                }
            }
            ZipFile(file).use { zip -> assertTrue(zip.getInputStream(zip.getEntry("OPS/book.opf")).use { it.readBytes().toString(Charsets.UTF_8) }.contains(">Old<")) }
        } finally { output?.delete(); file.delete() }
    }
}
