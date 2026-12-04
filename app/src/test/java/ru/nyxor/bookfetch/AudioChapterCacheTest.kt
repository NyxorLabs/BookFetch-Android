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
