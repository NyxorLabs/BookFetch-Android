package ru.nyxor.bookfetch

import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import java.util.Locale

class EpubFailure(val code: String) : IOException(code)

object EpubArchive {
    // Signed byte-count representation, not a fixed archive download quota.
    const val MAX_BYTES = Long.MAX_VALUE
    private val protected = setOf("meta-inf/encryption.xml", "meta-inf/rights.xml", "meta-inf/license.lcpl")

    fun safeName(name: String): Boolean {
        val path = name.removeSuffix("/")
        return path.isNotEmpty() && path.length <= 2048 &&
            path.none { it.isISOControl() || it == '\\' || it == ':' } &&
            path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }

    fun fileName(title: String): String {
        val safe = title.map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }
            .joinToString("").trim(' ', '.').take(100).trimEnd(' ', '.')
        return (safe.ifBlank { "Book" }) + ".epub"
    }

    private const val MIME = "application/epub+zip"
    private const val CONTAINER = "urn:oasis:names:tc:opendocument:xmlns:container"
    private const val OPF = "http://www.idpf.org/2007/opf"

    fun xml(zip: ZipFile, path: String): Element {
        if (!safeName(path)) throw EpubFailure("epub_package")
        val entry = zip.getEntry(path) ?: throw EpubFailure("epub_package")
        if (entry.isDirectory || entry.size !in 1..1048576) throw EpubFailure("epub_package")
        val bytes = zip.getInputStream(entry).use { it.readBytes() }
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        // Parse a bounded UTF-8 character stream. Never parse DTDs or resolve entities.
        if (text.contains("<!DOCTYPE") || text.contains("<!ENTITY")) throw EpubFailure("epub_package")
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
        }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw SAXException("External entity rejected") }
        val document = builder.parse(InputSource(StringReader(text)))
        if (document.doctype != null) throw EpubFailure("epub_package")
        return document.documentElement ?: throw EpubFailure("epub_package")
    }

    fun children(root: Element, ns: String, name: String): List<Element> =
        (0 until root.childNodes.length).mapNotNull { root.childNodes.item(it) as? Element }
            .filter { it.namespaceURI == ns && it.localName == name }

    private fun verifyPackage(zip: ZipFile) {
        try {
            val container = xml(zip, "META-INF/container.xml")
            if (container.namespaceURI != CONTAINER || container.localName != "container")
                throw EpubFailure("epub_package")
            val rootfile = children(container, CONTAINER, "rootfiles").firstOrNull()
                ?.let { children(it, CONTAINER, "rootfile").firstOrNull() }
                ?: throw EpubFailure("epub_package")
            if (rootfile.getAttribute("media-type") != "application/oebps-package+xml")
                throw EpubFailure("epub_package")
            val pkg = xml(zip, rootfile.getAttribute("full-path"))
            if (pkg.namespaceURI != OPF || pkg.localName != "package" ||
                children(pkg, OPF, "metadata").isEmpty()) throw EpubFailure("epub_package")
            val manifest = children(pkg, OPF, "manifest").firstOrNull()
                ?: throw EpubFailure("epub_package")
            val spine = children(pkg, OPF, "spine").firstOrNull()
                ?: throw EpubFailure("epub_package")
            val items = children(manifest, OPF, "item")
            val refs = children(spine, OPF, "itemref")
            val ids = items.filter { it.getAttribute("id").isNotBlank() && it.getAttribute("href").isNotBlank() }
                .map { it.getAttribute("id") }.toSet()
            if (items.isEmpty() || refs.isEmpty() || refs.any { it.getAttribute("idref") !in ids })
                throw EpubFailure("epub_package")
        } catch (e: EpubFailure) { throw e }
        catch (e: java.util.concurrent.CancellationException) { throw e }
        catch (_: Exception) { throw EpubFailure("epub_package") }
    }

    fun validate(file: File, check: () -> Unit = {}) {
        inspect(file, false, check)
    }

    private fun inspect(file: File, repairMime: Boolean, check: () -> Unit): Boolean {
        if (file.length() <= 0) throw EpubFailure("epub_zip")
        val expandedBudget = TransferBytes.expandedBudget(file.length())
        try {
            ZipFile(file).use { zip ->
                val names = mutableSetOf<String>()
                var count = 0
                var expanded = 0L
                val entries = zip.entries()
                val buffer = ByteArray(65536)
                while (entries.hasMoreElements()) {
                    check()
                    val entry = entries.nextElement()
                    if (++count > 5000) throw EpubFailure("epub_limit")
                    if (!safeName(entry.name) || !names.add(entry.name.removeSuffix("/")))
                        throw EpubFailure("epub_unsafe")
                    if (entry.name.lowercase(Locale.ROOT) in protected) throw EpubFailure("protected")
                    if (entry.size < 0 || entry.size > expandedBudget - expanded) throw EpubFailure("epub_limit")
                    if (entry.isDirectory) continue
                    val crc = CRC32()
                    var actual = 0L
                    zip.getInputStream(entry).use { input ->
                        while (true) {
                            check()
                            val n = input.read(buffer)
                            if (n < 0) break
                            actual = TransferBytes.advance(actual,n,entry.size,"epub_crc")
                            expanded = TransferBytes.advance(expanded,n,expandedBudget,"epub_limit")
                            crc.update(buffer, 0, n)
                        }
                    }
                    if (actual != entry.size || crc.value != entry.crc) throw EpubFailure("epub_crc")
                }
                val container = zip.getEntry("META-INF/container.xml") ?: throw EpubFailure("epub_container")
                if (container.isDirectory || container.size !in 1..1048576 ||
                    names.none { it.endsWith(".opf", ignoreCase = true) }) throw EpubFailure("epub_package")
                val mime = zip.getEntry("mimetype")
                val repair = if (mime == null) {
                    if (!repairMime) throw EpubFailure("epub_mime_missing")
                    true
                } else {
                    if (mime.isDirectory || mime.size !in 1..128) throw EpubFailure("epub_mime")
                    val value = zip.getInputStream(mime).use { it.readBytes().toString(Charsets.US_ASCII) }
                    if (value == MIME) false
                    else {
                        if (!repairMime || value.trim(' ', '\t', '\r', '\n') != MIME)
                            throw EpubFailure("epub_mime")
                        true
                    }
                }
                if (repair) verifyPackage(zip)
                return repair
            }
        } catch (e: EpubFailure) { throw e }
        catch (e: java.util.concurrent.CancellationException) { throw e }
        catch (_: Exception) { throw EpubFailure("epub_zip") }
    }

    // Only the MIME marker may be repaired; all other entries are copied unchanged.
    // The returned temporary file belongs to the caller; original is never modified.
    fun normalize(file: File, check: () -> Unit = {}): File {
        if (!inspect(file, true, check)) return file
        val temp = try { File.createTempFile("epub-mime-", ".part", file.parentFile) }
            catch (_: IOException) { throw EpubFailure("epub_prepare") }
        var success = false
        try {
            ZipFile(file).use { source ->
                ZipOutputStream(temp.outputStream().buffered()).use { target ->
                    val bytes = MIME.toByteArray(Charsets.US_ASCII)
                    val mime = ZipEntry("mimetype").apply {
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        compressedSize = size
                        crc = CRC32().apply { update(bytes) }.value
                    }
                    target.putNextEntry(mime)
                    target.write(bytes)
                    target.closeEntry()
                    val entries = source.entries()
                    val buffer = ByteArray(65536)
                    while (entries.hasMoreElements()) {
                        check()
                        val original = entries.nextElement()
                        if (original.name == "mimetype") continue
                        val entry = ZipEntry(original.name)
                        target.putNextEntry(entry)
                        if (!original.isDirectory) source.getInputStream(original).use { input ->
                            while (true) {
                                check()
                                val n = input.read(buffer)
                                if (n < 0) break
                                target.write(buffer, 0, n)
                            }
                        }
                        target.closeEntry()
                    }
                }
            }
            validate(temp, check)
            success = true
            return temp
        } catch (e: EpubFailure) { throw e }
        catch (e: java.util.concurrent.CancellationException) { throw e }
        catch (_: Exception) { throw EpubFailure("epub_prepare") }
        finally { if (!success) temp.delete() }
    }
}
