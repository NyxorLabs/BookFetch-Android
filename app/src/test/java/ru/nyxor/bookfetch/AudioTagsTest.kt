package ru.nyxor.bookfetch

import java.io.File
import java.nio.ByteBuffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioTagsTest {
    @get:Rule val temp = TemporaryFolder()
    private val fields = AudioTags.fields(JSONObject().put("book_title","Дозоры").put("authors","Автор")
        .put("narrator","Чтец").put("series","Серия").put("series_index","2").put("date","2024-01-02")
        .put("description","Описание").put("source","https://books.yandex.ru/audiobooks/test"),"Глава",2,3)
    private fun atom(name: String, body: ByteArray) =
        ByteBuffer.allocate(8+body.size).putInt(8+body.size).put(name.toByteArray(Charsets.ISO_8859_1)).put(body).array()

    @Test fun chapterMarkersRejectInvalidTimelineAndNeverSilentlyTruncateCount() {
        assertEquals(listOf(AudioTags.ChapterMarker(0,"Начало"),AudioTags.ChapterMarker(1000000,"Chapter 2")),
            AudioTags.chapterMarkers(listOf(0L,1000000L),listOf("Начало"," "),2000000L))
        assertEquals(255,AudioTags.chapterMarkers((0L..254L).toList(),List(255) { "Chapter" },255L)!!.size)
        assertNull(AudioTags.chapterMarkers((0L..255L).toList(),List(256) { "Chapter" },256L))
        for (starts in listOf(listOf(1L,2L),listOf(0L,0L),listOf(0L,3L))) {
            assertThrows(IllegalArgumentException::class.java) {
                AudioTags.chapterMarkers(starts,listOf("A","B"),3L)
            }
        }
        val warning = AudioTagDiagnostics.encode(1,mapOf("merged_chapters_limit" to (1 to 1)))
        assertEquals("merged_chapters_limit",AudioTagDiagnostics.decode(warning)!!.reasons.single().code)
    }

    @Test fun readNeroChaptersWithoutScanningMediaForMagicStrings() {
        val root = temp.newFolder()
        val source = File(root, "01.m4a")
        command("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:duration=1",
            "-c:a", "aac", "-use_editlist", "0", source.absolutePath)
        val output = File(root, "01.m4b")
        val markers = listOf(AudioTags.ChapterMarker(0, "Пуск"), AudioTags.ChapterMarker(510123, "End 🎧"))
        assertTrue(AudioTags.write(source, output, fields.copy(audiobookContainer = true, chapters = markers)) {})
        assertEquals(markers, AudioTags.neroChapters(output) {})
        for (invalid in listOf(source, File(root, "truncated.m4b").apply {
            writeBytes(output.readBytes().dropLast(1).toByteArray())
        })) {
            try {
                AudioTags.neroChapters(invalid) {}
                fail("Expected chapter metadata error")
            } catch (e: EpubFailure) { assertEquals("audio_chapters_missing_or_invalid", e.code) }
        }
    }

    @Test fun neroTableRequiresOneUnambiguousMovieAndMediaData() {
        val source = File("src/androidTest/assets/nero-chapters.m4a").readBytes()
        val text = source.toString(Charsets.ISO_8859_1)
        val file = temp.newFile("verified.bin")
        file.writeBytes(source)
        val markers = AudioTags.neroChapters(file) {}
        assertEquals(listOf(0L, 777006L, 1696009L), markers.map { it.startUs })
        assertEquals(listOf("Увертюра", "Second chapter", "Финал"), markers.map { it.title })
        val chpl = text.lastIndexOf("chpl") - 4
        val duplicate = source + source.copyOfRange(chpl, source.size)
        val data = ByteBuffer.wrap(duplicate)
        for (box in listOf("moov", "udta")) {
            val pos = text.lastIndexOf(box) - 4
            data.putInt(pos, data.getInt(pos) + source.size - chpl)
        }
        fun without(box: String) = source.clone().apply {
            ByteBuffer.wrap(this).putInt(text.lastIndexOf(box), 0x66726565) // free
        }
        for (bytes in listOf(duplicate, without("ftyp"), without("mdat"), without("trak"), without("chpl"))) {
            file.writeBytes(bytes)
            assertEquals("audio_chapters_missing_or_invalid", assertThrows(EpubFailure::class.java) {
                AudioTags.neroChapters(file) {}
            }.code)
        }
    }

    @Test fun realM4bChapterTableMatchesTimelineAndPreservesAudio() {
        // Mandatory host fixture: no credentials or provider media.
        val source = File(temp.newFolder(),"01.m4a")
        command("ffmpeg","-v","error","-f","lavfi","-i","sine=frequency=440:duration=3",
            "-c:a","aac",source.absolutePath)
        val original = source.readBytes()
        val target = File(temp.newFolder(),"01.m4b")
        val titles = listOf("Начало","Вторая глава","🎧".repeat(90))
        val markers = requireNotNull(AudioTags.chapterMarkers(listOf(0L,1000000L,2000000L),titles,3000000L))
        assertTrue(AudioTags.write(source,target,fields.copy(audiobookContainer=true,chapters=markers,
            artwork=jpeg())) {})
        assertArrayEquals(original,source.readBytes())
        val result = JSONObject(command("ffprobe","-v","error","-show_chapters","-of","json",target.absolutePath))
            .getJSONArray("chapters")
        assertEquals(3,result.length())
        for(i in 0..2) assertEquals(i.toDouble(),result.getJSONObject(i).getDouble("start_time"),0.000001)
        assertEquals(titles[0],result.getJSONObject(0).getJSONObject("tags").getString("title"))
        assertEquals(titles[1],result.getJSONObject(1).getJSONObject("tags").getString("title"))
        assertEquals("🎧".repeat(63),result.getJSONObject(2).getJSONObject("tags").getString("title"))
        fun hash(file: File) = command("ffmpeg","-v","error","-i",file.absolutePath,"-map","0:a:0",
            "-f","hash","-hash","sha256","-")
        assertEquals(hash(source),hash(target))
        // Retagging the generated MP4 must not duplicate or discard chapters.
        val retagSource = File(temp.newFolder(),"01.m4a").apply { writeBytes(target.readBytes()) }
        val again = File(temp.newFolder(),"01.m4b")
        assertTrue(AudioTags.write(retagSource,again,fields.copy(audiobookContainer=true,chapters=markers)) {})
        assertEquals(result.toString(),JSONObject(command("ffprobe","-v","error","-show_chapters","-of","json",
            again.absolutePath)).getJSONArray("chapters").toString())
        assertEquals(hash(source),hash(again))
    }

    @Test fun mp3WritesUnicodeAndPreservesAudioAndExistingArtwork() {
        val audio = byteArrayOf(0xff.toByte(),0xfb.toByte(),1,2,3,4)
        val art = byteArrayOf(0,1,2,3)
        val frame = "APIC".toByteArray() + ByteBuffer.allocate(4).putInt(art.size).array() + byteArrayOf(0,0) + art
        val original = "ID3".toByteArray() + byteArrayOf(3,0,0,0,0,0,frame.size.toByte()) + frame + audio
        val source = temp.newFile("01.mp3").apply { writeBytes(original) }
        val target = File(temp.newFolder(),"01.mp3")
        assertTrue(AudioTags.write(source,target,fields) {})
        val result = target.readBytes()
        assertArrayEquals(original,source.readBytes())
        assertArrayEquals(audio,result.takeLast(audio.size).toByteArray())
        val text = String(result,Charsets.ISO_8859_1)
        for (key in listOf("TIT2","TALB","TPE1","TPE2","TCOM","TIT1","TRCK","COMM","APIC"))
            assertTrue(key,text.contains(key))
        assertTrue(String(result,Charsets.UTF_16).contains("Глава") ||
            result.toList().windowed("Глава".toByteArray(Charsets.UTF_16BE).size).any { it == "Глава".toByteArray(Charsets.UTF_16BE).toList() })
    }

    @Test fun m4aKeepsMediaAtOriginalOffsetsAndWritesItunesMetadata() {
        val media = atom("mdat",byteArrayOf(1,2,3,4,5))
        val ftyp = atom("ftyp","M4A ".toByteArray())
        val moov = atom("moov",atom("mvhd",byteArrayOf(0)) + atom("trak",atom("stco",byteArrayOf(0,0,0,0))))
        val source = temp.newFile("01.m4a").apply { writeBytes(ftyp+moov+media) }
        val target = File(temp.newFolder(),"01.m4a")
        assertTrue(AudioTags.write(source,target,fields) {})
        val result = target.readBytes()
        assertArrayEquals(ftyp+moov+media,source.readBytes())
        assertArrayEquals(media,result.copyOfRange(ftyp.size+moov.size,ftyp.size+moov.size+media.size))
        assertEquals("free",String(result,ftyp.size+4,4))
        val text = String(result,Charsets.ISO_8859_1)
        for (key in listOf("moov","udta","meta","ilst","©nam","©alb","©ART","aART","©wrt","©grp","trkn"))
            assertTrue(key,text.contains(key))
        assertTrue(String(result,Charsets.UTF_8).contains("Глава"))
    }

    @Test fun largeOrdinaryMovieStreamsTrackTablesAndReplacesOnlyMetadata() {
        val ftyp = atom("ftyp","M4A ".toByteArray())
        val media = atom("mdat",byteArrayOf(1,2,3,4,5))
        // More than one million sample-size entries; the technical track
        // alone exceeds the old 4 MiB limit. No copyrighted audio fixture.
        val sampleCount = 1_100_000
        val sizes = ByteBuffer.allocate(12+4*sampleCount).apply {
            putInt(0); putInt(0); putInt(sampleCount)
            repeat(sampleCount) { putInt(100+it%7) }
        }.array()
        val track = atom("trak",atom("mdia",atom("minf",atom("stbl",atom("stsz",sizes)))))
        val header = atom("mvhd",byteArrayOf(0))
        val unknown = atom("free",byteArrayOf(7,8,9))
        val moov = atom("moov",header+track+atom("udta",unknown))
        assertTrue(moov.size > 4*1024*1024)
        val artwork = byteArrayOf(0xff.toByte(),0xd8.toByte(),1,2,0xff.toByte(),0xd9.toByte())
        for (front in listOf(false,true)) {
            val original = if (front) ftyp+moov+media else ftyp+media+moov
            val source = File(temp.newFolder(),"01.m4a").apply { writeBytes(original) }
            val target = File(temp.newFolder(),"01.m4a")
            assertTrue(AudioTags.write(source,target,fields.copy(artwork=artwork)) {})
            val result = target.readBytes()
            assertArrayEquals(original,source.readBytes())
            val mediaOffset = if (front) ftyp.size+moov.size else ftyp.size
            assertArrayEquals(media,result.copyOfRange(mediaOffset,mediaOffset+media.size))
            val movieOffset = if (front) original.size else ftyp.size+media.size
            val movieSize = ByteBuffer.wrap(result,movieOffset,4).int
            assertEquals(result.size-movieOffset,movieSize)
            assertEquals("moov",String(result,movieOffset+4,4,Charsets.ISO_8859_1))
            val trackOffset = movieOffset+8+header.size
            assertArrayEquals(track,result.copyOfRange(trackOffset,trackOffset+track.size))
            val metadataOffset = trackOffset+track.size
            assertEquals("udta",String(result,metadataOffset+4,4,Charsets.ISO_8859_1))
            assertArrayEquals(unknown,result.copyOfRange(metadataOffset+8,metadataOffset+8+unknown.size))
            val metadata = result.copyOfRange(metadataOffset,result.size)
            assertTrue(String(metadata,Charsets.ISO_8859_1).contains("covr"))
            assertTrue(String(metadata,Charsets.UTF_8).contains("Глава"))
            assertTrue(metadata.toList().windowed(artwork.size).any { it == artwork.toList() })
        }
    }

    @Test fun oversizedUserMetadataStillRejected() {
        val ftyp = atom("ftyp","M4A ".toByteArray())
        val media = atom("mdat",byteArrayOf(1,2,3))
        val moov = atom("moov",atom("mvhd",byteArrayOf(0))+atom("trak",byteArrayOf(0))+
            atom("udta",atom("free",ByteArray(4*1024*1024))))
        val source = File(temp.newFolder(),"01.m4a").apply { writeBytes(ftyp+media+moov) }
        val target = File(temp.newFolder(),"01.m4a")
        var reason = ""
        assertFalse(AudioTags.write(source,target,fields,onUnsupported={reason=it}) {})
        assertEquals("metadata_limit",reason)
        assertFalse(target.exists())
    }

    @Test fun extendedMdatBecomesFreeAndOrdinaryMdatAtSamePayloadOffset() {
        val ftyp = atom("ftyp","mp42".toByteArray())
        val payload = byteArrayOf(1,2,3,4,5)
        val extended = ByteBuffer.allocate(16+payload.size).putInt(1)
            .put("mdat".toByteArray()).putLong(16L+payload.size).put(payload).array()
        val regular = atom("free",byteArrayOf())+atom("mdat",payload)
        val moov = atom("moov",atom("mvhd",byteArrayOf(0))+
            atom("trak",atom("stco",byteArrayOf(0,0,0,0))))
        for (front in listOf(false,true)) {
            val original = if(front) ftyp+moov+extended else ftyp+extended+moov
            val offset = ftyp.size+if(front) moov.size else 0
            val source = File(temp.newFolder(),"01.m4a").apply { writeBytes(original) }
            val target = File(temp.newFolder(),"01.m4a")
            assertTrue(AudioTags.write(source,target,fields) {})
            val raw = target.readBytes()
            assertArrayEquals(original,source.readBytes())
            assertArrayEquals(regular,raw.copyOfRange(offset,offset+extended.size))
            assertArrayEquals(payload,raw.copyOfRange(offset+16,offset+extended.size))
            assertTrue(String(raw,Charsets.UTF_8).contains("Глава"))
            val again = File(temp.newFolder(),"01.m4a")
            assertTrue(AudioTags.write(target,again,fields) {})
            assertArrayEquals(raw,again.readBytes())
        }
    }

    @Test fun realExtendedMdatRetaggingKeepsAudioAndArtwork() {
        org.junit.Assume.assumeTrue(runCatching {
            command("ffmpeg","-version"); command("ffprobe","-version"); true
        }.getOrDefault(false))
        val original = File(temp.newFolder(),"01.m4a")
        command("ffmpeg","-v","error","-f","lavfi","-i","sine=frequency=440:duration=1",
            "-c:a","aac",original.absolutePath)
        val raw = original.readBytes()
        // FFmpeg normally writes a minimal free box just before mdat.
        // Recreate MediaMuxer-style extended mdat with identical extent.
        var pos = 0
        var prev = -1
        var found = false
        while(pos+8 <= raw.size) {
            val n = ByteBuffer.wrap(raw,pos,4).int
            require(n >= 8 && n <= raw.size-pos)
            val kind = String(raw,pos+4,4,Charsets.ISO_8859_1)
            if(kind == "mdat") {
                require(prev == pos-8 && String(raw,prev+4,4,Charsets.ISO_8859_1) == "free")
                ByteBuffer.wrap(raw,prev,16).putInt(1).put("mdat".toByteArray()).putLong(n+8L)
                found = true
                break
            }
            prev=pos
            pos+=n
        }
        assertTrue("fixture has mdat",found)
        val source = File(temp.newFolder(),"01.m4a").apply { writeBytes(raw) }
        val target = File(temp.newFolder(),"01.m4a")
        val artwork = jpeg()
        assertTrue(AudioTags.write(source,target,fields.copy(artwork=artwork)) {})
        val result = target.readBytes()
        assertEquals(8,ByteBuffer.wrap(result,prev,4).int)
        assertEquals("free",String(result,prev+4,4,Charsets.ISO_8859_1))
        assertEquals("mdat",String(result,pos+4,4,Charsets.ISO_8859_1))
        val mediaEnd = pos+ByteBuffer.wrap(result,pos,4).int
        assertArrayEquals(raw.copyOfRange(pos+8,mediaEnd),result.copyOfRange(pos+8,mediaEnd))
        val actual = JSONObject(command("ffprobe","-v","error","-show_entries","format_tags",
            "-of","json",target.absolutePath)).getJSONObject("format").getJSONObject("tags")
        assertEquals(fields.title,actual.getString("title"))
        assertEquals(fields.artist,actual.getString("artist"))
        assertArtwork(target,artwork)
        fun hash(file:File) = command("ffmpeg","-v","error","-i",file.absolutePath,"-map","0:a:0","-f","hash","-hash","sha256","-")
        assertEquals(hash(original),hash(target))
    }

    @Test fun finalSizeZeroMdatGetsExplicitLengthWithoutMovingAudio() {
        val ftyp = atom("ftyp","M4A ".toByteArray())
        val moov = atom("moov",atom("mvhd",byteArrayOf(0)) + atom("trak",atom("stco",byteArrayOf(0,0,0,0))))
        val payload = byteArrayOf(1,2,3,4,5)
        val media = atom("mdat",payload).apply { fill(0,0,4) }
        val source = temp.newFile("01.m4a").apply { writeBytes(ftyp+moov+media) }
        val target = File(temp.newFolder(),"01.m4a")
        assertTrue(AudioTags.write(source,target,fields) {})
        val result = target.readBytes()
        assertArrayEquals(atom("mdat",payload),result.copyOfRange(ftyp.size+moov.size,ftyp.size+moov.size+media.size))
        assertArrayEquals(ftyp+moov+media,source.readBytes())
    }

    @Test fun diagnosticCountsAreBoundedAndRoundTrip() {
        val value = AudioTagDiagnostics.encode(101,mapOf("mp4_fragmented" to (98 to 1),"validation" to (2 to 99)))
        val report = requireNotNull(AudioTagDiagnostics.decode(value))
        assertEquals(100,report.skipped)
        assertEquals(101,report.total)
        assertEquals(99,report.reasons.last().first)
        assertNull(AudioTagDiagnostics.decode("audio_tags_skipped:10:validation=11=1"))
        assertNull(AudioTagDiagnostics.decode("audio_tags_skipped:10:unknown=1=1"))
        assertNull(AudioTagDiagnostics.decode("audio_tags_skipped"))
    }

    @Test fun unsupportedLayoutLeavesSourceAndNoPartialOutput() {
        val original = atom("ftyp",byteArrayOf(0)) + atom("moof",byteArrayOf(0))
        val source = temp.newFile("01.m4a").apply { writeBytes(original) }
        val target = File(temp.newFolder(),"01.m4a")
        var reason: String? = null
        assertFalse(AudioTags.write(source,target,fields, onUnsupported = { reason = it }) {})
        assertEquals("mp4_fragmented",reason)
        assertFalse(target.exists())
        assertArrayEquals(original,source.readBytes())
    }

    @Test fun cancellationRemovesOutputAndKeepsSource() {
        val original = ByteArray(100000) { 1 }
        val source = temp.newFile("01.mp3").apply { writeBytes(original) }
        val target = File(temp.newFolder(),"01.mp3")
        var checks = 0
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            AudioTags.write(source,target,fields) {
                if (++checks > 1) throw java.util.concurrent.CancellationException()
            }
        }
        assertFalse(target.exists())
        assertArrayEquals(original,source.readBytes())
    }

    private fun command(vararg args: String): String {
        val process = ProcessBuilder(*args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(output, 0, process.waitFor())
        return output
    }

    private fun jpeg(): ByteArray {
        val image = File(temp.newFolder(),"fixture.jpg")
        command("ffmpeg","-v","error","-f","lavfi","-i","color=c=blue:s=32x32:d=0.1",
            "-frames:v","1","-c:v","mjpeg","-threads","1","-pix_fmt","yuvj420p",
            image.absolutePath)
        return image.readBytes().also { assertTrue(AudioTags.supportsArtwork(it)) }
    }

    private fun assertArtwork(file: File, expected: ByteArray) {
        val info = JSONObject(command("ffprobe","-v","error","-show_streams","-of","json",file.absolutePath))
        val streams = info.getJSONArray("streams")
        val pictures = (0 until streams.length()).map { streams.getJSONObject(it) }.filter {
            it.optJSONObject("disposition")?.optInt("attached_pic") == 1
        }
        assertEquals(1,pictures.size)
        assertEquals("mjpeg",pictures.single().getString("codec_name"))
        val extracted = File(temp.newFolder(),"cover.jpg")
        command("ffmpeg","-v","error","-i",file.absolutePath,"-map","0:v:0","-c","copy",
            "-frames:v","1",extracted.absolutePath)
        assertArrayEquals(expected,extracted.readBytes())
    }

    @Test fun invalidArtworkDoesNotModifySource() {
        val source = temp.newFile("01.mp3").apply { writeBytes(byteArrayOf(1,2,3,4)) }
        val target = File(temp.newFolder(),"01.mp3")
        var reason = ""
        assertFalse(AudioTags.write(source,target,fields.copy(artwork=byteArrayOf(1,2,3,4)),
            onUnsupported = { reason = it }) {})
        assertEquals("cover_skipped",reason)
        assertFalse(target.exists())
    }

    /** Synthetic DASH media with the same relative addressing as the source
     * provider. No copyrighted audio or provider URLs in test fixtures. */
    @Test fun fragmentedDashRoundTrip() {
        org.junit.Assume.assumeTrue(runCatching {
            command("ffmpeg","-version"); command("ffprobe","-version"); true
        }.getOrDefault(false))
        val source = File(temp.newFolder(),"01.m4a")
        val target = File(temp.newFolder(),"01.m4a")
        command("ffmpeg","-hide_banner","-loglevel","error","-f","lavfi","-i",
            "sine=frequency=440:duration=1","-c:a","aac","-movflags","+dash+skip_trailer",
            "-frag_duration","200000",source.absolutePath)
        var reason = ""
        val artwork = jpeg()
        val success = AudioTags.write(source,target,fields.copy(artwork=artwork),onUnsupported = { reason = it }) {}
        assertTrue("fragmented MP4: " + reason,success)
        assertArtwork(target,artwork)
        val tags = JSONObject(command("ffprobe","-v","error","-show_entries","format_tags","-of","json",
            target.absolutePath)).getJSONObject("format").getJSONObject("tags")
        assertEquals("Глава",tags.getString("title"))
        assertEquals("Дозоры",tags.getString("album"))
        assertEquals("Автор",tags.getString("artist"))
        assertEquals("2/3",tags.getString("track"))
        fun hash(file: File) = command("ffmpeg","-v","error","-i",file.absolutePath,"-map","0:a:0",
            "-f","hash","-hash","sha256","-")
        assertEquals(hash(source),hash(target))
        fun suffix(file: File): ByteArray {
            val b = file.readBytes()
            var pos = 0
            while (pos + 8 <= b.size) {
                val n = ByteBuffer.wrap(b,pos,4).int
                if (String(b,pos+4,4,Charsets.ISO_8859_1) == "sidx") return b.copyOfRange(pos,b.size)
                require(n >= 8 && n <= b.size-pos)
                pos += n
            }
            error("missing sidx")
        }
        assertArrayEquals(suffix(source),suffix(target))
        // FFmpeg's empty initialization movie has zero mvhd duration. Verify
        // that the writer advertises the complete indexed duration, not a fragment.
        fun movieDuration(file: File): Double {
            val b = file.readBytes()
            var pos = 0
            while (pos + 8 <= b.size) {
                val n = ByteBuffer.wrap(b,pos,4).int
                require(n >= 8 && n <= b.size-pos)
                if (String(b,pos+4,4,Charsets.ISO_8859_1) == "moov") {
                    var child = pos+8
                    while (child+8 <= pos+n) {
                        val size = ByteBuffer.wrap(b,child,4).int
                        require(size >= 8 && size <= pos+n-child)
                        if (String(b,child+4,4,Charsets.ISO_8859_1) == "mvhd") {
                            val h = ByteBuffer.wrap(b)
                            require(b[child+8].toInt() == 0)
                            return (h.getInt(child+24).toLong() and 0xffffffffL).toDouble() /
                                (h.getInt(child+20).toLong() and 0xffffffffL)
                        }
                        child += size
                    }
                }
                pos += n
            }
            error("missing mvhd")
        }
        assertEquals(0.0,movieDuration(source),0.0)
        assertTrue("complete movie duration",movieDuration(target) in 0.95..1.1)
    }

    @Test fun androidMuxerMetaGetsFullBoxHeaderWithoutChangingValuesOrOffsets() {
        val ftyp = atom("ftyp","M4A ".toByteArray())
        val media = atom("mdat",byteArrayOf(1,2,3,4,5))
        fun i(n:Int) = ByteBuffer.allocate(4).putInt(n).array()
        val handler = atom("hdlr",i(0)+i(0)+"mdta".toByteArray()+ByteArray(13))
        val key = "com.android.version".toByteArray()
        val keys = atom("keys",i(0)+i(1)+i(8+key.size)+"mdta".toByteArray()+key)
        val item = i(26)+i(1)+atom("data",i(1)+i(0)+"16".toByteArray())
        val serviceBody = handler+keys+atom("ilst",item)
        val direct = atom("meta",serviceBody)
        val full = atom("meta",i(0)+serviceBody)
        val mvhd = atom("mvhd",byteArrayOf(0))
        val track = atom("trak",atom("stco",byteArrayOf(0,0,0,0)))
        val source = File(temp.newFolder(),"01.m4a").apply {
            writeBytes(ftyp+media+atom("moov",mvhd+direct+track))
        }
        val target = File(temp.newFolder(),"01.m4a")
        assertTrue(AudioTags.write(source,target,fields) {})
        val raw = target.readBytes()
        assertArrayEquals(ftyp+media,raw.copyOfRange(0,ftyp.size+media.size))
        val metaOffset = ftyp.size+media.size+8+mvhd.size
        assertArrayEquals(full,raw.copyOfRange(metaOffset,metaOffset+full.size))
        val next = metaOffset+full.size
        assertArrayEquals(track,raw.copyOfRange(next,next+track.size))
        assertTrue(String(raw,Charsets.UTF_8).contains("Глава"))
        val second = File(temp.newFolder(),"01.m4a")
        assertTrue(AudioTags.write(target,second,fields) {})
        assertArrayEquals(raw,second.readBytes())
    }

    @Test fun androidServiceOnlyPairIsRemovedButUnknownKeysArePreserved() {
        val ftyp = atom("ftyp","M4A ".toByteArray())
        val media = atom("mdat",byteArrayOf(1,2,3,4,5))
        fun i(n:Int) = ByteBuffer.allocate(4).putInt(n).array()
        val handler = atom("hdlr",i(0)+i(0)+"mdta".toByteArray()+ByteArray(13))
        fun key(name:String): ByteArray = i(8+name.length)+"mdta".toByteArray()+name.toByteArray()
        fun value(index:Int,type:Int,bytes:ByteArray): ByteArray {
            val data = atom("data",i(type)+i(0)+bytes)
            return i(8+data.size)+i(index)+data
        }
        val mvhd = atom("mvhd",byteArrayOf(0))
        val track = atom("trak",atom("stco",byteArrayOf(0,0,0,0)))
        for (full in listOf(false,true)) for (known in listOf(false,true)) {
            val keys = atom("keys",i(0)+i(2)+key("com.android.version")+
                key(if(known) "com.video.file.type" else "com.example.other"))
            val items = atom("ilst",value(1,1,"16".toByteArray())+value(2,67,i(0)))
            val body = handler+keys+items
            val direct = atom("meta",(if(full) i(0) else byteArrayOf())+body)
            val source = File(temp.newFolder(),"01.m4a").apply {
                writeBytes(ftyp+media+atom("moov",mvhd+direct+track))
            }
            val target = File(temp.newFolder(),"01.m4a")
            assertTrue(AudioTags.write(source,target,fields) {})
            val raw = target.readBytes()
            assertArrayEquals(ftyp+media,raw.copyOfRange(0,ftyp.size+media.size))
            val pos = ftyp.size+media.size+8+mvhd.size
            val retained = if(known) byteArrayOf() else atom("meta",i(0)+body)
            assertArrayEquals(retained+track,raw.copyOfRange(pos,pos+retained.size+track.size))
            assertTrue(String(raw,Charsets.UTF_8).contains("Глава"))
            val again = File(temp.newFolder(),"01.m4a")
            assertTrue(AudioTags.write(target,again,fields) {})
            assertArrayEquals(raw,again.readBytes())
        }
    }

    @Test fun largePlayableM4aHasReadableTextAndArtwork() {
        org.junit.Assume.assumeTrue(runCatching {
            command("ffmpeg","-version"); command("ffprobe","-version"); true
        }.getOrDefault(false))
        val source = File(temp.newFolder(),"01.m4a")
        command("ffmpeg","-v","error","-f","lavfi","-i","sine=frequency=440:duration=1",
            "-c:a","aac",source.absolutePath)
        // Enlarge a genuine trailing movie with a legal free child; offsets
        // remain unchanged. The earlier large-track test covers exact stsz bytes.
        val raw = source.readBytes()
        var pos = 0
        while (pos+8 <= raw.size) {
            val n = ByteBuffer.wrap(raw,pos,4).int
            require(n >= 8 && n <= raw.size-pos)
            if (String(raw,pos+4,4,Charsets.ISO_8859_1) == "moov") {
                assertEquals(raw.size,pos+n)
                val padding = atom("free",ByteArray(5*1024*1024))
                ByteBuffer.wrap(raw).putInt(pos,n+padding.size)
                source.writeBytes(raw+padding)
                break
            }
            pos += n
        }
        assertTrue(source.length() > 5L*1024*1024)
        val output = File(temp.newFolder(),"01.m4a")
        val artwork = jpeg()
        val book = fields.copy(title="Ночной дозор",album="Ночной дозор",artist="Сергей Лукьяненко",
            track=1,count=1,artwork=artwork)
        assertTrue(AudioTags.write(source,output,book) {})
        val actual = JSONObject(command("ffprobe","-v","error","-show_entries","format_tags",
            "-of","json",output.absolutePath)).getJSONObject("format").getJSONObject("tags")
        assertEquals(book.title,actual.getString("title"))
        assertEquals(book.album,actual.getString("album"))
        assertEquals(book.artist,actual.getString("artist"))
        assertArtwork(output,artwork)
        fun hash(file:File) = command("ffmpeg","-v","error","-i",file.absolutePath,"-map","0:a:0","-f","hash","-hash","sha256","-")
        assertEquals(hash(source),hash(output))
    }

    @Test fun m4bHasAudiobookKindAndRetainsAacAndTags() {
        org.junit.Assume.assumeTrue(runCatching {
            command("ffmpeg","-version"); command("ffprobe","-version"); true
        }.getOrDefault(false))
        val source = File(temp.newFolder(),"01.m4a")
        command("ffmpeg","-v","error","-f","lavfi","-i","sine=frequency=440:duration=1",
            "-c:a","aac",source.absolutePath)
        val tagged = File(temp.newFolder(),"01.m4a")
        val artwork = jpeg()
        val book = fields.copy(artwork=artwork,audiobookContainer=true,track=1,count=1)
        assertTrue(AudioTags.write(source,tagged,book) {})
        val output = AudioOutput.asM4b(tagged)
        val actual = JSONObject(command("ffprobe","-v","error","-show_entries","format_tags",
            "-of","json",output.absolutePath)).getJSONObject("format").getJSONObject("tags")
        assertEquals(book.title,actual.getString("title"))
        assertEquals(book.artist,actual.getString("artist"))
        assertEquals(book.album,actual.getString("album"))
        assertEquals("1/1",actual.getString("track"))
        val raw = output.readBytes()
        // Verify the exact iTunes stik/data atom: integer type 21, kind 2.
        val expected = atom("stik",atom("data",ByteBuffer.allocate(9).putInt(21).putInt(0).put(2.toByte()).array()))
        assertTrue(raw.toList().windowed(expected.size).any { it == expected.toList() })
        assertArtwork(output,artwork)
        fun hash(file:File) = command("ffmpeg","-v","error","-i",file.absolutePath,"-map","0:a:0","-f","hash","-hash","sha256","-")
        assertEquals(hash(source),hash(output))
    }

    /** Generate short genuine audio on CI; compare decoded samples and reader tags. */
    @Test fun realMp3AndM4aRoundTrip() {
        org.junit.Assume.assumeTrue(runCatching {
            command("ffmpeg","-version"); command("ffprobe","-version"); true
        }.getOrDefault(false))
        for ((extension,codec,fastStart) in listOf(Triple("mp3","libmp3lame",false),
                Triple("m4a","aac",false),Triple("m4a","aac",true))) {
            val source = File(temp.newFolder(),"01.$extension")
            val target = File(temp.newFolder(),"01.$extension")
            val args = mutableListOf("ffmpeg","-hide_banner","-loglevel","error","-f","lavfi","-i",
                "sine=frequency=440:duration=0.25","-c:a",codec,"-metadata","title=Old")
            if (fastStart) args.addAll(listOf("-movflags","+faststart"))
            args.add(source.absolutePath)
            command(*args.toTypedArray())
            val artwork = jpeg()
            assertTrue(extension,AudioTags.write(source,target,fields.copy(artwork=artwork)) {})
            assertArtwork(target,artwork)
            val retagged = File(temp.newFolder(),"02." + extension)
            assertTrue(AudioTags.write(target,retagged,fields.copy(artwork=artwork)) {})
            assertArtwork(retagged,artwork)
            val tags = command("ffprobe","-v","error","-show_entries","format_tags","-of","json",target.absolutePath)
            val actual = JSONObject(tags).getJSONObject("format").getJSONObject("tags")
            assertEquals("Глава",actual.getString("title"))
            assertEquals("Дозоры",actual.getString("album"))
            assertEquals("Автор",actual.getString("artist"))
            assertEquals(extension + " fastStart=" + fastStart + " track metadata", "2/3", actual.getString("track"))
            fun hash(file: File) = command("ffmpeg","-v","error","-i",file.absolutePath,"-map","0:a:0",
                "-f","hash","-hash","sha256","-")
            assertEquals(extension + " fastStart=" + fastStart + " decoded audio hash", hash(source),hash(target))
            assertEquals(extension + " retagged decoded audio hash", hash(source),hash(retagged))
        }
    }
}
