package ru.nyxor.bookfetch

import java.io.File
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class EpubCoverTest {
    private val ns = "http://www.idpf.org/2007/opf"
    private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a0uUAAAAASUVORK5CYII=")
    private fun verify(meta: String, prop: String, text: String, src: String, expected: Boolean) {
        val file = File.createTempFile("cover-test", ".zip")
        try {
            val opf = """<package xmlns="$ns" version="3.0"><metadata>$meta</metadata><manifest><item id="page" href="front.xhtml" media-type="application/xhtml+xml"/><item id="img" href="images/cover.png" media-type="image/png" $prop/></manifest><spine><itemref idref="page"/></spine></package>"""
            val page = """<html xmlns="http://www.w3.org/1999/xhtml"><body><div><img src="$src"/>$text</div></body></html>"""
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((name, value) in mapOf("OPS/book.opf" to opf.toByteArray(), "OPS/front.xhtml" to page.toByteArray(), "OPS/images/cover.png" to png)) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(value); zip.closeEntry()
                }
            }
            ZipFile(file).use { zip ->
                val pkg = EpubArchive.xml(zip, "OPS/book.opf")
                val md = EpubArchive.children(pkg, ns, "metadata").single()
                assertEquals(expected, EpubCover.normalize(zip, "OPS/book.opf", pkg, md))
                if (expected) {
                    val cover = EpubArchive.children(md, ns, "meta").single { it.getAttribute("name") == "cover" }
                    assertEquals("img", cover.getAttribute("content"))
                    val manifest = EpubArchive.children(pkg, ns, "manifest").single()
                    val item = EpubArchive.children(manifest, ns, "item").single { it.getAttribute("id") == "img" }
                    assertTrue(item.getAttribute("properties").split(" ").contains("cover-image"))
                    assertTrue(EpubCover.normalize(zip, "OPS/book.opf", pkg, md))
                }
            }
        } finally { file.delete() }
    }

    @Test fun bridgesLegacyAndModernDeclarations() {
        verify("""<meta name="cover" content="img"/>""", "", "text", "images/cover.png", true)
        verify("", """properties="cover-image" """, "text", "images/cover.png", true)
    }
    @Test fun recognizesOnlySimpleImageOnlyPage() {
        verify("", "", "", "images/cover.png", true)
        verify("", "", "chapter text", "images/cover.png", false)
        verify("", "", "", "https://example.org/cover.png", false)
        verify("""<meta name="cover" content="missing"/>""", "", "", "images/cover.png", false)
    }
    @Test fun localReferencesCannotEscapeArchive() {
        assertEquals("cover.png", EpubCover.resource("OPS/front.xhtml", "../cover.png"))
        assertNull(EpubCover.resource("OPS/front.xhtml", "../../cover.png"))
        assertNull(EpubCover.resource("OPS/front.xhtml", "%2e%2e/%2e%2e/cover.png"))
        assertNull(EpubCover.resource("OPS/front.xhtml", "//example.org/cover.png"))
        assertNull(EpubCover.resource("OPS/front.xhtml", "image.png?foo=1"))
    }
}
