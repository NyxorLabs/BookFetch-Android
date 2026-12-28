package ru.nyxor.bookfetch.provider.litres

import java.io.File
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import ru.nyxor.bookfetch.AudioLimits
import ru.nyxor.bookfetch.AudioOutput
import ru.nyxor.bookfetch.EpubFailure

/** Check every record with the same bounded streaming validation for both routes. */
internal object LitresAudioZip {
    internal const val WORK_DIRECTORY = "zip-chapters"

    fun verify(file: File, check: () -> Unit) {
        inspect(file, null, check)
    }

    /** The caller supplies the app-private directory for this job. The paths in
     * the ZIP never become filesystem paths, and extracted files are scoped to consume. */
    suspend fun <T> withExtractedMp3(file: File, jobDirectory: File, check: () -> Unit,
        consume: suspend (File, List<File>) -> T): T {
        check()
        val work = File(jobDirectory, WORK_DIRECTORY)
        if (!work.mkdir()) throw EpubFailure("audio_cache")
        var failure: Throwable? = null
        try {
            val chapters = inspect(file, work, check)
            check()
            return consume(work, chapters)
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            if (!work.deleteRecursively()) {
                val cleanup = EpubFailure("audio_cache")
                failure?.addSuppressed(cleanup) ?: throw cleanup
            }
        }
    }

    private fun inspect(file: File, work: File?, check: () -> Unit): List<File> {
        try {
            check()
            if (!file.isFile || file.length() <= 0) throw EpubFailure("audio_invalid")
            val budget = if (file.length() > Long.MAX_VALUE / 64) Long.MAX_VALUE else file.length() * 64
            ZipFile(file).use { zip ->
                if (zip.size() !in 1..(AudioLimits.MAX_CHAPTERS * 2)) throw EpubFailure("audio_invalid")
                val entries = zip.entries().toList()
                val names = mutableSetOf<String>()
                val mp3 = mutableListOf<ZipEntry>()
                var declared = 0L
                for (entry in entries) {
                    check()
                    val name = entry.name.removeSuffix("/")
                    if (name.isBlank() || name.contains('\\') || name.contains(':') ||
                        name.any { it.isISOControl() } ||
                        name.split('/').any { it.isEmpty() || it == "." || it == ".." } ||
                        !names.add(name.lowercase(Locale.ROOT))) throw EpubFailure("audio_invalid")
                    if (entry.size < 0 || entry.crc < 0 || entry.size > budget - declared ||
                        (entry.isDirectory && entry.size != 0L)) throw EpubFailure("audio_invalid")
                    declared += entry.size
                    if (!entry.isDirectory && name.endsWith(".mp3", ignoreCase = true)) {
                        if (entry.size <= 0 || mp3.size == AudioLimits.MAX_CHAPTERS) throw EpubFailure("audio_invalid")
                        mp3.add(entry)
                    }
                }
                if (mp3.isEmpty()) throw EpubFailure("audio_invalid")
                val destinations = if (work == null) emptyMap() else {
                    val ordered = orderChapters(mp3)
                    ordered.mapIndexed { i, entry ->
                        entry to File(work, AudioOutput.chapterName(i + 1, ordered.size, "mp3"))
                    }.toMap()
                }

                val buffer = ByteArray(65536)
                var total = 0L
                for (entry in entries) {
                    check()
                    val crc = CRC32()
                    var read = 0L
                    destinations[entry]?.outputStream().use { output ->
                        zip.getInputStream(entry).use { input ->
                            while (true) {
                                check()
                                val n = input.read(buffer)
                                if (n < 0) break
                                if (n.toLong() > entry.size - read || n.toLong() > budget - total)
                                    throw EpubFailure("audio_invalid")
                                read += n
                                total += n
                                crc.update(buffer, 0, n)
                                output?.write(buffer, 0, n)
                            }
                        }
                    }
                    if (read != entry.size || crc.value != entry.crc) throw EpubFailure("audio_invalid")
                }
                return destinations.values.toList()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { throw e }
        catch (_: Exception) { check(); throw EpubFailure("audio_invalid") }
    }

    // LitRes' audiobook submission format numbers chapters as *_01.mp3, *_02.mp3, etc.
    // The central directory order is not the book order. Require one complete, unambiguous series.
    private val numbered = Regex("([A-Za-z0-9_]+_)?([0-9]+)\\.mp3", RegexOption.IGNORE_CASE)

    private fun orderChapters(mp3: List<ZipEntry>): List<ZipEntry> {
        val chapters = mp3.filterNot { it.name.substringAfterLast('/').equals("sample.mp3", ignoreCase = true) }
        if (chapters.isEmpty()) throw EpubFailure("audio_invalid")
        if (chapters.size == 1) return chapters
        val directory = chapters.first().name.substringBeforeLast('/', "")
        val byNumber = arrayOfNulls<ZipEntry>(chapters.size)
        var prefix: String? = null
        for (entry in chapters) {
            val local = numbered.matchEntire(entry.name.substringAfterLast('/')) ?: throw EpubFailure("audio_zip_order")
            val stem = local.groupValues[1].lowercase(Locale.ROOT)
            val index = local.groupValues[2].toIntOrNull()?.takeIf { it in 1..chapters.size }
                ?: throw EpubFailure("audio_zip_order")
            if (entry.name.substringBeforeLast('/', "") != directory ||
                (prefix != null && prefix != stem) || byNumber[index - 1] != null)
                throw EpubFailure("audio_zip_order")
            prefix = stem
            byNumber[index - 1] = entry
        }
        return byNumber.map { requireNotNull(it) }
    }
}
