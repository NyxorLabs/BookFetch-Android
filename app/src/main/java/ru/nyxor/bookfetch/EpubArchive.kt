package ru.nyxor.bookfetch

import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipFile
import java.util.Locale

class EpubFailure(val code: String) : IOException(code)

object EpubArchive {
    const val MAX_BYTES = 100L * 1024 * 1024
    private const val MAX_EXPANDED = 300L * 1024 * 1024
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

    fun validate(file: File, check: () -> Unit = {}) {
        if (file.length() !in 1..MAX_BYTES) throw EpubFailure("invalid")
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
                    if (++count > 5000 || !safeName(entry.name) ||
                        !names.add(entry.name.removeSuffix("/"))) throw EpubFailure("invalid")
                    if (entry.name.lowercase(Locale.ROOT) in protected) throw EpubFailure("protected")
                    if (entry.size < 0 || entry.size > MAX_EXPANDED - expanded) throw EpubFailure("invalid")
                    if (entry.isDirectory) continue
                    val crc = CRC32()
                    var actual = 0L
                    zip.getInputStream(entry).use { input ->
                        while (true) {
                            check()
                            val n = input.read(buffer)
                            if (n < 0) break
                            actual += n
                            expanded += n
                            if (actual > entry.size || expanded > MAX_EXPANDED) throw EpubFailure("invalid")
                            crc.update(buffer, 0, n)
                        }
                    }
                    if (actual != entry.size || crc.value != entry.crc) throw EpubFailure("invalid")
                }
                val mime = zip.getEntry("mimetype") ?: throw EpubFailure("invalid")
                if (mime.isDirectory || mime.size != 20L || zip.getInputStream(mime).use {
                        it.readBytes().toString(Charsets.US_ASCII)
                    } != "application/epub+zip") throw EpubFailure("invalid")
                val container = zip.getEntry("META-INF/container.xml") ?: throw EpubFailure("invalid")
                if (container.isDirectory || container.size !in 1..1048576 ||
                    names.none { it.endsWith(".opf", ignoreCase = true) }) throw EpubFailure("invalid")
            }
        } catch (e: EpubFailure) { throw e }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { throw EpubFailure("invalid") }
    }
}
