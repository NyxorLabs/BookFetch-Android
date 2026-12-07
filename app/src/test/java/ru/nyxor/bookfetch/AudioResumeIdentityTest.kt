package ru.nyxor.bookfetch

import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import okhttp3.HttpUrl.Companion.toHttpUrl

class AudioResumeIdentityTest {
    private fun chapter(signature: String, tail: String = "chapter1", tier: String = "max_bit_rate",
        extra: String = "bitrate=128"): AudioChapter {
        // Observed server CDN layout: 2/5/1/12/signed/12/8 chars.
        val url = "https://audio.bookmate.ru/ab/12345/x/123456789012/$signature/abcdefghijkl/0001.m4a?signature=$tail&$extra"
        return AudioChapter(1,"Chapter",url.toHttpUrl(),"m4a",tier)
    }
    @Test fun commonCacheUsesOpaqueOwnerAndChapterKeys() {
        val root = Files.createTempDirectory("neutral-cache").toFile()
        try {
            val id = UUID.randomUUID().toString()
            val cache = AudioChapterCache(root)
            val a = "a".repeat(64)
            val b = "b".repeat(64)
            val chapter = "c".repeat(64)
            assertEquals(a, cache.prepare(id,a,1))
            val temp = cache.temporary(id)
            temp.writeBytes(byteArrayOf(1,2,3))
            val saved = cache.commit(id,"01.m4a",chapter,temp) {}
            assertEquals(saved,cache.load(id,"01.m4a",chapter) {})
            assertEquals(a,cache.prepare(id,a,1))
            assertEquals(saved,cache.load(id,"01.m4a",chapter) {})
            assertEquals(b,cache.prepare(id,b,1))
            assertNull(cache.load(id,"01.m4a",chapter) {})
        } finally { root.deleteRecursively() }
    }

    @Test fun rotatedSignatureKeepsIdentityWithoutChangingNetworkUrl() {
        val cache = AudioChapterCache(java.io.File("unused"))
        val first = chapter("a".repeat(188))
        val next = chapter("b".repeat(191),"chapter2")
        val key = cache.identity("owner",first,"01.m4a")
        assertNotEquals(first.url,next.url)
        assertEquals(key,cache.identity("owner",next,"01.m4a"))
        assertNotEquals(key,cache.identity("owner",next.copy(variant="min_bit_rate"),"01.m4a"))
        assertNotEquals(key,cache.identity("other",next,"01.m4a"))
        assertNotEquals(key,cache.identity("owner",chapter("b".repeat(191),extra="bitrate=64"),"01.m4a"))
        assertNotEquals(key,cache.identity("owner",next.copy(url=next.url.newBuilder().host("other.example").build()),"01.m4a"))
        val unknown1 = first.copy(url=first.url.newBuilder().host("other.example").build())
        val unknown2 = next.copy(url=next.url.newBuilder().host("other.example").build())
        assertNotEquals(cache.identity("owner",unknown1,"01.m4a"),cache.identity("owner",unknown2,"01.m4a"))
    }
    @Test fun verifiedFilesAndPartialSurviveSignatureRotationAndLegacyExactMatch() {
        val root = Files.createTempDirectory("audio-identity-test").toFile()
        try {
            val cache = AudioChapterCache(root)
            val id = UUID.randomUUID().toString()
            val owner = cache.prepare(id,"book","token",2)
            val first = chapter("a".repeat(188))
            val next = chapter("b".repeat(191),"chapter2")
            val temp = cache.temporary(id)
            temp.writeBytes(byteArrayOf(1,2,3))
            val saved = cache.commit(id,"01.m4a",cache.legacyIdentity(owner,first,"01.m4a"),temp) {}
            assertEquals(saved,cache.load(id,"01.m4a",cache.identity(owner,first,"01.m4a"),cache.legacyIdentity(owner,first,"01.m4a")) {})
            assertEquals(saved,cache.load(id,"01.m4a",cache.identity(owner,next,"01.m4a")) {})
            val second = first.copy(number=2)
            val changed = next.copy(number=2)
            val key = cache.identity(owner,second,"02.m4a")
            cache.beginPartial(id,"02.m4a",key,"\"v1\"",100).writeBytes(ByteArray(30))
            assertTrue(cache.hasMatchingPartial(id,"02.m4a",cache.identity(owner,changed,"02.m4a"),cache.legacyIdentity(owner,changed,"02.m4a")))
            assertEquals(PartialTransfer(30,100,"\"v1\""),cache.loadPartial(id,"02.m4a",cache.identity(owner,changed,"02.m4a")))
            assertEquals(AudioCacheProgress(33,1,2),cache.snapshot(id))
        } finally { root.deleteRecursively() }
    }
}
