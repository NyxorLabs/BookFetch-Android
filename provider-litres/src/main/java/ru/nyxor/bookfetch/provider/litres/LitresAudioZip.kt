package ru.nyxor.bookfetch.provider.litres

import java.io.File
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipFile
import java.util.concurrent.CancellationException
import ru.nyxor.bookfetch.AudioLimits
import ru.nyxor.bookfetch.EpubFailure

/** Original-only archive validation. No entry is ever written to its supplied
 * path. A relative expansion budget bounds the cost of checking untrusted ZIPs,
 * without a fixed audiobook byte quota. */
internal object LitresAudioZip {
    fun verify(file: File, check: () -> Unit) {
        try {
            check()
            if (!file.isFile || file.length() <= 0) throw EpubFailure("audio_invalid")
            val budget = if (file.length() > Long.MAX_VALUE / 64) Long.MAX_VALUE else file.length() * 64
            ZipFile(file).use { zip ->
                if (zip.size() !in 1..(AudioLimits.MAX_CHAPTERS * 2)) throw EpubFailure("audio_invalid")
                val names = mutableSetOf<String>()
                val buffer = ByteArray(65536)
                var total = 0L
                var mp3 = 0
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    check()
                    val entry = entries.nextElement()
                    val name = entry.name.removeSuffix("/")
                    if (name.isBlank() || name.contains('\\') || name.contains(':') ||
                        name.any { it.isISOControl() } ||
                        name.split('/').any { it.isEmpty() || it == "." || it == ".." } ||
                        !names.add(name.lowercase(Locale.ROOT))) throw EpubFailure("audio_invalid")
                    if (entry.size < 0 || entry.crc < 0 ||
                        entry.size > budget - total ||
                        (entry.isDirectory && entry.size != 0L)) throw EpubFailure("audio_invalid")
                    val crc = CRC32()
                    var read = 0L
                    zip.getInputStream(entry).use { input ->
                        while (true) {
                            check()
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (n.toLong() > entry.size - read || n.toLong() > budget - total)
                                throw EpubFailure("audio_invalid")
                            read += n
                            total += n
                            crc.update(buffer,0,n)
                        }
                    }
                    if (read != entry.size || crc.value != entry.crc) throw EpubFailure("audio_invalid")
                    if (!entry.isDirectory && name.endsWith(".mp3",ignoreCase=true)) {
                        if (entry.size <= 0 || ++mp3 > AudioLimits.MAX_CHAPTERS) throw EpubFailure("audio_invalid")
                    }
                }
                if (mp3 == 0) throw EpubFailure("audio_invalid")
            }
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { throw e }
        catch (_: Exception) { check(); throw EpubFailure("audio_invalid") }
    }
}
