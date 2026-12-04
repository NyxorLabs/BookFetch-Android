package ru.nyxor.bookfetch

import java.net.URI
import java.util.zip.ZipFile
import org.w3c.dom.Element
import kotlinx.coroutines.CancellationException

/** Repair cover declarations only. Never fetch, replace or remove image payloads. */
internal object EpubCover {
    private const val OPF = "http://www.idpf.org/2007/opf"
    private const val XHTML = "http://www.w3.org/1999/xhtml"
    private const val MAX_IMAGE = 8L * 1024 * 1024
    private fun children(root: Element, ns: String, name: String) = EpubArchive.children(root, ns, name)
    private fun properties(item: Element) = item.getAttribute("properties").split(Regex("\\s+")).filter { it.isNotBlank() }

    internal fun resource(base: String, href: String): String? {
        return try {
            val uri = URI(href)
            val path = uri.path ?: return null
            if (uri.isAbsolute || uri.rawAuthority != null || uri.rawQuery != null ||
                uri.rawFragment != null || path.isBlank() || path.startsWith("/") ||
                path.any { it == '\\' || it == ':' || it.isISOControl() }) return null
            val parts = base.split('/').dropLast(1).toMutableList()
            for (part in path.split('/')) {
                when (part) {
                    "", "." -> if (part.isEmpty()) return null
                    ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
                    else -> parts.add(part)
                }
            }
            parts.joinToString("/").takeIf(EpubArchive::safeName)
        } catch (_: Exception) { null }
    }

    private fun image(zip: ZipFile, path: String?, mime: String): Boolean {
        if (path == null) return false
        val entry = zip.getEntry(path) ?: return false
        if (entry.isDirectory || entry.size !in 12..MAX_IMAGE) return false
        val bytes = zip.getInputStream(entry).use { ByteArray(12).also { bytes -> java.io.DataInputStream(it).readFully(bytes) } }
        fun matches(vararg signature: Int) = bytes.size >= signature.size &&
            signature.indices.all { (bytes[it].toInt() and 255) == signature[it] }
        return when (mime) {
            "image/jpeg" -> matches(255, 216, 255)
            "image/png" -> matches(137, 80, 78, 71, 13, 10, 26, 10)
            "image/gif" -> matches(71, 73, 70, 56, 55, 97) || matches(71, 73, 70, 56, 57, 97)
            "image/webp" -> matches(82, 73, 70, 70) && bytes.size == 12 &&
                bytes.copyOfRange(8, 12).toString(Charsets.US_ASCII) == "WEBP"
            else -> false
        }
    }

    private fun firstImage(zip: ZipFile, opf: String, pkg: Element, items: List<Element>): Element? {
        val spine = children(pkg, OPF, "spine").firstOrNull() ?: return null
        val ref = children(spine, OPF, "itemref").firstOrNull()?.getAttribute("idref") ?: return null
        val first = items.singleOrNull { it.getAttribute("id") == ref } ?: return null
        if (first.getAttribute("media-type") !in setOf("application/xhtml+xml", "text/html")) return null
        val path = resource(opf, first.getAttribute("href")) ?: return null
        val entry = zip.getEntry(path) ?: return null
        if (entry.size !in 1..524288) return null
        val html = try { EpubArchive.xml(zip, path) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { return null }
        if (html.namespaceURI != XHTML || html.localName != "html") return null
        val body = children(html, XHTML, "body").singleOrNull() ?: return null
        if (body.textContent.isNotBlank()) return null
        val elements = body.getElementsByTagName("*")
        // Only a simple image-only page. Avoid guessing with SVG, media,
        // scripts, forms, linked content or multiple illustrations.
        val allowed = setOf("div", "p", "span", "section", "figure", "img")
        for (i in 0 until elements.length) {
            val el = elements.item(i) as? Element ?: return null
            if (el.namespaceURI != XHTML || el.localName !in allowed) return null
        }
        val images = body.getElementsByTagNameNS(XHTML, "img")
        if (images.length != 1) return null
        val img = images.item(0) as Element
        val name = resource(path, img.getAttribute("src")) ?: return null
        return items.singleOrNull { resource(opf, it.getAttribute("href")) == name &&
            image(zip, name, it.getAttribute("media-type")) }
    }

    /** Returns true if an unambiguous raster cover has been identified. */
    fun normalize(zip: ZipFile, opf: String, pkg: Element, md: Element): Boolean {
        val manifest = children(pkg, OPF, "manifest").singleOrNull() ?: return false
        val items = children(manifest, OPF, "item").filter { it.getAttribute("id").isNotBlank() }
        val marked = items.filter { "cover-image" in properties(it) }
        val metas = children(md, OPF, "meta").filter { it.getAttribute("name") == "cover" }
        // Never overwrite an existing conflicting or unknown declaration.
        if (marked.size > 1 || metas.size > 1) return false
        val legacy = metas.singleOrNull()?.let { meta ->
            items.singleOrNull { it.getAttribute("id") == meta.getAttribute("content") } ?: return false
        }
        if (marked.isNotEmpty() && legacy != null && marked.single() !== legacy) return false
        val cover = marked.singleOrNull() ?: legacy ?: firstImage(zip, opf, pkg, items) ?: return false
        val id = cover.getAttribute("id")
        if (items.count { it.getAttribute("id") == id } != 1) return false
        if (!image(zip, resource(opf, cover.getAttribute("href")), cover.getAttribute("media-type"))) return false
        if (metas.isEmpty()) {
            val name = if (md.prefix.isNullOrEmpty()) "meta" else md.prefix + ":meta"
            md.appendChild(md.ownerDocument.createElementNS(OPF, name).apply {
                setAttribute("name", "cover")
                setAttribute("content", id)
            })
        }
        if (pkg.getAttribute("version").startsWith("3") && "cover-image" !in properties(cover)) {
            cover.setAttribute("properties", (properties(cover) + "cover-image").joinToString(" "))
        }
        return true
    }
}
