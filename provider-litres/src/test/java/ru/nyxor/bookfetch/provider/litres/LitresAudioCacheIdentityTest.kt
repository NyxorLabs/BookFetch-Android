package ru.nyxor.bookfetch.provider.litres

import org.junit.Assert.*
import org.junit.Test

class LitresAudioCacheIdentityTest {
    @Test fun separatesAccountsBooksAndChangedChapterMetadata() {
        val owner = LitresAudioCacheIdentity.owner(1, "10")
        val item = FoundationAudioChapter("20", 1, "01.mp3", 123L)
        val key = LitresAudioCacheIdentity.chapter(owner,item,"01.mp3")
        assertTrue(key.matches(Regex("[a-f0-9]{64}")))
        assertEquals(key,LitresAudioCacheIdentity.chapter(owner,item,"01.mp3"))
        assertNotEquals(owner,LitresAudioCacheIdentity.owner(2,"10"))
        assertNotEquals(owner,LitresAudioCacheIdentity.owner(1,"11"))
        for (changed in listOf(item.copy(id="21"), item.copy(bytes=124L),
            item.copy(position=2), item.copy(filename="02.mp3"))) {
            assertNotEquals(key,LitresAudioCacheIdentity.chapter(owner,changed,"01.mp3"))
        }
        assertNotEquals(key,LitresAudioCacheIdentity.chapter(owner,item,"02.mp3"))
    }
}
