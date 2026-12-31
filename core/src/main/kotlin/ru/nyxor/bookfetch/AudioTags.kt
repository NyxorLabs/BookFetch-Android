package ru.nyxor.bookfetch

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import org.json.JSONObject

/** Metadata-only writer. Original encoded samples and cached files are never modified.
 * Unsupported container variants are left intact by the caller. */
object AudioTags {
    private const val MAX_TAG = 4 * 1024 * 1024
    const val MAX_ARTWORK = 1024 * 1024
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
    const val MAX_EMBEDDED_CHAPTERS = 255
    data class ChapterMarker(val startUs: Long, val title: String)

    /** Starts are measured at the actual AAC packet boundaries of the merge. */
    fun chapterMarkers(startsUs: List<Long>, titles: List<String>, durationUs: Long): List<ChapterMarker>? {
        require(startsUs.isNotEmpty() && startsUs.size == titles.size)
        require(startsUs.first() == 0L && startsUs.last() < durationUs &&
            startsUs.zipWithNext().all { (a,b) -> a < b })
        // The Nero chapter-list format has a one-byte count. Never silently
        // truncate a longer book's table; the caller retains audio and warns.
        if (startsUs.size > MAX_EMBEDDED_CHAPTERS) return null
        return startsUs.mapIndexed { i,start ->
            ChapterMarker(start,clean(titles[i],300).ifBlank { "Chapter ${i+1}" })
        }
    }

    data class Fields(val title: String, val album: String, val artist: String, val narrator: String,
        val series: String, val seriesIndex: String, val date: String, val description: String,
        val source: String, val track: Int, val count: Int, val artwork: ByteArray? = null,
        val audiobookContainer: Boolean = false, val chapters: List<ChapterMarker> = emptyList()) {
        val comment: String get() = listOf(
            narrator.takeIf { it.isNotBlank() }?.let { "Narrator: $it" },
            series.takeIf { it.isNotBlank() }?.let { "Series: $it" },
            seriesIndex.takeIf { it.isNotBlank() }?.let { "Series index: $it" },
            description.takeIf { it.isNotBlank() }, source.takeIf { it.isNotBlank() }
        ).filterNotNull().joinToString("; ")
    }

    fun fields(tags: JSONObject, chapterTitle: String, track: Int, count: Int): Fields {
        require(track in 1..count && count in 1..AudioLimits.MAX_CHAPTERS)
        fun tag(key: String) = clean(tags.optString(key))
        return Fields(clean(chapterTitle, 300).ifBlank { tag("book_title") }, tag("book_title"),
            tag("authors"), tag("narrator"), tag("series"), tag("series_index"), tag("date"),
            tag("description"), tag("source"), track, count)
    }

    fun supportsArtwork(jpeg: ByteArray): Boolean = jpeg.size in 4..MAX_ARTWORK &&
        jpeg[0] == 0xff.toByte() && jpeg[1] == 0xd8.toByte() &&
        jpeg[jpeg.lastIndex-1] == 0xff.toByte() && jpeg.last() == 0xd9.toByte()

    /** Return false only for unsupported layouts; I/O and cancellation propagate. */
    fun write(source: File, target: File, fields: Fields, onUnsupported: (String) -> Unit = {}, check: () -> Unit): Boolean {
        require(source.canonicalFile != target.canonicalFile && !target.exists())
        var success = false
        try {
            check()
            fields.artwork?.let { valid(supportsArtwork(it), "cover_skipped") }
            valid(fields.chapters.isEmpty() || (fields.audiobookContainer &&
                source.extension.equals("m4a",ignoreCase=true)), "structure")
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
        // Source JPEG becomes a single front-cover APIC. Without source artwork
        // retain all existing picture frames unchanged.
        f.artwork?.let { jpeg ->
            replaced.add("APIC")
            frames.add(frame("APIC", bytes(byteArrayOf(0), "image/jpeg".toByteArray(latin),
                byteArrayOf(0,3,0), jpeg)))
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

    private fun taggedMoov(raw: ByteArray, f: Fields, fragmented: Boolean = false): ByteArray {
        val moov = atoms(raw).singleOrNull() ?: throw Unsupported()
        valid(moov.kind == "moov")
        val children = atoms(moov.body)
        valid(children.any { it.kind == "mvhd" } && children.any { it.kind == "trak" } &&
            children.none { it.kind in setOf("cmov","rmra") || (!fragmented && it.kind == "mvex") }, "mp4_movie")
        valid(children.count { it.kind == "udta" } <= 1)
        val udta = children.singleOrNull { it.kind == "udta" }?.let { atoms(it.body) }.orEmpty()
        return atom("moov", replace(children,"udta",taggedUdta(udta,f)))
    }

    /** Nero chpl version 1: 100-ns starts, one-byte count and UTF-8 length.
     * Limit text on Unicode boundaries rather than splitting a UTF-8 sequence. */
    private fun chapterList(markers: List<ChapterMarker>): ByteArray {
        valid(markers.size in 1..MAX_EMBEDDED_CHAPTERS &&
            markers.first().startUs == 0L &&
            markers.all { it.startUs in 0..Long.MAX_VALUE/10 } &&
            markers.zipWithNext().all { (a,b) -> a.startUs < b.startUs })
        val data = ByteArrayOutputStream()
        DataOutputStream(data).use { out ->
            out.writeInt(0x01000000)
            out.writeInt(0)
            out.writeByte(markers.size)
            for ((i,marker) in markers.withIndex()) {
                val title = clean(marker.title,300).ifBlank { "Chapter ${i+1}" }
                val encoded = ByteArrayOutputStream()
                var pos = 0
                while (pos < title.length) {
                    val point = Character.codePointAt(title,pos)
                    val utf8 = String(Character.toChars(point)).toByteArray(Charsets.UTF_8)
                    if (encoded.size()+utf8.size > 255) break
                    encoded.write(utf8)
                    pos += Character.charCount(point)
                }
                out.writeLong(marker.startUs*10)
                out.writeByte(encoded.size())
                encoded.writeTo(out)
            }
        }
        return atom("chpl",data.toByteArray())
    }

    /** Only user metadata is materialized. Keep technical track tables separate. */
    private fun taggedUdta(udta: List<Atom>, f: Fields): ByteArray {
        valid(udta.count { it.kind == "meta" } <= 1)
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
        // iTunes media kind 2 denotes an audiobook. Keep the existing AAC/MP4
        // container, not a new codec or an unverified brand rewrite.
        if (f.audiobookContainer) new["stik"] = atom("stik",atom("data",int(21),int(0),byteArrayOf(2)))
        f.artwork?.let { jpeg -> new["covr"] = atom("covr", atom("data", int(13), int(0), jpeg)) }
        val updatedIlst = atom("ilst", bytes(*(ilst.filter { it.kind !in new.keys }.map { it.raw } +
            new.values).toTypedArray()))
        val handler = atom("hdlr", int(0), int(0), "mdir".toByteArray(latin), "appl".toByteArray(latin),
            int(0), int(0), byteArrayOf(0))
        val updatedMetaChildren = replace(metaChildren, "ilst", updatedIlst)
        val updatedMeta = atom("meta", int(0), if (hdlr == null) bytes(handler, updatedMetaChildren) else updatedMetaChildren)
        val updated = if (f.chapters.isEmpty()) replace(udta,"meta",updatedMeta)
            else replace(atoms(replace(udta,"meta",updatedMeta)),"chpl",chapterList(f.chapters))
        return atom("udta",updated)
    }

    private data class Top(val kind: String, val start: Long, val size: Long, val toEof: Boolean, val header: Int)

    private fun readBox(input: RandomAccessFile, top: Top): ByteArray {
        valid(top.size <= MAX_TAG, "metadata_limit")
        input.seek(top.start)
        return ByteArray(top.size.toInt()).also { input.readFully(it) }
    }

    /** Fill missing initialization durations only for a continuous, zero-based
     * audio timeline without an edit list. Never alter sample timing or offsets. */
    private fun fillFragmentDurations(raw: ByteArray, ticks: Long, scale: Long): ByteArray {
        if (ticks <= 0 || scale <= 0) return raw
        val movie = atoms(atoms(raw).single().body)
        val track = movie.singleOrNull { it.kind == "trak" } ?: return raw
        val tc = atoms(track.body)
        if (tc.any { it.kind == "edts" }) return raw
        val media = tc.singleOrNull { it.kind == "mdia" } ?: return raw
        val mc = atoms(media.body)
        val mvhd = movie.singleOrNull { it.kind == "mvhd" } ?: return raw
        val tkhd = tc.singleOrNull { it.kind == "tkhd" } ?: return raw
        val mdhd = mc.singleOrNull { it.kind == "mdhd" } ?: return raw
        fun version(a: Atom): Int = a.body.firstOrNull()?.toInt() ?: -1
        fun timescale(a: Atom): Long {
            val pos = when (version(a)) { 0 -> 12; 1 -> 20; else -> return 0L }
            val b = a.body
            return if (b.size >= pos+4) uint(b,pos) else 0L
        }
        fun convert(target: Long): Long {
            if (target <= 0 || ticks > (Long.MAX_VALUE-scale/2)/target) return 0
            return (ticks*target+scale/2)/scale
        }
        val movieTicks = convert(timescale(mvhd))
        val mediaTicks = convert(timescale(mdhd))
        if (movieTicks <= 0 || mediaTicks <= 0) return raw
        fun fill(a: Atom, value: Long, v0: Int, v1: Int): ByteArray {
            val b = a.body
            when (version(a)) {
                0 -> if (b.size >= v0+4 && value <= 0xffffffffL && uint(b,v0) == 0L)
                    ByteBuffer.wrap(b).putInt(v0,value.toInt())
                1 -> if (b.size >= v1+8 && ByteBuffer.wrap(b).getLong(v1) == 0L)
                    ByteBuffer.wrap(b).putLong(v1,value)
            }
            return atom(a.kind,b)
        }
        val updatedMedia = atom("mdia",replace(mc,"mdhd",fill(mdhd,mediaTicks,16,24)))
        val updatedTrack = atom("trak",replace(atoms(replace(tc,"tkhd",fill(tkhd,movieTicks,20,28))),
            "mdia",updatedMedia))
        return atom("moov",replace(atoms(replace(movie,"mvhd",fill(mvhd,movieTicks,16,24))),
            "trak",updatedTrack))
    }

    /** Accept the indexed, single-track DASH layout with relative sample
     * addressing. Moving the entire suffix by the same amount leaves its
     * indexes and every fragment's offsets unchanged. Reject absolute offsets,
     * encrypted/auxiliary structures, external indexes and unknown layouts. */
    private fun fragmentedMp4(input: RandomAccessFile, out: OutputStream, f: Fields,
        top: List<Top>, moov: Top, check: () -> Unit) {
        fun accept(ok: Boolean) = valid(ok, "mp4_fragmented")
        fun one(list: List<Atom>, name: String): Atom =
            list.singleOrNull { it.kind == name } ?: throw Unsupported("mp4_fragmented")
        val prefix = top.takeWhile { it != moov }
        val tail = top.drop(prefix.size + 1)
        accept(prefix.count { it.kind == "ftyp" } == 1 &&
            prefix.all { it.kind in setOf("ftyp","free","skip","wide") } &&
            tail.isNotEmpty() && tail.size % 3 == 0 && tail.none { it.toEof })
        val raw = readBox(input, moov)
        val movie = atoms(one(atoms(raw),"moov").body)
        accept(movie.all { it.kind in setOf("mvhd","mvex","trak","udta","free") })
        val track = atoms(one(movie,"trak").body)
        accept(track.all { it.kind in setOf("tkhd","edts","mdia","udta","free") })
        val media = atoms(one(track,"mdia").body)
        accept(media.all { it.kind in setOf("mdhd","hdlr","minf","free") })
        val handler = one(media,"hdlr").body
        accept(handler.size >= 12 && String(handler,8,4,latin) == "soun")
        val minf = atoms(one(media,"minf").body)
        accept(minf.all { it.kind in setOf("smhd","dinf","stbl","free") })
        val table = atoms(one(minf,"stbl").body)
        accept(table.all { it.kind in setOf("stsd","stts","stsc","stsz","stco","co64","ctts","stss","sgpd","sbgp","free") })
        val offsets = table.filter { it.kind in setOf("stco","co64") }
        accept(offsets.size == 1 && offsets[0].body.size == 8 && uint(offsets[0].body,4) == 0L)
        val sizes = one(table,"stsz").body
        accept(sizes.size >= 12 && uint(sizes,8) == 0L)
        val mvex = atoms(one(movie,"mvex").body)
        accept(mvex.all { it.kind in setOf("mehd","trex") })
        val trex = one(mvex,"trex").body
        accept(trex.size >= 8)
        val trackId = uint(trex,4)
        var timelineScale = 0L
        var timelineTicks = 0L
        var continuous = true
        for (i in tail.indices step 3) {
            check()
            val (index, fragment, data) = tail.subList(i,i+3)
            accept(index.kind == "sidx" && fragment.kind == "moof" && data.kind == "mdat")
            val ix = one(atoms(readBox(input,index)),"sidx").body
            accept(ix.size >= 24 && uint(ix,4) == trackId)
            val version = ix[0].toInt()
            accept(version in 0..1)
            val at = if (version == 0) 20 else 28
            accept(ix.size == at+16 && (if (version == 0) uint(ix,16) == 0L
                else uint(ix,20) == 0L && uint(ix,24) == 0L))
            accept((ix[at+2].toInt() and 255) == 0 && (ix[at+3].toInt() and 255) == 1)
            accept(uint(ix,at+4) == fragment.size + data.size)
            val scale = uint(ix,8)
            val start = if (version == 0) uint(ix,12) else ByteBuffer.wrap(ix).getLong(12)
            val duration = uint(ix,at+8)
            if (i == 0) timelineScale = scale
            if (scale <= 0 || scale != timelineScale || start != timelineTicks || duration <= 0 ||
                timelineTicks > Long.MAX_VALUE-duration) continuous = false
            if (continuous) timelineTicks += duration
            val fc = atoms(one(atoms(readBox(input,fragment)),"moof").body)
            accept(fc.all { it.kind in setOf("mfhd","traf") })
            one(fc,"mfhd")
            val tc = atoms(one(fc,"traf").body)
            accept(tc.all { it.kind in setOf("tfhd","tfdt","sbgp","sgpd","trun") })
            val tfhd = one(tc,"tfhd").body
            accept(tfhd.size >= 8 && uint(tfhd,4) == trackId)
            // default-base-is-moof set, base-data-offset-present clear.
            accept((uint(tfhd,0) and 0x020001L) == 0x020000L)
            val trun = one(tc,"trun").body
            accept(trun.size >= 12 && (uint(trun,0) and 1L) == 1L &&
                uint(trun,8) == fragment.size + data.header)
        }
        val initialized = if (continuous) fillFragmentDurations(raw,timelineTicks,timelineScale) else raw
        val updated = taggedMoov(initialized,f,fragmented = true)
        copy(input,out,0L,moov.start,check)
        out.write(updated)
        val suffix = moov.start + moov.size
        copy(input,out,suffix,input.length()-suffix,check)
    }

    private data class MoviePlan(val children: List<Top>, val udta: ByteArray,
        val normalizedMeta: Map<Long,ByteArray>, val payload: Long)

    /** Android MediaMuxer can write a QuickTime-style moov/meta without the
     * ISO FullBox version/flags. Strict readers then misparse its hdlr size
     * and fail to reach the later udta/meta/ilst book tags. Even a normalized
     * competing movie-level meta can confuse some players. Remove only the
     * exact Android muxer service-only pair; preserve other keyed metadata. */
    private fun normalizeMovieMeta(input: RandomAccessFile, child: Top): ByteArray? {
        if (child.size > MAX_TAG) return null
        val body = atoms(readBox(input,child)).single().body
        if (body.size < 8) return null
        val full = uint(body,0) == 0L
        val contents = if (full) body.copyOfRange(4,body.size) else body
        if (contents.size < 8 || String(contents,4,4,latin) != "hdlr") return null
        val parts = try { atoms(contents) } catch (_: Unsupported) { return null }
        if (parts.map { it.kind } != listOf("hdlr","keys","ilst")) return null
        val handler = parts.first().body
        if (handler.size < 12 || String(handler,8,4,latin) != "mdta") return null
        if (parts[1].body.size < 8) return null
        if (isAndroidServicePair(parts[1].body,parts[2].body)) return byteArrayOf()
        return if (full) null else atom("meta",int(0),contents)
    }

    private fun isAndroidServicePair(keys: ByteArray, items: ByteArray): Boolean {
        if (keys.size < 8 || uint(keys,0) != 0L || uint(keys,4) != 2L) return false
        val names = mutableListOf<String>()
        var pos = 8
        repeat(2) {
            if (keys.size-pos < 8) return false
            val n = uint(keys,pos)
            if (n < 8 || n > (keys.size-pos).toLong() ||
                String(keys,pos+4,4,latin) != "mdta") return false
            names.add(String(keys,pos+8,n.toInt()-8,latin))
            pos += n.toInt()
        }
        if (pos != keys.size || names.toSet() != setOf("com.android.version","com.video.file.type")) return false
        val values = try { atoms(items) } catch (_: Unsupported) { return false }
        if (values.size != 2) return false
        val seen = mutableSetOf<Long>()
        for (item in values) {
            val index = uint(item.raw,4)
            if (index !in 1L..2L || !seen.add(index)) return false
            val data = try { atoms(item.body).singleOrNull() } catch (_: Unsupported) { return false }
            if (data?.kind != "data") return false
            val value = data.body
            if (value.size < 8 || uint(value,4) != 0L) return false
            when (names[index.toInt()-1]) {
                "com.android.version" -> if (uint(value,0) != 1L ||
                    value.size !in 9..72 ||
                    String(value,8,value.size-8,latin).any { it.code !in 32..126 }) return false
                "com.video.file.type" -> if (uint(value,0) != 67L || value.size != 12) return false
                else -> return false
            }
        }
        return true
    }

    /** Only the unfragmented, single-track Nero v1 timeline written by chapterList.
     * Read headers in place, including for large covers and sample tables. */
    fun neroChapters(source: File, check: () -> Unit): List<ChapterMarker> = try {
        RandomAccessFile(source, "r").use { input ->
            fun Top.children() = childHeaders(input, this, check)
            fun List<Top>.one(kind: String) = singleOrNull { it.kind == kind } ?: throw Unsupported()
            val top = topHeaders(input, check, readingChapters = true)
            val type = top.one("ftyp")
            valid(type.size - type.header >= 8 && top.any { it.kind == "mdat" && it.size > it.header })
            valid(top.none { it.kind == "moof" || it.kind == "sidx" })
            val movie = top.one("moov").children()
            valid(movie.none { it.kind == "mvex" })
            valid(movie.one("trak").children().none { it.kind == "edts" })
            val box = movie.one("udta").children().one("chpl")
            valid(box.size - box.header in 9L..(9L + MAX_EMBEDDED_CHAPTERS * 264))
            val data = ByteBuffer.wrap(readBox(input, box)).apply { position(box.header) }
            valid(data.int == 0x01000000 && data.int == 0)
            val count = data.get().toInt() and 255
            valid(count > 0)
            var previous = -1L
            val markers = List(count) { index ->
                valid(data.remaining() >= 9)
                val ticks = data.long
                valid(ticks >= 0 && (index != 0 || ticks == 0L) && ticks / 10 > previous)
                previous = ticks / 10
                val size = data.get().toInt() and 255
                valid(size in 1..data.remaining())
                val name = ByteArray(size).also { data.get(it) }.toString(Charsets.UTF_8)
                valid(name.isNotBlank() && name.none { it.isISOControl() || it == '\uFFFD' })
                ChapterMarker(previous, name)
            }
            valid(!data.hasRemaining())
            markers
        }
    } catch (_: Unsupported) {
        throw EpubFailure("audio_chapters_missing_or_invalid")
    }

    private fun childHeaders(input: RandomAccessFile, moov: Top, check: () -> Unit): List<Top> {
        val children = mutableListOf<Top>()
        val end = moov.start + moov.size
        var pos = moov.start + moov.header
        while (pos < end) {
            check()
            valid(end-pos >= 8 && children.size < 10000,"mp4_movie")
            input.seek(pos)
            val n = input.readInt().toLong() and 0xffffffffL
            val kind = String(ByteArray(4).also { input.readFully(it) },latin)
            val header = if (n == 1L) 16 else 8
            valid(end-pos >= header && n != 0L,"mp4_movie")
            val size = if (n == 1L) input.readLong() else n
            valid(size in header.toLong()..(end-pos),"mp4_movie")
            children.add(Top(kind,pos,size,false,header))
            pos += size
        }
        return children
    }

    /** Parse only child headers of an ordinary movie. A long audiobook can
     * have millions of sample sizes inside trak; never allocate those tables. */
    private fun ordinaryMovie(input: RandomAccessFile, moov: Top, f: Fields, check: () -> Unit): MoviePlan {
        val children = childHeaders(input, moov, check)
        valid(children.any { it.kind == "mvhd" } && children.any { it.kind == "trak" } &&
            children.none { it.kind in setOf("mvex","cmov","rmra") } &&
            children.count { it.kind == "udta" } <= 1,"mp4_movie")
        val existing = children.singleOrNull { it.kind == "udta" }
        val metadata = existing?.let { atoms(atoms(readBox(input,it)).single().body) }.orEmpty()
        val udta = taggedUdta(metadata,f)
        val normalized = children.filter { it.kind == "meta" }.mapNotNull { child ->
            normalizeMovieMeta(input,child)?.let { child.start to it }
        }.toMap()
        val payload = children.filter { it.kind != "udta" }.sumOf {
            normalized[it.start]?.size?.toLong() ?: it.size
        } + udta.size
        return MoviePlan(children,udta,normalized,payload)
    }

    private fun writeBoxHeader(out: OutputStream, kind: String, payload: Long) {
        valid(payload >= 0 && payload <= Long.MAX_VALUE-16)
        if (payload <= 0xffffffffL-8L)
            out.write(bytes(int((payload+8).toInt()),kind.toByteArray(latin)))
        else out.write(bytes(int(1),kind.toByteArray(latin),ByteBuffer.allocate(8).putLong(payload+16).array()))
    }

    private fun writeMovie(input: RandomAccessFile, out: OutputStream, plan: MoviePlan, check: () -> Unit) {
        writeBoxHeader(out,"moov",plan.payload)
        for (child in plan.children) {
            check()
            if (child.kind == "udta") out.write(plan.udta)
            else if (child.start in plan.normalizedMeta) out.write(requireNotNull(plan.normalizedMeta[child.start]))
            else copy(input,out,child.start,child.size,check)
        }
        if (plan.children.none { it.kind == "udta" }) out.write(plan.udta)
    }

    private fun topHeaders(input: RandomAccessFile, check: () -> Unit, readingChapters: Boolean = false): List<Top> {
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
            valid(kind !in setOf("mfra","styp"), "mp4_fragmented")
            // The AAC writer appends a UUID box containing XMP. Skip its payload only on read.
            valid(kind in setOf("ftyp","free","skip","wide","mdat","moov","moof","sidx") ||
                (readingChapters && kind == "uuid" && size >= header + 16), "mp4_top")
            top.add(Top(kind,pos,size,n == 0L,header))
            pos += size
        }
        return top
    }

    private fun mp4(input: RandomAccessFile, out: OutputStream, f: Fields, check: () -> Unit) {
        val top = topHeaders(input, check)
        val moov = top.singleOrNull { it.kind == "moov" } ?: throw Unsupported(if (top.any { it.kind in setOf("moof","sidx") }) "mp4_fragmented" else "mp4_movie")
        valid(top.any { it.kind == "mdat" } && top.any { it.kind == "ftyp" }, "mp4_movie")
        if (top.any { it.kind in setOf("moof","sidx") }) {
            fragmentedMp4(input,out,f,top,moov,check)
            return
        }
        val plan = ordinaryMovie(input,moov,f,check)
        // If moov precedes media, replace its old bytes with an equal-sized free
        // atom and append the new moov. All absolute sample offsets remain valid.
        for (entry in top) {
            if (entry.toEof) {
                out.write(bytes(int(entry.size.toInt()), "mdat".toByteArray(latin)))
                copy(input,out,entry.start + 8,entry.size - 8,check)
            } else if (entry.kind == "mdat" && entry.header == 16 &&
                entry.size - 8 <= 0xffffffffL) {
                // AIMP may fail to scan metadata after an extended-size mdat.
                // Keep the 16-byte header extent: 8-byte free + 8-byte mdat.
                // The payload starts at exactly the same absolute offset.
                out.write(bytes(int(8),"free".toByteArray(latin),
                    int((entry.size-8).toInt()),"mdat".toByteArray(latin)))
                copy(input,out,entry.start+16,entry.size-16,check)
            } else if (entry != moov) copy(input,out,entry.start,entry.size,check)
            else if (entry != top.last()) {
                // Retain the exact old extent even for extended-size movies.
                val header = if (entry.size > 0xffffffffL) 16 else 8
                if (header == 16)
                    out.write(bytes(int(1),"free".toByteArray(latin),ByteBuffer.allocate(8).putLong(entry.size).array()))
                else out.write(bytes(int(entry.size.toInt()), "free".toByteArray(latin)))
                val zeros = ByteArray(65536)
                var left = entry.size - header
                while (left > 0) {
                    check()
                    val n = minOf(left,zeros.size.toLong()).toInt()
                    out.write(zeros,0,n)
                    left -= n
                }
            }
        }
        writeMovie(input,out,plan,check)
    }
}
