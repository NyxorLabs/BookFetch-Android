package ru.nyxor.bookfetch

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class TransferBytesTest {
    @Test fun countsBeyondPreviousQuotasButRejectsCorruptLengthAndOverflow() {
        val start=5L*1024*1024*1024
        assertEquals(start+65536,TransferBytes.advance(start,65536,null,"invalid"))
        assertEquals(start+65536,TransferBytes.advance(start,65536,start+65536,"invalid"))
        assertEquals("invalid",assertThrows(EpubFailure::class.java) {
            TransferBytes.advance(start,65536,start+65535,"invalid")
        }.code)
        assertThrows(EpubFailure::class.java) { TransferBytes.advance(Long.MAX_VALUE,1,null,"invalid") }
        assertThrows(IllegalArgumentException::class.java) { TransferBytes.sum(listOf(Long.MAX_VALUE,1L)) }
    }

    @Test fun expansionProtectionScalesRatherThanRejectingLargeOrdinaryArchives() {
        assertEquals(300L*1024*1024,TransferBytes.expandedBudget(1024))
        assertTrue(TransferBytes.expandedBudget(500L*1024*1024)>500L*1024*1024)
        assertEquals(Long.MAX_VALUE,TransferBytes.expandedBudget(Long.MAX_VALUE))
    }

    @Test fun knownRemainingBytesAreComparedWithActualUsableSpace() {
        val dir=Files.createTempDirectory("transfer-space").toFile()
        try {
            val target=java.io.File(dir,"test.part")
            TransferBytes.requireSpace(target,null)
            TransferBytes.requireSpace(target,0)
            assertEquals("storage_full",assertThrows(EpubFailure::class.java) {
                TransferBytes.requireSpace(target,Long.MAX_VALUE)
            }.code)
            assertFalse(target.exists())
        } finally { dir.deleteRecursively() }
    }
}
