package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubTest {
    @Test fun safePaths() {
        assertTrue(EpubArchive.safeName("OPS/book.opf"))
        for (path in listOf("../book", "/book", "a//b", "a\\b", "C:/book"))
            assertFalse(EpubArchive.safeName(path))
        assertEquals("a_b.epub", EpubArchive.fileName("a/b"))
    }
    @Test fun archiveChecks() {
        val file = File.createTempFile("test", ".epub")
        try {
            fun write(protected: Boolean) {
                ZipOutputStream(file.outputStream()).use { zip ->
                    val entries = mutableMapOf("mimetype" to "application/epub+zip",
                        "META-INF/container.xml" to "<container/>", "OPS/book.opf" to "<package/>")
                    if (protected) entries["META-INF/encryption.xml"] = "<encrypted/>"
                    entries.forEach { (name, value) ->
                        zip.putNextEntry(ZipEntry(name)); zip.write(value.toByteArray()); zip.closeEntry()
                    }
                }
            }
            write(false); EpubArchive.validate(file)
            write(true)
            assertEquals("protected", (runCatching { EpubArchive.validate(file) }.exceptionOrNull() as EpubFailure).code)
        } finally { file.delete() }
    }
    @Test fun matchesServerOrdinaryEpubContract() {
        val root = JSONObject("""{"book":{"uuid":"abc","can_be_read":true}}""")
        assertEquals("https://api.bookmate.yandex.net/api/v5/books/abc/content/v4",
            YandexEpubDownloader.exportUrl(root, "abc"))
    }
    @Test fun respectsExplicitDenialAndRejectsOtherOriginsOrProtectedContent() {
        listOf(
            """{"book":{"can_be_read":false}}""",
            """{"book":{"can_be_read":true,"can_be_downloaded":false}}""",
            """{"book":{"can_be_read":true,"export":{"allowed":false}}}""",
            """{"book":{"can_be_read":true,"export":{"url":"https://other.example/book"}}}""",
            """{"book":{"can_be_read":true,"drm":true}}""",
            """{"book":{"can_be_read":true,"source_type":"serial"}}""",
            """{"book":{"can_be_read":true,"uuid":"other"}}"""
        ).forEach { assertTrue(runCatching {
            YandexEpubDownloader.exportUrl(JSONObject(it), "abc")
        }.isFailure) }
    }
}
