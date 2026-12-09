package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class SingleFileNamesTest {
    @Test fun countersAlwaysPrecedeExtensionForEveryBookFormat() {
        for(ext in listOf("cbz","pdf","epub","txt","fb2","fb2.zip")) {
            val name="Автор - Книга. Том 1.$ext"
            val first="Автор - Книга. Том 1 (1).$ext"
            val second="Автор - Книга. Том 1 (2).$ext"
            assertEquals(name,SingleFileNames.available(name,emptyList()))
            assertEquals(first,SingleFileNames.available(name,listOf(name)))
            assertEquals(second,SingleFileNames.available(name,listOf(name,first)))
            SingleFileNames.checkExtension(name,second)
            assertThrows(EpubFailure::class.java) { SingleFileNames.checkExtension(name,"$name (1)") }
        }
    }

    @Test fun compoundFb2ZipSuffixMustRemainIntact() {
        assertEquals("Book (1).fb2.zip",SingleFileNames.available("Book.fb2.zip",listOf("BOOK.FB2.ZIP")))
        assertThrows(EpubFailure::class.java) { SingleFileNames.checkExtension("Book.fb2.zip","Book.zip") }
        assertThrows(EpubFailure::class.java) { SingleFileNames.checkExtension("Book.fb2.zip","Book.fb2 (1).zip") }
    }

    @Test fun occupiedNamesAreCaseInsensitiveAndOtherFormatsAreIndependent() {
        assertEquals("Book (2).cbz",SingleFileNames.available("Book.cbz",listOf("BOOK.CBZ","book (1).CBZ","Book (3).cbz")))
        assertEquals("Book.pdf",SingleFileNames.available("Book.pdf",listOf("Book.cbz","Book (1).cbz")))
        assertEquals("Book (1).cbz",SingleFileNames.available("Book.cbz",listOf("Book.cbz","Book (2).cbz")))
    }

    @Test fun rejectsMalformedProviderNamesAndExhaustedCounters() {
        for(actual in listOf(null,"","Book.cbz (1)","Book.zip","../Book.cbz","dir\\Book.cbz",".cbz")) {
            assertThrows(EpubFailure::class.java) { SingleFileNames.checkExtension("Book.cbz",actual) }
        }
        SingleFileNames.checkExtension("Book.cbz","Book (3).CBZ")
        assertThrows(EpubFailure::class.java) { SingleFileNames.candidate("Book.cbz",10000) }
        assertThrows(EpubFailure::class.java) { SingleFileNames.available("Book.cbz",(0..9999).map { SingleFileNames.candidate("Book.cbz",it) }) }
    }
}
