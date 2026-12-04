package ru.nyxor.bookfetch

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import org.json.JSONObject

/** Metadata-only writer. Original encoded samples and cached files are never modified.
 * Unsupported container variants are left intact by the caller. */
internal object AudioTags {
    private const val MAX_TAG = 4 * 1024 * 1024
    private val latin = Charsets.ISO_8859_1
    private class Unsupported(val reason: String = "structure") : Exception()
    private fun valid(value: Boolean, reason: String = "structure") { if (!value) throw Unsupported(reason) }
    private fun int(n: Int) = ByteBuffer.allocate(4).putInt(n).array()
    private fun short(n: Int) = ByteBuffer.allocate(2).putShort(n.toShort()).array()
    private fun uint(b: ByteArray, offset: Int): Long =
        ByteBuffer.wrap(b, offset, 4).int.toLong() and 0xffffffffL
    private fun sync(n: Int) = byteArrayOf((n shr 21 and 127).toByte(), (n shr 14 and 127).toByte(),
        (n shr 7 and 127).toByte(), (n and 127).toByte())
    private fun unsyncSize(b: ByteArray, offset: Int): Int {
        var n = 0
        for (i in offset until offset + 4) {
            val x = b[i].toInt() and 255
            valid(x < 128)
            n = n * 128 + x
        }
        return n
    }
    private fun bytes(vararg chunks: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        chunks.forEach { write(it) }
    }.toByteArray()
    private fun clean(s: String, max: Int = 2000) = s.map { if (it.isISOControl()) ' ' else it }.joinToString("")
        .trim().take(max).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
    internal data class Fields(val title: String, val album: String, val artist: String, val narrator: String,
        val series: String, val seriesIndex: String, val date: String, val description: String,
        val source: String, val track: Int, val count: Int) {
        val comment: String get() = listOf(
            narrator.takeIf { it.isNotBlank() }?.let { "Narrator: $it" },
            series.takeIf { it.isNotBlank() }?.let { "Series: $it" },
            seriesIndex.takeIf { it.isNotBlank() }?.let { "Series index: $it" },
            description.takeIf { it.isNotBlank() }, source.takeIf { it.isNotBlank() }
        ).filterNotNull().joinToString("; ")
    }

    fun fields(tags: JSONObject, chapterTitle: String, track: Int, count: Int): Fields {
        require(track in 1..count && count in 1..AudioExport.MAX_CHAPTERS)
        fun tag(key: String) = clean(tags.optString(key))
        return Fields(clean(chapterTitle, 300).ifBlank { tag("book_title") }, tag("book_title"),
            tag("authors"), tag("narrator"), tag("series"), tag("series_index"), tag("date"),
            tag("description"), tag("source"), track, count)
    }

    /** Return false only for unsupported layouts; I/O and cancellation propagate. */
    fun write(source: File, target: File, fields: Fields, onUnsupported: (String) -> Unit = {}, check: () -> Unit): Boolean {
        require(source.canonicalFile != target.canonicalFile && !target.exists())
        var success = false
        try {
            check()
            RandomAccessFile(source, "r").use { input ->
                target.outputStream().use { out ->
                    when (source.extension.lowercase(java.util.Locale.ROOT)) {
                        "mp3" -> mp3(input, out, fields, check)
                        "m4a" -> mp4(input, out, fields, check)
                        else -> throw Unsupported()
                    }
                    out.fd.sync()
                }
            }
            check()
            success = true
            return true
        } catch (e: Unsupported) { onUnsupported(e.reason); return false }
        finally { if (!success) target.delete() }
    }

    private fun copy(input: RandomAccessFile, out: OutputStream, start: Long, length: Long, check: () -> Unit) {
        input.seek(start)
        var left = length
        val buffer = ByteArray(65536)
        while (left > 0) {
            check()
            val n = minOf(left, buffer.size.toLong()).toInt()
            input.readFully(buffer, 0, n)
            out.write(buffer, 0, n)
            left -= n
        }
    }

    private fun mp3(input: RandomAccessFile, out: OutputStream, f: Fields, check: () -> Unit) {
        valid(input.length() >= 4)
        var version = 3
        var offset = 0L
        val old = mutableListOf<Pair<String, ByteArray>>()
        if (input.length() >= 10) {
            val h = ByteArray(10).also { input.readFully(it) }
            if (String(h, 0, 3, latin) == "ID3") {
                version = h[3].toInt()
                valid(version in 3..4 && h[4].toInt() == 0 && h[5].toInt() == 0, "id3_header")
                val size = unsyncSize(h, 6)
                valid(size <= MAX_TAG, "metadata_limit")
                valid(10L + size < input.length(), "id3_header")
                val data = ByteArray(size).also { input.readFully(it) }
                offset = 10L + size
                var pos = 0
                while (pos < data.size) {
                    check()
                    if (data[pos].toInt() == 0) {
                        valid((pos until data.size).all { data[it].toInt() == 0 })
                        break
                    }
                    valid(data.size - pos >= 10 && old.size < 10000)
                    val id = String(data, pos, 4, latin)
                    valid(id.matches(Regex("[A-Z0-9]{4}")))
                    val n = if (version == 4) unsyncSize(data, pos + 4).toLong() else uint(data, pos + 4)
                    valid(n > 0 && n <= data.size - pos - 10)
                    // Retain unrelated original frames, including artwork, in the same version.
                    val end = pos + 10 + n.toInt()
                    old.add(id to data.copyOfRange(pos, end))
                    pos = end
                }
            }
        }
        fun text(s: String): ByteArray = if (version == 4)
            bytes(byteArrayOf(3), s.toByteArray(Charsets.UTF_8))
            else bytes(byteArrayOf(1), s.toByteArray(Charsets.UTF_16))
        fun frame(id: String, body: ByteArray) = bytes(id.toByteArray(latin),
            if (version == 4) sync(body.size) else int(body.size), byteArrayOf(0,0), body)
        val fields = linkedMapOf("TIT2" to f.title, "TALB" to f.album, "TPE1" to f.artist,
            "TPE2" to f.artist, "TCOM" to f.narrator, "TIT1" to f.series,
            "TCON" to "Audiobook", "TRCK" to (f.track.toString() + "/" + f.count.toString()))
        val year = f.date.take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }.orEmpty()
        if (version == 4) fields["TDRC"] = f.date else fields["TYER"] = year
        val replaced = fields.filterValues { it.isNotBlank() }.keys.toMutableSet()
        val frames = fields.filterValues { it.isNotBlank() }.map { (id, value) -> frame(id, text(value)) }.toMutableList()
        if (f.comment.isNotBlank()) {
            replaced.add("COMM")
            val comment = if (version == 4)
                bytes(byteArrayOf(3), "eng".toByteArray(latin), byteArrayOf(0), f.comment.toByteArray(Charsets.UTF_8))
            else bytes(byteArrayOf(1), "eng".toByteArray(latin), byteArrayOf(0xfe.toByte(),0xff.toByte(),0,0),
                f.comment.toByteArray(Charsets.UTF_16))
            frames.add(frame("COMM", comment))
        }
        // Preserve the full source date in a user text field for ID3v2.3.
        // Leave existing custom text frames alone.
        if (version == 3 && f.date.isNotBlank() && f.date != year) {
            frames.add(frame("TXXX", bytes(byteArrayOf(1), "DATE".toByteArray(Charsets.UTF_16),
                byteArrayOf(0,0), f.date.toByteArray(Charsets.UTF_16))))
        }
        val payload = bytes(*((frames + old.filter { it.first !in replaced }.map { it.second }).toTypedArray()))
        valid(payload.size in 1..MAX_TAG, "metadata_limit")
        out.write(bytes("ID3".toByteArray(latin), byteArrayOf(version.toByte(),0,0), sync(payload.size), payload))
        copy(input, out, offset, input.length() - offset, check)
    }

    private data class Atom(val kind: String, val raw: ByteArray, val header: Int = 8) {
        val body get() = raw.copyOfRange(header, raw.size)
    }
    private fun atom(kind: String, vararg body: ByteArray): ByteArray {
        val data = bytes(*body)
        valid(kind.toByteArray(latin).size == 4)
        valid(data.size <= MAX_TAG, "metadata_limit")
        return bytes(int(data.size + 8), kind.toByteArray(latin), data)
    }
    private fun atoms(data: ByteArray): List<Atom> {
        val list = mutableListOf<Atom>()
        var pos = 0
        while (pos < data.size) {
            valid(data.size - pos >= 8 && list.size < 10000)
            val size = uint(data, pos)
            val kind = String(data, pos + 4, 4, latin)
            val header = if (size == 1L) 16 else 8
            valid(data.size - pos >= header)
            val n = if (size == 1L) ByteBuffer.wrap(data, pos + 8, 8).long else size
            valid(n in header.toLong()..(data.size - pos).toLong())
            list.add(Atom(kind, data.copyOfRange(pos, pos + n.toInt()), header))
            pos += n.toInt()
        }
        return list
    }
    private fun replace(children: List<Atom>, key: String, new: ByteArray): ByteArray {
        valid(children.count { it.kind == key } <= 1)
        return bytes(*(children.map { if (it.kind == key) new else it.raw } +
            if (children.none { it.kind == key }) listOf(new) else emptyList()).toTypedArray())
    }
    private fun textAtom(key: String, value: String) =
        atom(key, atom("data", int(1), int(0), value.toByteArray(Charsets.UTF_8)))

    private fun taggedMoov(raw: ByteArray, f: Fields): ByteArray {
        val moov = atoms(raw).singleOrNull() ?: throw Unsupported()
        valid(moov.kind == "moov")
        val children = atoms(moov.body)
        valid(children.any { it.kind == "mvhd" } && children.any { it.kind == "trak" } &&
            children.none { it.kind in setOf("mvex","cmov","rmra") }, "mp4_movie")
        val udta = children.singleOrNull { it.kind == "udta" }?.let { atoms(it.body) }.orEmpty()
        val meta = udta.singleOrNull { it.kind == "meta" }?.body
        if (meta != null) valid(meta.size >= 4 && meta.take(4).all { it.toInt() == 0 })
        val metaChildren = if (meta == null) emptyList() else atoms(meta.copyOfRange(4, meta.size))
        val hdlr = metaChildren.singleOrNull { it.kind == "hdlr" }
        if (hdlr != null) valid(hdlr.body.size >= 12 && String(hdlr.body,8,4,latin) == "mdir", "mp4_meta")
        valid(metaChildren.none { it.kind == "keys" }, "mp4_meta")
        val ilst = metaChildren.singleOrNull { it.kind == "ilst" }?.let { atoms(it.body) }.orEmpty()
        val values = linkedMapOf("©nam" to f.title, "©alb" to f.album, "©ART" to f.artist,
            "aART" to f.artist, "©wrt" to f.narrator, "©grp" to f.series, "©day" to f.date,
            "©gen" to "Audiobook", "©cmt" to f.comment, "desc" to f.description)
        val new = values.filterValues { it.isNotBlank() }.mapValues { (k,v) -> textAtom(k,v) }.toMutableMap()
        new["trkn"] = atom("trkn", atom("data", int(0), int(0), short(0), short(f.track), short(f.count), short(0)))
        val updatedIlst = atom("ilst", bytes(*(ilst.filter { it.kind !in new.keys }.map { it.raw } +
            new.values).toTypedArray()))
        val handler = atom("hdlr", int(0), int(0), "mdir".toByteArray(latin), "appl".toByteArray(latin),
            int(0), int(0), byteArrayOf(0))
        val updatedMetaChildren = replace(metaChildren, "ilst", updatedIlst)
        val updatedMeta = atom("meta", int(0), if (hdlr == null) bytes(handler, updatedMetaChildren) else updatedMetaChildren)
        return atom("moov", replace(children,"udta",atom("udta",replace(udta,"meta",updatedMeta))))
    }

    private fun mp4(input: RandomAccessFile, out: OutputStream, f: Fields, check: () -> Unit) {
        data class Top(val kind: String, val start: Long, val size: Long, val toEof: Boolean)
        val top = mutableListOf<Top>()
        var pos = 0L
        while (pos < input.length()) {
            check()
            valid(input.length() - pos >= 8 && top.size < 10000)
            input.seek(pos)
            val n = input.readInt().toLong() and 0xffffffffL
            val kind = String(ByteArray(4).also { input.readFully(it) }, latin)
            val header = if (n == 1L) 16 else 8
            valid(input.length() - pos >= header)
            val size = when (n) {
                0L -> input.length() - pos
                1L -> input.readLong()
                else -> n
            }
            valid(size in header.toLong()..(input.length() - pos))
            // A final size-zero mdat is legal; give it an explicit length before
            // appending the updated movie, without moving any audio bytes.
            valid(n != 0L || (kind == "mdat" && size <= 0xffffffffL), "mp4_top")
            // Do not relocate fragmented, indexed, or unknown top-level layouts.
            valid(kind !in setOf("moof","sidx","mfra","styp"), "mp4_fragmented")
            valid(kind in setOf("ftyp","free","skip","wide","mdat","moov"), "mp4_top")
            top.add(Top(kind,pos,size,n == 0L))
            pos += size
        }
        val moov = top.singleOrNull { it.kind == "moov" } ?: throw Unsupported()
        valid(top.any { it.kind == "mdat" } && top.any { it.kind == "ftyp" }, "mp4_movie")
        valid(moov.size <= MAX_TAG, "metadata_limit")
        input.seek(moov.start)
        val updated = taggedMoov(ByteArray(moov.size.toInt()).also { input.readFully(it) }, f)
        // If moov precedes media, replace its old bytes with an equal-sized free
        // atom and append the new moov. All absolute sample offsets remain valid.
        for (entry in top) {
            if (entry.toEof) {
                out.write(bytes(int(entry.size.toInt()), "mdat".toByteArray(latin)))
                copy(input,out,entry.start + 8,entry.size - 8,check)
            } else if (entry != moov) copy(input,out,entry.start,entry.size,check)
            else if (entry != top.last()) {
                out.write(bytes(int(entry.size.toInt()), "free".toByteArray(latin)))
                val zeros = ByteArray(65536)
                var left = entry.size - 8
                while (left > 0) {
                    check()
                    val n = minOf(left,zeros.size.toLong()).toInt()
                    out.write(zeros,0,n)
                    left -= n
                }
            }
        }
        out.write(updated)
    }
}
