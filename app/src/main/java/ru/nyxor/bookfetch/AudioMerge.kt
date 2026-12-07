package ru.nyxor.bookfetch

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException

/** AAC-LC access units, no decoding or encoding. All source files are read-only. */
internal object AudioMerge {
    private const val BUFFER = 1024 * 1024
    private const val MAX_SAMPLES = 10_000_000L
    private data class Config(val rate: Int, val channels: Int, val csd: ByteArray) {
        fun matches(other: Config) = rate == other.rate && channels == other.channels && csd.contentEquals(other.csd)
        fun format() = MediaFormat.createAudioFormat("audio/mp4a-latm",rate,channels).apply {
            setByteBuffer("csd-0",ByteBuffer.wrap(csd))
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfoAacLc)
        }
    }
    private const val MediaCodecInfoAacLc = 2
    private fun config(extractor: MediaExtractor): Config {
        require(extractor.trackCount == 1 && extractor.drmInitData == null && extractor.getCasInfo(0) == null)
        val f = extractor.getTrackFormat(0)
        require(f.getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm")
        val rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val csd = requireNotNull(f.getByteBuffer("csd-0")).duplicate()
        require(csd.remaining() in 2..64)
        val data = ByteArray(csd.remaining()).also { csd.get(it) }
        val a = data[0].toInt() and 255
        val b = data[1].toInt() and 255
        val rates = intArrayOf(96000,88200,64000,48000,44100,32000,24000,22050,16000,12000,11025,8000,7350)
        val rateIndex = ((a and 7) shl 1) or (b shr 7)
        require(a shr 3 == 2 && rateIndex in rates.indices && rates[rateIndex] == rate &&
            channels in 1..2 && ((b shr 3) and 15) == channels && b and 7 == 0)
        return Config(rate,channels,data)
    }
    internal fun timeUs(samples: Long, rate: Int): Long {
        require(samples in 0..MAX_SAMPLES && rate in 7350..96000)
        return samples * 1024L * 1_000_000L / rate
    }
    internal fun nearTime(actual: Long, expected: Long): Boolean =
        actual >= 0 && expected >= 0 && kotlin.math.abs(actual-expected) <= 2L

    private fun digestSample(digest: MessageDigest, buffer: ByteBuffer, n: Int, sizeBytes: ByteArray) {
        sizeBytes[0] = (n ushr 24).toByte(); sizeBytes[1] = (n ushr 16).toByte()
        sizeBytes[2] = (n ushr 8).toByte(); sizeBytes[3] = n.toByte()
        digest.update(sizeBytes)
        val copy = buffer.duplicate()
        copy.position(0); copy.limit(n)
        digest.update(copy)
    }
    internal data class Proof(val rate: Int, val channels: Int, val csd: ByteArray,
        val samples: Long, val digest: ByteArray, val fast: Boolean)

    /** The tagged copy uses the same sample tables and encoded data. On unknown
     * layouts the caller retains its original native validation. */
    suspend fun verifyTagged(file: File, proof: Proof, check: () -> Unit): Boolean {
        if (!proof.fast) return false
        val extractor = MediaExtractor()
        try {
            check()
            extractor.setDataSource(file.absolutePath)
            if (!Config(proof.rate,proof.channels,proof.csd).matches(config(extractor))) return false
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { check(); return false }
        finally { extractor.release() }
        return M4aSampleVerification.verify(file,proof.rate,proof.samples,proof.digest,{ _, _ -> },check)
    }

    suspend fun combine(sources: List<File>, target: File,
        progress: suspend (stage: String, done: Long, total: Long?) -> Unit,
        check: () -> Unit): Proof? {
        require(!target.exists())
        if (sources.isEmpty() || sources.size > AudioLimits.MAX_CHAPTERS ||
            sources.any { it.extension != "m4a" || it.length() !in 1..AudioLimits.MAX_CHAPTER_BYTES } ||
            sources.sumOf { it.length() } > AudioLimits.MAX_SOURCE_BYTES) return null
        var muxer: MediaMuxer? = null
        var success = false
        try {
            val buffer = ByteBuffer.allocateDirect(BUFFER)
            val sizeBytes = ByteArray(4)
            val before = MessageDigest.getInstance("SHA-256")
            var reference: Config? = null
            var track = -1
            var samples = 0L
            var payload = 0L
            val info = MediaCodec.BufferInfo()
            for ((index,file) in sources.withIndex()) {
                progress("audio_merge",index.toLong(),sources.size.toLong())
                check()
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(file.absolutePath)
                    val current = config(extractor)
                    if (reference == null) {
                        reference = current
                        val writer = MediaMuxer(target.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                        muxer = writer
                        track = writer.addTrack(current.format())
                        writer.start()
                    } else require(reference.matches(current))
                    val writer = requireNotNull(muxer)
                    extractor.selectTrack(0)
                    val origin = extractor.sampleTime
                    require(origin >= 0)
                    var chapterSamples = 0L
                    while (extractor.sampleTrackIndex >= 0) {
                        check()
                        require(samples < MAX_SAMPLES && extractor.sampleTrackIndex == 0 &&
                            extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC.inv() == 0)
                        require(nearTime(extractor.sampleTime-origin,timeUs(chapterSamples,current.rate)))
                        buffer.clear()
                        val n = extractor.readSampleData(buffer,0)
                        require(n in 1 until BUFFER)
                        payload += n
                        require(payload <= AudioLimits.MAX_SOURCE_BYTES)
                        digestSample(before,buffer,n,sizeBytes)
                        buffer.position(0); buffer.limit(n)
                        info.set(0,n,timeUs(samples,current.rate),MediaCodec.BUFFER_FLAG_KEY_FRAME)
                        writer.writeSampleData(track,buffer,info)
                        samples++; chapterSamples++
                        if (!extractor.advance()) break
                    }
                    require(chapterSamples > 0)
                } finally { extractor.release() }
                require(target.length() <= AudioLimits.MAX_SOURCE_BYTES)
                progress("audio_merge",(index+1).toLong(),sources.size.toLong())
            }
            progress("audio_merge_finalize",0,null)
            val writer = requireNotNull(muxer)
            val expectedConfig = requireNotNull(reference)
            // Explicit end timestamp provides the duration of the final access unit.
            info.set(0,0,timeUs(samples,expectedConfig.rate),MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            buffer.clear()
            writer.writeSampleData(track,buffer,info)
            writer.stop()
            writer.release()
            muxer = null
            require(target.length() in 1..AudioLimits.MAX_SOURCE_BYTES)
            progress("audio_merge_verify",0,samples)
            val expectedDigest = before.digest()
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(target.absolutePath)
                require(expectedConfig.matches(config(extractor)))
                extractor.selectTrack(0)
                val fast = M4aSampleVerification.verify(target,expectedConfig.rate,samples,expectedDigest,
                    { done,total -> progress("audio_merge_verify",done,total) },check)
                if (fast) {
                    success = true
                    return Proof(expectedConfig.rate,expectedConfig.channels,expectedConfig.csd,samples,expectedDigest,true)
                }
                progress("audio_merge_verify",0,samples)
                val after = MessageDigest.getInstance("SHA-256")
                var count = 0L
                var lastUpdate = System.nanoTime()
                while (extractor.sampleTrackIndex >= 0) {
                    check()
                    require(count < samples && extractor.sampleTrackIndex == 0 &&
                        extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC.inv() == 0)
                    require(nearTime(extractor.sampleTime,timeUs(count,expectedConfig.rate)))
                    buffer.clear()
                    val n = extractor.readSampleData(buffer,0)
                    require(n in 1 until BUFFER)
                    digestSample(after,buffer,n,sizeBytes)
                    count++
                    val now = System.nanoTime()
                    if (now-lastUpdate >= 250_000_000L) {
                        progress("audio_merge_verify",count,samples)
                        lastUpdate = now
                    }
                    if (!extractor.advance()) break
                }
                require(count == samples && expectedDigest.contentEquals(after.digest()))
                progress("audio_merge_verify",count,samples)
            } finally { extractor.release() }
            success = true
            return Proof(expectedConfig.rate,expectedConfig.channels,expectedConfig.csd,samples,expectedDigest,false)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { check(); return null }
        finally {
            muxer?.let { runCatching { it.release() } }
            if (!success) target.delete()
        }
    }
}
