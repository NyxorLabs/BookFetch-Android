package ru.nyxor.bookfetch

import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import ru.nyxor.bookfetch.mp3.LameEncoder

data class Mp3Progress(val chapterIndex: Int, val permille: Int?, val decodedMs: Long) {
    val unitsDone: Long get() = chapterIndex * 1000L + (permille ?: 0)
}

/** A missing duration is unknown, not zero percent. Only EOS and successful finalization may report 1000. */
fun mp3ChapterPermille(decodedUs: Long, durationUs: Long): Int? =
    if (durationUs <= 0) null else (decodedUs.coerceAtLeast(0).toDouble() / durationUs * 1000).toInt().coerceIn(0,999)

/** Estimate the audio timeline from actual consecutive packet timestamps.
 * Ignore unreliable timelines rather than displaying a misleading percent. */
class Mp3PacketTimeline {
    private var first = -1L
    private var last = -1L
    private var delta = 0L
    private var valid = true
    fun add(timeUs: Long): Boolean {
        if (!valid || timeUs < 0 || (last >= 0 && (timeUs <= last || timeUs-last > 1_000_000L))) {
            valid = false
            return false
        }
        if (first < 0) first = timeUs else delta = timeUs-last
        last = timeUs
        return true
    }
    fun durationUs(): Long? =
        if (valid && first >= 0 && delta > 0 && last-first <= Long.MAX_VALUE-delta)
            last-first+delta else null
}

/** Decode only already authorized, unencrypted local audio. Encode a continuous
 * PCM stream without writing an intermediate WAV or modifying cached chapters. */
object Mp3Transcoder {
    suspend fun convert(sources: List<File>, target: File, encoding: Mp3Encoding, limit: Long,
        progress: suspend (Mp3Progress) -> Unit, check: () -> Unit) {
        require(!target.exists() && sources.isNotEmpty())
        var encoder: LameEncoder? = null
        var config: LocalPcmDecoder.Pcm? = null
        var success = false
        var lastDecodedMs = 0L
        try {
            check()
            RandomAccessFile(target,"rw").use { out ->
                fun write(data: ByteArray) {
                    check()
                    if (data.size.toLong() > limit-out.filePointer) throw EpubFailure("audio_transcode_limit")
                    out.write(data)
                }
                for ((index,source) in sources.withIndex()) {
                    Log.i("BookFetchAudio", "MP3 chapter ${index+1}/${sources.size} start; sourceBytes=${source.length()}")
                    progress(Mp3Progress(index,null,0))
                    lastDecodedMs = LocalPcmDecoder.decode(source,check,report = { part, decodedMs ->
                        progress(Mp3Progress(index,part,decodedMs))
                    }) { format, samples, frames ->
                        if (config == null) {
                            config = format
                            encoder = LameEncoder(format.rate,format.channels,encoding.kbps,encoding.vbr)
                        } else require(config == format) { "Incompatible chapter PCM format" }
                        write(requireNotNull(encoder).encode(samples,frames))
                    }
                    Log.i("BookFetchAudio", "MP3 chapter ${index+1}/${sources.size} decodedMs=$lastDecodedMs; outputBytes=${out.length()}")
                    if (index < sources.lastIndex) progress(Mp3Progress(index,1000,lastDecodedMs))
                }
                val enc = requireNotNull(encoder)
                Log.i("BookFetchAudio", "MP3 finalizing output")
                write(enc.finish())
                val tag = enc.finalTag()
                require(tag.size.toLong() <= out.length())
                out.seek(0)
                write(tag)
                out.fd.sync()
                require(out.length() in 1..limit)
            }
            progress(Mp3Progress(sources.lastIndex,1000,lastDecodedMs))
            Log.i("BookFetchAudio", "MP3 output finalized; bytes=${target.length()}")
            success = true
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { throw e }
        catch (e: LinkageError) { check(); Log.e("BookFetchAudio", "MP3 native failure: " + e.javaClass.simpleName); throw EpubFailure("audio_transcode") }
        catch (e: Exception) { check(); Log.e("BookFetchAudio", "MP3 conversion failure: " + e.javaClass.simpleName); throw EpubFailure("audio_transcode") }
        finally {
            encoder?.close()
            if (!success) target.delete()
        }
    }

}
