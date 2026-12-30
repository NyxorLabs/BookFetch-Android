package ru.nyxor.bookfetch

import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Id3ChaptersTest {
    @get:Rule val temp = TemporaryFolder()
    private val source by lazy { temp.newFile("book.mp3") }
    private fun int(n: Int) = ByteBuffer.allocate(4).putInt(n).array()
    private fun sync(n: Int) = ByteArray(4) { (n ushr ((3-it)*7) and 127).toByte() }
    private fun frame(id: String, data: ByteArray, version: Int = 4) =
        id.toByteArray() + (if (version == 4) sync(data.size) else int(data.size)) + byteArrayOf(0,0) + data
    private fun text(name: String, version: Int = 4) = frame("TIT2",
        if (version == 3) byteArrayOf(1) + name.toByteArray(Charsets.UTF_16) + byteArrayOf(0,0)
        else byteArrayOf(3) + name.toByteArray() + byteArrayOf(0), version)
    private fun chap(id: String, start: Int, end: Int, title: ByteArray = text(id), version: Int = 4, offset: Int = -1) =
        frame("CHAP", id.toByteArray() + byteArrayOf(0) + int(start) + int(end) + int(offset) + int(-1) + title, version)
    private fun toc(ids: String = "a\u0000b\u0000", flags: Int = 3, count: Int = 2) =
        frame("CTOC", "root\u0000".toByteArray() + byteArrayOf(flags.toByte(), count.toByte()) + ids.toByteArray())
    private fun tag(body: ByteArray, version: Int = 4) =
        "ID3".toByteArray() + byteArrayOf(version.toByte(),0,0) + sync(body.size) + body + byteArrayOf(-1,-5,0,0)
    private fun read(bytes: ByteArray): Id3Chapters {
        source.writeBytes(bytes)
        return Id3Chapters.read(source) {}
    }
    private fun invalid(bytes: ByteArray) {
        assertEquals("audio_chapters_missing_or_invalid", assertThrows(EpubFailure::class.java) { read(bytes) }.code)
    }

    @Test fun orderedReferencesOverridePhysicalOrderAndSizesRespectVersion() {
        for (v in listOf(3,4)) {
            val name = "Глава".repeat(25)
            val a = chap("a",0,777,text(name,v),v)
            val b = chap("b",777,2500,text("Финал",v),v)
            val parsed = read(tag(b + toc() + a + ByteArray(4),v))
            assertEquals(listOf(AudioTags.ChapterMarker(0,name), AudioTags.ChapterMarker(777000,"Финал")), parsed.markers)
            assertEquals(2500L, parsed.endMs)
        }
    }

    @Test fun rejectsAmbiguousReferencesHierarchyAndDiscontinuousTimes() {
        val a = chap("a",0,100)
        val b = chap("b",100,200)
        for (bad in listOf(byteArrayOf(),toc()+toc(),toc(flags=2),toc(flags=1),toc(flags=7),
            toc("b\u0000a\u0000"),toc("a\u0000a\u0000"),toc("a\u0000c\u0000"),
            toc("a\u0000",count=1),toc("a\u0000b"),toc("root\u0000a\u0000"))) invalid(tag(bad+a+b))
        invalid(tag(toc()+a+b+a))
        invalid(tag(toc()+chap("root",0,100)+b))
        for (bad in listOf(chap("b",99,200),chap("b",101,200),chap("b",100,100),
            chap("b",100,-1),chap("b",100,200,offset=1))) invalid(tag(toc()+a+bad))
        invalid(tag(toc()+chap("a",1,100)+b))
    }

    @Test fun rejectsBrokenOrAmbiguousNamesSizesAndFlags() {
        val prefix = toc()+chap("a",0,100)
        for (title in listOf(byteArrayOf(),text(" "),text("a")+text("b"),text("a\u0000b"),
            frame("TIT2",byteArrayOf(3,-1)),frame("TIT2",byteArrayOf(1,0,65)), text("a").dropLast(1).toByteArray(),
            text("x")+toc(),text("x")+chap("c",123,150))) invalid(tag(prefix+chap("b",100,200,title)))
        val good = tag(prefix+chap("b",100,200))
        for (pos in listOf(0,3,4,5,6,14,18)) invalid(good.clone().apply { this[pos] = -1 })
        invalid(good.copyOf(20))
        invalid(good.dropLast(4).toByteArray()+good)
        invalid(tag(prefix+chap("b",100,200)+byteArrayOf(0,1)))
        invalid(byteArrayOf(0,1,2))
        source.writeBytes(good)
        assertThrows(CancellationException::class.java) { Id3Chapters.read(source) { throw CancellationException() } }
    }
}
