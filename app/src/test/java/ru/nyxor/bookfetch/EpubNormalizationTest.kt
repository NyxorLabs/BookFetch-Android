package ru.nyxor.bookfetch

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class EpubNormalizationTest {
    private val container = """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
    private val pkg = """<package xmlns="http://www.idpf.org/2007/opf"><metadata/><manifest><item id="chapter" href="chapter.xhtml"/></manifest><spine><itemref idref="chapter"/></spine></package>"""

    private fun fixture(mime: String?, packageXml: String = pkg, protected: Boolean = false): File {
        val file = File.createTempFile("epub-fixture", ".zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            val entries = linkedMapOf("META-INF/container.xml" to container,
                "OPS/book.opf" to packageXml, "OPS/chapter.xhtml" to "<html>Fixture</html>")
            if (mime != null) entries["mimetype"] = mime
            if (protected) entries["META-INF/encryption.xml"] = "<encryption/>"
            entries.forEach { (name, value) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    @Test fun missingAndWhitespaceMimeAreRepairedWithoutChangingPayload() {
        for (mime in listOf(null, " application/epub+zip\r\n")) {
            val input = fixture(mime)
            var output: File? = null
            try {
                output = EpubArchive.normalize(input)
                assertNotEquals(input, output)
                EpubArchive.validate(output)
                ZipFile(output).use { zip ->
                    val first = zip.entries().nextElement()
                    assertEquals("mimetype", first.name)
                    assertEquals(ZipEntry.STORED, first.method)
                    assertEquals("<html>Fixture</html>", zip.getInputStream(zip.getEntry("OPS/chapter.xhtml"))
                        .use { it.readBytes().toString(Charsets.UTF_8) })
                }
                ZipFile(input).use { zip ->
                    if (mime == null) assertNull(zip.getEntry("mimetype"))
                }
            } finally { output?.delete(); input.delete() }
        }
    }

    @Test fun archiveLargerThanFormerHundredMiBLimitIsValidated() {
        val file = File.createTempFile("large-epub-fixture",".epub")
        try {
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                val entries = linkedMapOf("mimetype" to "application/epub+zip",
                    "META-INF/container.xml" to container,"OPS/book.opf" to pkg,
                    "OPS/chapter.xhtml" to "<html>Fixture</html>")
                entries.forEach { (name,value) ->
                    zip.putNextEntry(ZipEntry(name)); zip.write(value.toByteArray()); zip.closeEntry()
                }
                // Synthetic stored payload, streamed; no huge heap allocation.
                val block=ByteArray(1024*1024)
                val checksum=java.util.zip.CRC32().apply { repeat(101) { update(block) } }.value
                zip.putNextEntry(ZipEntry("OPS/fixture.bin").apply {
                    method=ZipEntry.STORED; size=101L*1024*1024; compressedSize=size; crc=checksum
                })
                repeat(101) { zip.write(block) }
                zip.closeEntry()
            }
            assertTrue(file.length()>100L*1024*1024)
            EpubArchive.validate(file)
        } finally { file.delete() }
    }

    @Test fun normalArchiveIsNotRewritten() {
        val input = fixture("application/epub+zip")
        try { assertEquals(input, EpubArchive.normalize(input)) }
        finally { input.delete() }
    }

    @Test fun invalidPackageWrongMimeAndProtectionAreRejected() {
        val examples = listOf(
            fixture(null, "<package/>") to "epub_package",
            fixture(null, """<!DOCTYPE package [<!ENTITY x SYSTEM "file:///test">]><package>&x;</package>""") to "epub_package",
            fixture("application/zip") to "epub_mime",
            fixture(null, protected = true) to "protected")
        try {
            examples.forEach { (input, code) ->
                assertEquals(code, (runCatching { EpubArchive.normalize(input) }.exceptionOrNull() as EpubFailure).code)
            }
        } finally { examples.forEach { it.first.delete() } }
    }
}
