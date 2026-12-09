package ru.nyxor.bookfetch

import java.io.File
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.nyxor.bookfetch.provider.EbookFormat

class EbookValidationTest {
    @get:Rule val temp = TemporaryFolder()
    private val book = """<?xml version="1.0" encoding="UTF-8"?>
        <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
        <description><title-info><book-title>Fixture</book-title></title-info></description>
        <body><section><p>Test &amp; text.</p></section></body></FictionBook>""".trimIndent()
    private fun raw(text: String): File = temp.newFile().apply { writeText(text) }
    private fun zip(vararg entries: Pair<String, String>): File = temp.newFile().apply {
        ZipOutputStream(outputStream()).use { out ->
            for ((name,text) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(text.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
        }
    }

    @Test fun validatesRawAndZippedFictionBookWithoutChangingBytes() {
        for ((file,format) in listOf(raw(book) to EbookFormat.FB2,
            zip("nested/fixture.FB2" to book) to EbookFormat.FB2_ZIP)) {
            val original = file.readBytes()
            EbookValidation.validate(file,format)
            assertArrayEquals(original,file.readBytes())
        }
    }

    @Test fun rejectsHtmlTruncatedXmlWrongNamespaceAndMissingBody() {
        for (text in listOf("<html/>",book.dropLast(10),
            "<FictionBook><body/></FictionBook>",
            """<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"/>""")) {
            assertThrows(EpubFailure::class.java) {
                EbookValidation.validate(raw(text),EbookFormat.FB2)
            }
        }
    }

    @Test fun rejectsDtdAndExternalEntities() {
        val xml = """<!DOCTYPE FictionBook [<!ENTITY x SYSTEM "file:///nonexistent-bookfetch-fixture">]>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><body>&x;</body></FictionBook>"""
        val internal = """<!DOCTYPE FictionBook [<!ENTITY x "fixture">]>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><body>&x;</body></FictionBook>"""
        for (text in listOf(xml,internal)) {
            assertThrows(EpubFailure::class.java) {
                EbookValidation.validate(raw(text),EbookFormat.FB2)
            }
        }
    }

    @Test fun rejectsAmbiguousAndUnsafeArchives() {
        for (file in listOf(zip("../fixture.fb2" to book),zip("first.fb2" to book,"second.fb2" to book),
            zip("fixture.fb2" to book,"extra.txt" to "extra"),zip("fixture.fb2" to "<html/>"),
            zip("fixture.txt" to book),raw(book))) {
            assertThrows(EpubFailure::class.java) {
                EbookValidation.validate(file,EbookFormat.FB2_ZIP)
            }
        }
    }

    @Test fun cancellationPropagates() {
        assertThrows(CancellationException::class.java) {
            EbookValidation.validate(raw(book),EbookFormat.FB2) { throw CancellationException() }
        }
    }
}
