package ru.nyxor.bookfetch

import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import okhttp3.HttpUrl.Companion.toHttpUrl

class AudioPartialTest {
    @Test fun preservesPartialAcrossCacheRecreationAndCountsOnlyCompleteChapters() {
        val root = Files.createTempDirectory("audio-partial-test").toFile()
        try {
            val id = UUID.randomUUID().toString()
            val cache = AudioChapterCache(root)
            val owner = cache.prepare(id,"book","test-token",2)
            val first = AudioChapter(1,"First","https://example.org/a.m4a".toHttpUrl(),"m4a")
            val full = cache.temporary(id)
            full.writeBytes(ByteArray(10))
            cache.commit(id,"01.m4a",cache.identity(owner,first,"01.m4a"),full) {}
            val second = AudioChapter(2,"Second","https://example.org/b.m4a".toHttpUrl(),"m4a")
            val key = cache.identity(owner,second,"02.m4a")
            cache.beginPartial(id,"02.m4a",key,"\"v1\"",100).writeBytes(ByteArray(30))
            val reopened = AudioChapterCache(root)
            reopened.prepare(id,"book","test-token",2)
            assertEquals(AudioCacheProgress(40,1,2),reopened.snapshot(id))
            val partial = requireNotNull(reopened.loadPartial(id,"02.m4a",key))
            assertEquals(PartialTransfer(30,100,"\"v1\""),partial)
            assertTrue(ResumeProtocol.validRange(partial,"\"v1\"","bytes 30-99/100",70))
            assertFalse(ResumeProtocol.validRange(partial,"\"v2\"","bytes 30-99/100",70))
            assertFalse(ResumeProtocol.validRange(partial,"\"v1\"","bytes 31-99/100",69))
            assertFalse(ResumeProtocol.validRange(partial,"\"v1\"","bytes 30-99/101",70))
            reopened.partialFile(id).appendBytes(ByteArray(70))
            val completed = reopened.commit(id,"02.m4a",key,reopened.partialFile(id)) {}
            reopened.discardPartial(id)
            assertEquals(100L,completed.length())
            assertEquals(AudioCacheProgress(110,2,2),reopened.snapshot(id))
        } finally { root.deleteRecursively() }
    }

    @Test fun largeChapterPartialRetainsLongLengthAndValidator() {
        val root = Files.createTempDirectory("audio-large-partial").toFile()
        try {
            val id=UUID.randomUUID().toString()
            val cache=AudioChapterCache(root)
            val owner=cache.prepare(id,"book","synthetic",1)
            val chapter=AudioChapter(1,"Fixture","https://example.org/a.m4a".toHttpUrl(),"m4a")
            val key=cache.identity(owner,chapter,"01.m4a")
            val total=6L*1024*1024*1024
            cache.beginPartial(id,"01.m4a",key,"\"v1\"",total).writeBytes(ByteArray(30))
            val reopened=AudioChapterCache(root)
            reopened.prepare(id,"book","synthetic",1)
            val partial=requireNotNull(reopened.loadPartial(id,"01.m4a",key))
            assertEquals(PartialTransfer(30,total,"\"v1\""),partial)
            assertTrue(ResumeProtocol.validRange(partial,"\"v1\"","bytes 30-${total-1}/$total",total-30))
            assertEquals(AudioCacheProgress(30,0,1),reopened.snapshot(id))
        } finally { root.deleteRecursively() }
    }

    @Test fun weakValidatorAndChangedReferenceCannotBeResumed() {
        val root = Files.createTempDirectory("audio-partial-test").toFile()
        try {
            val id = UUID.randomUUID().toString()
            val cache = AudioChapterCache(root)
            val owner = cache.prepare(id,"book","test-token",1)
            val chapter = AudioChapter(1,"One","https://example.org/a.m4a?x=1".toHttpUrl(),"m4a")
            val key = cache.identity(owner,chapter,"01.m4a")
            cache.beginPartial(id,"01.m4a",key,"W/\"v1\"",100).writeBytes(ByteArray(30))
            assertNull(cache.loadPartial(id,"01.m4a",key))
            assertFalse(cache.partialFile(id).exists())
            cache.beginPartial(id,"01.m4a",key,"\"v1\"",100).writeBytes(ByteArray(30))
            val changed = cache.identity(owner,chapter.copy(url="https://example.org/a.m4a?x=2".toHttpUrl()),"01.m4a")
            assertNull(cache.loadPartial(id,"01.m4a",changed))
            cache.beginPartial(id,"01.m4a",key,"\"v1\"",100).writeBytes(ByteArray(30))
            cache.prepare(id,"book","new-token",1)
            assertNull(cache.loadPartial(id,"01.m4a",key))
            assertEquals(AudioCacheProgress(0,0,1),cache.snapshot(id))
        } finally { root.deleteRecursively() }
    }

    @Test fun firstChapterPartialEnablesResumeAfterNetworkFailure() {
        val row = DownloadJobEntity("id","yandex","AudioBook:book","Title",QueueStates.FAILED,
            bytesDownloaded = 30, createdAt = 1, errorCode = "network", chaptersDone = 0, chaptersTotal = 1)
        assertTrue(QueueStates.canResume(row))
        assertFalse(QueueStates.canResume(row.copy(bytesDownloaded = 0)))
        assertFalse(QueueStates.canResume(row.copy(errorCode = "books_403")))
    }
}
