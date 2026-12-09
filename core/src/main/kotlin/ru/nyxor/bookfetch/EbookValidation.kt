package ru.nyxor.bookfetch

import ru.nyxor.bookfetch.provider.EbookFormat
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2

/** Validate original ebook bytes, without conversion, external resource access or extraction. */
object EbookValidation {
    private const val FB2_NS = "http://www.gribuser.ru/xml/fictionbook/2.0"

    fun validate(file: File, format: EbookFormat, check: () -> Unit = {}) {
        if (!file.isFile || file.length() <= 0) throw EpubFailure("ebook_invalid")
        when (format) {
            EbookFormat.EPUB -> EpubArchive.validate(file, check)
            EbookFormat.FB2, EbookFormat.FB2_ZIP -> try {
                if (format == EbookFormat.FB2) {
                    file.inputStream().buffered().use { verifyXml(it, file.length(), null, check) }
                } else verifyZip(file, check)
            } catch (e: CancellationException) {
                throw e
            } catch (e: EpubFailure) {
                throw e
            } catch (_: Exception) {
                throw EpubFailure("ebook_invalid")
            }
        }
    }

    private fun verifyZip(file: File, check: () -> Unit) {
        ZipFile(file).use { zip ->
            val names = hashSetOf<String>()
            var book: java.util.zip.ZipEntry? = null
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                check()
                val entry = entries.nextElement()
                if (!EpubArchive.safeName(entry.name) ||
                    !names.add(entry.name.removeSuffix("/")))
                    throw EpubFailure("ebook_invalid")
                if (entry.isDirectory) {
                    if (entry.size != 0L) throw EpubFailure("ebook_invalid")
                    continue
                }
                // Do not guess which book to publish from a multi-file archive.
                if (book != null || !entry.name.endsWith(".fb2", ignoreCase = true) ||
                    entry.size <= 0 || entry.size > TransferBytes.expandedBudget(file.length()) ||
                    entry.crc < 0) throw EpubFailure("ebook_invalid")
                book = entry
            }
            val entry = book ?: throw EpubFailure("ebook_invalid")
            zip.getInputStream(entry).buffered().use { verifyXml(it, entry.size, entry.crc, check) }
        }
    }

    private class CheckedInput(input: InputStream, private val expected: Long,
        private val check: () -> Unit) : FilterInputStream(input) {
        var count = 0L
            private set
        val crc = CRC32()
        override fun read(): Int {
            check()
            val n = super.read()
            if (n >= 0) {
                count = TransferBytes.advance(count, 1, expected, "ebook_invalid")
                crc.update(n)
            }
            return n
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            check()
            val n = super.read(b, off, len)
            if (n > 0) {
                count = TransferBytes.advance(count, n, expected, "ebook_invalid")
                crc.update(b, off, n)
            }
            return n
        }
        override fun markSupported() = false
        override fun skip(n: Long): Long = 0L
        override fun close() {} // caller owns the stream
    }

    private fun verifyXml(input: InputStream, size: Long, crc: Long?, check: () -> Unit) {
        val checked = CheckedInput(input, size, check)
        val handler = object : DefaultHandler2() {
            var depth = 0
            var bodySeen = false
            var rootSeen = false
            override fun startDTD(name: String?, publicId: String?, systemId: String?) {
                throw SAXException("DTD not allowed")
            }
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource {
                throw SAXException("External entity not allowed")
            }
            override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource {
                throw SAXException("External entity not allowed")
            }
            override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes?) {
                check()
                if (depth == 0) {
                    if (rootSeen || uri != FB2_NS || localName != "FictionBook")
                        throw SAXException("Not a FictionBook document")
                    rootSeen = true
                }
                if (depth == 1 && uri == FB2_NS && localName == "body") bodySeen = true
                depth++
            }
            override fun endElement(uri: String?, localName: String?, qName: String?) {
                depth--
            }
            override fun error(e: org.xml.sax.SAXParseException) { throw e }
            override fun fatalError(e: org.xml.sax.SAXParseException) { throw e }
        }
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
        }
        val reader = factory.newSAXParser().xmlReader
        // Fail closed on parsers that cannot enforce this policy.
        reader.setFeature("http://xml.org/sax/features/external-general-entities", false)
        reader.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
        reader.contentHandler = handler
        reader.entityResolver = handler
        reader.errorHandler = handler
        reader.parse(InputSource(checked))
        check()
        if (!handler.rootSeen || !handler.bodySeen || handler.depth != 0 ||
            checked.count != size || (crc != null && checked.crc.value != crc))
            throw EpubFailure("ebook_invalid")
    }
}
