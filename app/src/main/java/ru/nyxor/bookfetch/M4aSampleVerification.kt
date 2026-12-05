package ru.nyxor.bookfetch

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException

/** Fast, conservative verification of native muxer output. Does not trust mdat
 * as a flat audio stream: stsc/stco/stsz determine each actual access unit. */
internal object M4aSampleVerification {
    private const val MAX_TABLE = 16 * 1024 * 1024
    private const val MAX_SAMPLE = 1024 * 1024
    private const val MAX_COUNT = 4_000_000L
    private data class Box(val name: String, val start: Long, val end: Long, val header: Int) {
        val body get() = start + header
    }
    private fun boxes(f: RandomAccessFile, start: Long, end: Long): List<Box> {
        val result = mutableListOf<Box>()
        var pos = start
        while (pos < end) {
            require(end-pos >= 8 && result.size < 10000)
            f.seek(pos)
            val size = f.readInt().toLong() and 0xffffffffL
            val name = String(ByteArray(4).also { f.readFully(it) },Charsets.ISO_8859_1)
            val header = if (size == 1L) 16 else 8
            require(end-pos >= header)
            val n = when (size) { 0L -> end-pos; 1L -> f.readLong(); else -> size }
            require(n in header.toLong()..(end-pos))
            result.add(Box(name,pos,pos+n,header))
            pos += n
        }
        return result
    }
    private fun one(list: List<Box>, name: String) = list.single { it.name == name }
    private fun children(f: RandomAccessFile,b: Box) = boxes(f,b.body,b.end)
    private fun rawTable(f: RandomAccessFile,b: Box): ByteBuffer {
        require(b.end-b.body in 8..MAX_TABLE.toLong())
        f.seek(b.body)
        val data = ByteArray((b.end-b.body).toInt()).also { f.readFully(it) }
        return ByteBuffer.wrap(data)
    }
    private fun table(f: RandomAccessFile,b: Box): ByteBuffer = rawTable(f,b).also { require(it.int == 0) }

    /** AAC roll recovery groups describe decoder preroll, not sample sizes,
     * offsets or timestamps. Accept only the bounded version-1 descriptions
     * and version-0 mappings used by ordinary AAC muxers. All other group
     * types and malformed mappings retain the native verifier fallback. */
    private fun checkRollGroups(f: RandomAccessFile,stbl: List<Box>,samples: Long) {
        val groups = stbl.filter { it.name == "sgpd" || it.name == "sbgp" }
        if (groups.isEmpty()) return
        require(groups.size == 2) { "unpaired sample groups" }
        val desc = rawTable(f,one(groups,"sgpd"))
        val map = rawTable(f,one(groups,"sbgp"))
        val roll = 0x726f6c6c
        require(desc.int == 0x01000000 && desc.int == roll && u(desc) == 2L) { "unsupported sample group description" }
        val entries = count(desc,2)
        require(entries <= 1024) { "too many roll descriptions" }
        repeat(entries) {
            require(desc.short <= 0) { "unsupported forward roll recovery" }
        }
        require(map.int == 0 && map.int == roll) { "unsupported sample group mapping" }
        val runs = count(map,8)
        var covered = 0L
        repeat(runs) {
            val n = u(map)
            val index = u(map)
            require(n > 0 && n <= samples-covered && index <= entries.toLong()) { "invalid roll mapping" }
            covered += n
        }
        require(covered == samples) { "incomplete roll mapping" }
    }
    private fun u(b: ByteBuffer) = b.int.toLong() and 0xffffffffL
    private fun count(b: ByteBuffer, stride: Int): Int {
        val n = u(b)
        require(n in 1..MAX_COUNT && n*stride == b.remaining().toLong())
        return n.toInt()
    }
    private fun scale(f: RandomAccessFile,b: Box): Long {
        require(b.end-b.body >= 20)
        f.seek(b.body)
        val version = f.readUnsignedByte()
        val at = when(version) { 0 -> 12; 1 -> 20; else -> error("unsupported mdhd") }
        require(b.end-b.body >= at+4)
        f.seek(b.body+at)
        return (f.readInt().toLong() and 0xffffffffL).also { require(it in 1..1_000_000L) }
    }
    suspend fun verify(file: File,rate: Int,samples: Long,expected: ByteArray,
        progress: suspend (Long,Long) -> Unit,check: () -> Unit,
        onRejected: (String) -> Unit = {}): Boolean {
        if (samples !in 1..MAX_COUNT || expected.size != 32 || rate !in 7350..96000) return false
        try {
            check()
            RandomAccessFile(file,"r").use { f ->
                val top = boxes(f,0,f.length())
                require(top.all { it.name in setOf("ftyp","free","skip","wide","moov","mdat") })
                one(top,"ftyp")
                val mdat = one(top,"mdat")
                val movie = children(f,one(top,"moov"))
                require(movie.none { it.name in setOf("mvex","cmov","rmra") })
                val track = children(f,one(movie,"trak"))
                require(track.none { it.name == "edts" })
                val media = children(f,one(track,"mdia"))
                val clock = scale(f,one(media,"mdhd"))
                val handler = one(media,"hdlr")
                require(handler.end-handler.body >= 12)
                f.seek(handler.body+8)
                require(String(ByteArray(4).also { f.readFully(it) },Charsets.ISO_8859_1) == "soun")
                val minf = children(f,one(media,"minf"))
                val stbl = children(f,one(minf,"stbl"))
                require(stbl.all { it.name in setOf("stsd","stts","stsc","stsz","stco","co64","stss","free","sgpd","sbgp") }) { "unsupported sample table" }
                checkRollGroups(f,stbl,samples)
                val description = one(stbl,"stsd")
                require(description.end-description.body >= 16)
                f.seek(description.body)
                require(f.readInt() == 0 && f.readInt() == 1)
                val entrySize = f.readInt().toLong() and 0xffffffffL
                require(entrySize == description.end-description.body-8 &&
                    String(ByteArray(4).also { f.readFully(it) },Charsets.ISO_8859_1) == "mp4a")
                val sizes = table(f,one(stbl,"stsz"))
                val fixed = u(sizes)
                require(u(sizes) == samples && (if(fixed == 0L) sizes.remaining().toLong() == samples*4 else sizes.remaining() == 0))
                val mapping = table(f,one(stbl,"stsc"))
                val maps = count(mapping,12)
                val offsetsBox = stbl.single { it.name in setOf("stco","co64") }
                val offsets = table(f,offsetsBox)
                val wide = offsetsBox.name == "co64"
                val chunks = count(offsets,if(wide) 8 else 4)
                val timing = table(f,one(stbl,"stts"))
                val runs = count(timing,8)
                require(u(mapping) == 1L)
                var perChunk = u(mapping)
                require(u(mapping) == 1L && perChunk in 1..samples)
                var mapIndex = 1
                var nextChunk = if(mapIndex < maps) u(mapping) else Long.MAX_VALUE
                require(nextChunk > 1 && (nextChunk == Long.MAX_VALUE || nextChunk <= chunks))
                var runIndex = 1
                var remainingRun = u(timing)
                var delta = u(timing)
                require(remainingRun in 1..samples && delta > 0)
                val hash = MessageDigest.getInstance("SHA-256")
                val bytes = ByteArray(MAX_SAMPLE)
                val length = ByteArray(4)
                var done = 0L
                var ticks = 0L
                var position = mdat.body
                var lastUpdate = System.nanoTime()
                FileInputStream(file).use { stream ->
                    stream.channel.position(position)
                    DataInputStream(BufferedInputStream(stream,256*1024)).use { input ->
                        for (chunk in 1..chunks) {
                            check()
                            if (chunk.toLong() == nextChunk) {
                                perChunk = u(mapping)
                                require(perChunk in 1..samples && u(mapping) == 1L)
                                mapIndex++
                                nextChunk = if (mapIndex < maps) u(mapping) else Long.MAX_VALUE
                                require(nextChunk > chunk && (nextChunk == Long.MAX_VALUE || nextChunk <= chunks))
                            }
                            val offset = if (wide) offsets.long else u(offsets)
                            require(offset in position..mdat.end)
                            var gap = offset-position
                            while (gap > 0) {
                                val skipped = input.skip(gap)
                                if (skipped > 0) gap -= skipped else { require(input.read() >= 0); gap-- }
                            }
                            position = offset
                            repeat(perChunk.toInt()) {
                                check()
                                require(done < samples && remainingRun > 0 && ticks <= Long.MAX_VALUE/1_000_000L)
                                require(AudioMerge.nearTime(ticks*1_000_000L/clock,AudioMerge.timeUs(done,rate)))
                                val n = if (fixed == 0L) u(sizes) else fixed
                                require(n in 1 until MAX_SAMPLE.toLong() && n <= mdat.end-position)
                                val size = n.toInt()
                                length[0]=(size ushr 24).toByte(); length[1]=(size ushr 16).toByte()
                                length[2]=(size ushr 8).toByte(); length[3]=size.toByte()
                                input.readFully(bytes,0,size)
                                hash.update(length)
                                hash.update(bytes,0,size)
                                position += n; done++
                                require(ticks <= Long.MAX_VALUE-delta)
                                ticks += delta
                                remainingRun--
                                if (remainingRun == 0L && runIndex < runs) {
                                    remainingRun = u(timing); delta = u(timing); runIndex++
                                    require(remainingRun in 1..samples && delta > 0)
                                }
                                val now = System.nanoTime()
                                if(now-lastUpdate >= 250_000_000L) {
                                    progress(done,samples); lastUpdate=now
                                }
                            }
                        }
                    }
                }
                require(done == samples && mapIndex == maps && runIndex == runs && remainingRun == 0L &&
                    !sizes.hasRemaining() && !offsets.hasRemaining() && !timing.hasRemaining() &&
                    ticks <= Long.MAX_VALUE/1_000_000L &&
                    AudioMerge.nearTime(ticks*1_000_000L/clock,AudioMerge.timeUs(done,rate)))
                require(hash.digest().contentEquals(expected)) { "sample payload hash mismatch" }
                progress(done,samples)
                return true
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            check()
            val line = e.stackTrace.firstOrNull { it.className.startsWith(M4aSampleVerification::class.java.name) }?.lineNumber
            onRejected((e.message ?: e.javaClass.simpleName) + " (verifier line " + line + ")")
            return false
        }
    }
}
