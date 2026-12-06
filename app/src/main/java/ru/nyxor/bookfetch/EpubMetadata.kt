package ru.nyxor.bookfetch

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.transform.TransformerFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import kotlinx.coroutines.CancellationException

internal data class EpubSeries(val title: String, val position: String)
internal data class EpubDetails(
    val title: String = "", val authors: List<String> = emptyList(),
    val annotation: String = "", val language: String = "", val date: String = "",
    val publishers: List<String> = emptyList(), val genres: List<String> = emptyList(),
    val series: List<EpubSeries> = emptyList()
)
internal data class PreparedBook(val file: File, val fileStem: String)

internal object EpubMetadata {
    private const val OPF = "http://www.idpf.org/2007/opf"
    private const val DC = "http://purl.org/dc/elements/1.1/"
    private const val CONTAINER = "urn:oasis:names:tc:opendocument:xmlns:container"

    private fun clean(value: Any?, limit: Int = 300): String =
        (value as? String).orEmpty().map { if (it.isISOControl()) ' ' else it }.joinToString("")
            .replace(Regex("\\s+"), " ").trim().take(limit).let {
                if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it
            }

    private fun labels(value: Any?, split: Boolean = false): List<String> {
        val raw = when (value) {
            is String -> if (split) value.split(',') else listOf(value)
            is JSONArray -> (0 until minOf(value.length(), 100)).map { value.opt(it) }
            else -> emptyList()
        }
        return raw.map { if (it is JSONObject) clean(it.opt("name")).ifBlank { clean(it.opt("title")) }
            else clean(it) }.filter { it.isNotBlank() }.distinct().take(30)
    }

    fun fromYandex(root: JSONObject): EpubDetails {
        val book = root.optJSONObject("book") ?: root.optJSONObject("comicbook") ?: root
        val authors = listOf(root, book).map { obj ->
            (labels(obj.opt("authors_objects")) + labels(obj.opt("authors"), true)).distinct().take(30)
        }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val seriesArray = book.optJSONArray("series_list") ?: root.optJSONArray("series_list")
        val series = (0 until minOf(seriesArray?.length() ?: 0, 30)).mapNotNull { i ->
            val item = seriesArray?.optJSONObject(i) ?: return@mapNotNull null
            val title = clean(item.opt("title"))
            if (title.isBlank()) return@mapNotNull null
            val raw = item.opt("position_label").let {
                if (it == null || it == JSONObject.NULL || it == "") item.opt("position") else it
            }
            EpubSeries(title, clean(if (raw is Number || raw is String) raw.toString() else "", 40))
        }
        val year = book.opt("original_year")
        val fallbackYear = when (year) {
            is Number -> year.toString().takeIf { it.matches(Regex("[0-9]{4}")) }.orEmpty()
            is String -> year.takeIf { it.matches(Regex("[0-9]{4}")) }.orEmpty()
            else -> ""
        }
        return EpubDetails(clean(book.opt("title")), authors, clean(book.opt("annotation"), 4000),
            clean(book.opt("language"), 40), clean(book.opt("publication_date"), 40).ifBlank { fallbackYear },
            labels(book.opt("publishers")), labels(book.opt("topics")).filterNot { it in listOf("Виртуальный рассказчик", "Аудио") }, series)
    }

    fun fileStem(title: String, authors: List<String>): String {
        val raw = listOf(authors.joinToString(", "), title).filter { it.isNotBlank() }.joinToString(" - ")
        val safe = raw.map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }
            .joinToString("").trim(' ', '.')
        val result = StringBuilder()
        var bytes = 0
        var offset = 0
        while (offset < safe.length) {
            val cp = safe.codePointAt(offset)
            val chars = String(Character.toChars(cp))
            val size = chars.toByteArray(Charsets.UTF_8).size
            if (bytes + size > 180) break
            result.append(chars)
            bytes += size
            offset += Character.charCount(cp)
        }
        val name = result.toString().trimEnd(' ', '.')
        val reserved = Regex("(?i)CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")
        return name.takeUnless { it.isBlank() || reserved.matches(it.substringBefore('.')) } ?: "Book"
    }

    private fun children(root: Element, ns: String, name: String) = EpubArchive.children(root, ns, name)

    private fun add(md: Element, ns: String, qualified: String): Element =
        md.ownerDocument.createElementNS(ns, qualified).also { md.appendChild(it) }

    private fun update(md: Element, details: EpubDetails, sourceUrl: String) {
        fun scalar(key: String, value: String, onlyMissing: Boolean = false) {
            val v = clean(value, 4000)
            if (v.isBlank() || v.lowercase(Locale.ROOT) in setOf("unknown", "неизвестно", "неизвестное название")) return
            val existing = children(md, DC, key).firstOrNull()
            if (existing != null && onlyMissing) return
            val node = existing ?: add(md, DC, "dc:$key")
            node.textContent = v
        }
        scalar("title", details.title)
        scalar("description", details.annotation)
        scalar("language", details.language)
        scalar("source", sourceUrl)
        scalar("date", details.date, true)
        for ((key, incoming) in listOf("creator" to details.authors, "publisher" to details.publishers, "subject" to details.genres)) {
            val existing = children(md, DC, key).map { clean(it.textContent) }.toMutableSet()
            for (value in incoming) if (value.isNotBlank() && existing.add(value))
                add(md, DC, "dc:$key").textContent = value
        }
        val series = details.series.singleOrNull()
        if (series != null) {
            val metas = children(md, OPF, "meta")
            val existing = metas.firstOrNull { it.getAttribute("name") == "calibre:series" }
            val typed = metas.filter { it.getAttribute("property") == "belongs-to-collection" }.map { clean(it.textContent) }
            if ((existing == null || existing.getAttribute("content") == series.title) &&
                (typed.isEmpty() || series.title in typed)) {
                fun meta(name: String, value: String) {
                    add(md, OPF, if (md.prefix.isNullOrEmpty()) "meta" else md.prefix + ":meta").apply {
                        setAttribute("name", name)
                        setAttribute("content", value)
                    }
                }
                if (existing == null) meta("calibre:series", series.title)
                if (series.position.isNotBlank() && metas.none { it.getAttribute("name") == "calibre:series_index" })
                    meta("calibre:series_index", series.position)
            }
        }
    }

    // Only the package metadata changes. All existing image payloads,
    // rights, identifiers, chapters and other ZIP resources remain intact.
    // Missing compatible cover declarations may be added.
    fun prepare(file: File, details: EpubDetails, sourceUrl: String, fallbackTitle: String,
        check: () -> Unit = {}): PreparedBook {
        EpubArchive.validate(file, check)
        val temp = try { File.createTempFile("epub-meta-", ".part", file.parentFile) }
            catch (_: Exception) { throw EpubFailure("epub_prepare") }
        var success = false
        try {
            var stem = fileStem(fallbackTitle, details.authors)
            ZipFile(file).use { zip ->
                val container = EpubArchive.xml(zip, "META-INF/container.xml")
                val root = children(container, CONTAINER, "rootfiles").firstOrNull()
                    ?.let { children(it, CONTAINER, "rootfile").firstOrNull() }
                    ?: throw EpubFailure("epub_package")
                val path = root.getAttribute("full-path")
                val pkg = EpubArchive.xml(zip, path)
                if (pkg.namespaceURI != OPF || pkg.localName != "package" ||
                    children(pkg, OPF, "manifest").isEmpty()) throw EpubFailure("epub_package")
                val md = children(pkg, OPF, "metadata").firstOrNull() ?: throw EpubFailure("epub_package")
                update(md, details, sourceUrl)
                EpubCover.normalize(zip, path, pkg, md)
                val title = clean(children(md, DC, "title").firstOrNull()?.textContent).ifBlank { fallbackTitle }
                val authors = children(md, DC, "creator").map { clean(it.textContent) }.filter { it.isNotBlank() }.distinct()
                stem = fileStem(title, authors)
                val bytes = ByteArrayOutputStream().use { out ->
                    TransformerFactory.newInstance().newTransformer().apply {
                        setOutputProperty(OutputKeys.ENCODING, "UTF-8")
                        setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no")
                    }.transform(DOMSource(pkg.ownerDocument), StreamResult(out))
                    out.toByteArray()
                }
                if (bytes.size > 1048576) throw EpubFailure("epub_package")
                ZipOutputStream(temp.outputStream().buffered()).use { target ->
                    val mime = "application/epub+zip".toByteArray(Charsets.US_ASCII)
                    target.putNextEntry(ZipEntry("mimetype").apply {
                        method = ZipEntry.STORED
                        size = mime.size.toLong()
                        compressedSize = size
                        crc = CRC32().apply { update(mime) }.value
                    })
                    target.write(mime)
                    target.closeEntry()
                    val entries = zip.entries()
                    val buffer = ByteArray(65536)
                    while (entries.hasMoreElements()) {
                        check()
                        val entry = entries.nextElement()
                        if (entry.name == "mimetype") continue
                        target.putNextEntry(ZipEntry(entry.name))
                        if (entry.name == path) target.write(bytes)
                        else if (!entry.isDirectory) zip.getInputStream(entry).use { input ->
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
            EpubArchive.validate(temp, check)
            success = true
            return PreparedBook(temp, stem)
        } catch (e: EpubFailure) { throw e }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { throw EpubFailure("epub_prepare") }
        finally { if (!success) temp.delete() }
    }
}
