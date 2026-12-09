package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class SavedBooksTest {
    @Test fun onlySupportedFilesHaveViewerMime() {
        assertEquals("application/epub+zip",SavedBookAccess.mime("book.EPUB",false))
        assertEquals("audio/mpeg",SavedBookAccess.mime("01.mp3",true))
        assertEquals("audio/mp4",SavedBookAccess.mime("01.m4a",true))
        assertEquals("audio/mp4",SavedBookAccess.mime("01.m4b",true))
        assertNull(SavedBookAccess.mime("metadata.json",true))
        assertNull(SavedBookAccess.mime("cover.jpg",true))
        assertNull(SavedBookAccess.mime("book.zip",false))
        assertNull(SavedBookAccess.mime("book.zip",true))
        assertEquals("application/zip",SavedBookAccess.mime("book.ZIP",true,audioZip=true))
        assertNull(SavedBookAccess.mime("book.zip",false,audioZip=true))
        assertNull(SavedBookAccess.mime("book.zip",true,true,audioZip=true))
        assertNull(SavedBookAccess.mime("book.epub",true))
        assertEquals("application/vnd.comicbook+zip",SavedBookAccess.mime("book.cbz",false,true))
        assertEquals("application/pdf",SavedBookAccess.mime("book.pdf",false,true))
        assertNull(SavedBookAccess.mime("book.pdf",false))
        assertNull(SavedBookAccess.mime("book.pdf",true,true))
        assertNull(SavedBookAccess.mime("book.cbz",false))
        assertNull(SavedBookAccess.mime("book.epub",false,true))
        assertNull(SavedBookAccess.mime("01.mp3",false))
    }

    @Test fun everyDownloadRemainsVisibleExactlyOnceInItsSection() {
        val states=listOf(QueueStates.QUEUED,QueueStates.RUNNING,QueueStates.PAUSED,QueueStates.PAUSING,
            QueueStates.CANCELLING,QueueStates.INTERRUPTED,QueueStates.FAILED,QueueStates.CANCELED,QueueStates.COMPLETED)
        val jobs=states.mapIndexed { i,state -> DownloadJobEntity(i.toString(),"yandex","TextBook:"+i,
            "Fixture",state=state,createdAt=i.toLong()) }
        val sections=downloadSections(jobs)
        assertEquals(listOf(5,3,1),sections.map { it.second.size })
        assertEquals(jobs.map { it.id }.toSet(),sections.flatMap { it.second }.map { it.id }.toSet())
        assertEquals(jobs.size,sections.sumOf { it.second.size })
        assertEquals(QueueStates.COMPLETED,sections.last().second.single().state)
    }
}
