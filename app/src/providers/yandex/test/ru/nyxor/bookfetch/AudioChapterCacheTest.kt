package ru.nyxor.bookfetch

import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import okhttp3.HttpUrl.Companion.toHttpUrl

class AudioChapterCacheTest {
    @Test fun reuseVerifiedChapterAndRejectCorruption() {
        val root = Files.createTempDirectory("audio-cache-test").toFile()
        try {
            val cache = AudioChapterCache(root)
            val id = UUID.randomUUID().toString()
            val owner = cache.prepare(id,"book","fixture-token",2)
            val chapter = AudioChapter(1,"A","https://example.org/a.m4a?q=1".toHttpUrl(),"m4a")
            val key = cache.identity(owner,chapter,"01.m4a")
            val temp = cache.temporary(id)
            temp.writeBytes(byteArrayOf(1,2,3))
            val saved = cache.commit(id,"01.m4a",key,temp) {}
            assertEquals(AudioCacheProgress(3,1,2),cache.snapshot(id))
            assertEquals(owner,cache.prepare(id,"book","fixture-token",2))
            assertEquals(saved,cache.load(id,"01.m4a",key) {})
            saved.writeBytes(byteArrayOf(3,2,1))
            assertNull(cache.load(id,"01.m4a",key) {})
            assertEquals(AudioCacheProgress(0,0,2),cache.snapshot(id))
        } finally { root.deleteRecursively() }
    }

    @Test fun transcodedCheckpointsSurviveReopenAndRejectCorruptionOrChangedSettings() {
        val root = Files.createTempDirectory("mp3-cache-test").toFile()
        try {
            var cache = AudioChapterCache(root)
            val id = UUID.randomUUID().toString()
            val owner = cache.prepare(id,"book","fixture-token",3)
            val sources = (1..3).map { i ->
                val name = "0$i.m4a"
                val chapter = AudioChapter(i,"Chapter","https://example.org/$name".toHttpUrl(),"m4a")
                val key = cache.identity(owner,chapter,name)
                val temp = cache.temporary(id)
                temp.writeBytes(byteArrayOf(i.toByte(),2,3))
                cache.commit(id,name,key,temp) {} to key
            }
            fun identity(i: Int, encoding: Mp3Encoding = Mp3Encoding.VBR4) =
                cache.transcodeIdentity(id,owner,AudioSaveMode.MP3_CHAPTERS,encoding,3,i,
                    listOf(sources[i].first),listOf(sources[i].second)) {}
            val keys = (0..2).map { identity(it) }
            val first = cache.transcodeTemporary(id,"01.mp3").apply { writeBytes(byteArrayOf(4,5,6)) }
            cache.commitTranscoded(id,"01.mp3",keys[0],first,100) {}
            val interrupted = cache.transcodeTemporary(id,"02.mp3").apply { writeBytes(byteArrayOf(7)) }
            val third = cache.transcodeTemporary(id,"03.mp3").apply { writeBytes(byteArrayOf(8,9,10)) }
            val thirdSaved = cache.commitTranscoded(id,"03.mp3",keys[2],third,100) {}
            cache = AudioChapterCache(root)
            assertEquals(owner,cache.prepare(id,"book","fixture-token",3))
            assertFalse(interrupted.exists())
            assertNotNull(cache.loadTranscoded(id,"01.mp3",keys[0],100) {})
            assertNull(cache.loadTranscoded(id,"02.mp3",keys[1],100) {})
            assertNotNull(cache.loadTranscoded(id,"03.mp3",keys[2],100) {})
            thirdSaved.writeBytes(byteArrayOf(10,9,8))
            assertNull(cache.loadTranscoded(id,"03.mp3",keys[2],100) {})
            assertNotEquals(keys[0],identity(0,Mp3Encoding.CBR64))
            assertNull(cache.loadTranscoded(id,"01.mp3",identity(0,Mp3Encoding.CBR64),100) {})
            sources[0].first.writeBytes(byteArrayOf(9,8,7))
            assertNotEquals(keys[0],identity(0))
            val next=cache.transcodeTemporary(id,"02.mp3").apply { writeBytes(byteArrayOf(1,2,3)) }
            try {
                cache.commitTranscoded(id,"02.mp3",keys[1],next,2) {}
                fail("Checkpoint limit must be enforced")
            } catch(e:EpubFailure) { assertEquals("audio_transcode_limit",e.code) }
            cache.clear(id)
            assertNull(cache.snapshot(id))
            assertFalse(root.resolve(id).exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun incompleteFileAndChangedIdentityAreNotReused() {
        val root = Files.createTempDirectory("audio-cache-test").toFile()
        try {
            val cache = AudioChapterCache(root)
            val id = UUID.randomUUID().toString()
            val owner = cache.prepare(id,"book","fixture-token",2)
            val chapter = AudioChapter(1,"A","https://example.org/a.m4a?q=1".toHttpUrl(),"m4a")
            val key = cache.identity(owner,chapter,"01.m4a")
            val temp = cache.temporary(id)
            temp.writeBytes(byteArrayOf(1,2,3))
            cache.prepare(id,"book","fixture-token",2)
            assertFalse(temp.exists())
            val next = cache.temporary(id)
            next.writeBytes(byteArrayOf(1,2,3))
            cache.commit(id,"01.m4a",key,next) {}
            val changed = cache.identity(owner,chapter.copy(url="https://example.org/a.m4a?q=2".toHttpUrl()),"01.m4a")
            assertNull(cache.load(id,"01.m4a",changed) {})
            val again = cache.temporary(id)
            again.writeBytes(byteArrayOf(4))
            cache.commit(id,"01.m4a",key,again) {}
            assertNotEquals(owner,cache.prepare(id,"book","other-token",2))
            assertEquals(AudioCacheProgress(0,0,2),cache.snapshot(id))
            cache.clear(id)
            assertNull(cache.snapshot(id))
        } finally { root.deleteRecursively() }
    }
}
