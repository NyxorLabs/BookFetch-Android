package ru.nyxor.bookfetch

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class AudioDirectoryChainTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun resolvesOldSafMembersAndPreviouslyCreatedAuthor() {
        val root = "primary:Download/downloaded_rom"
        val author = "$root/Сергей Лукьяненко"
        val series = "$author/Дозоры"
        val book = "$series/Ночной Дозор"
        val member = "$book/01.mp3"
        assertEquals(listOf(author, series, book),
            AudioDirectoryChain.external(root, member, true))
        assertEquals(listOf(author, series, book),
            AudioDirectoryChain.external(root, book, false))
        assertEquals(listOf(author, book), AudioDirectoryChain.fromPath(
            listOf("volume", root, author, book, member), root, member, true))
    }

    @Test fun rejectsOutsideRootAndUnexpectedDepth() {
        val root = "primary:Download/downloaded_rom"
        for (leaf in listOf(root, root + "2/A/B/01.mp3",
            "$root/../A/B/01.mp3", "$root/A/01.mp3", "$root/A/B/C/D/01.mp3"))
            assertTrue(AudioDirectoryChain.external(root, leaf, true).isEmpty())
        assertTrue(AudioDirectoryChain.fromPath(listOf("other","A","B","file"),root,"file",true).isEmpty())
        assertTrue(AudioDirectoryChain.fromPath(listOf(root,"A","B","other"),root,"file",true).isEmpty())
    }

    @Test fun localCleanupPreservesRootOtherBooksAndFiles() {
        val root = temporary.newFolder("downloads").canonicalFile
        val author = File(root,"Author").apply { mkdir() }
        val series = File(author,"Series").apply { mkdir() }
        val book = File(series,"Book").apply { mkdir() }
        val other = File(series,"Other").apply { mkdir() }
        val foreign = File(author,"notes.txt").apply { writeText("keep") }
        val chain = AudioDirectoryChain.local(root,book)
        assertEquals(listOf(author,series,book),chain)
        chain.asReversed().forEach { it.delete() }
        assertFalse(book.exists())
        assertTrue(other.exists())
        assertTrue(series.exists())
        other.delete()
        chain.asReversed().forEach { it.delete() }
        assertFalse(series.exists())
        assertTrue(foreign.exists())
        foreign.delete()
        chain.asReversed().forEach { it.delete() }
        assertFalse(author.exists())
        assertTrue(root.exists())
        assertTrue(AudioDirectoryChain.local(root,root).isEmpty())
        assertTrue(AudioDirectoryChain.local(root,File(root.parentFile,"outside/Book")).isEmpty())
    }
}
