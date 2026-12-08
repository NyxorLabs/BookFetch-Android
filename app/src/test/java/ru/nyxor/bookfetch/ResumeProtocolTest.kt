package ru.nyxor.bookfetch

import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ResumeProtocolTest {
    @Test fun requiresStrongValidatorAndExactRange() {
        val p = PartialTransfer(100, 1000, "\"v1\"")
        assertTrue(ResumeProtocol.validRange(p, "\"v1\"", "bytes 100-999/1000", 900))
        assertFalse(ResumeProtocol.validRange(p, "\"v2\"", "bytes 100-999/1000", 900))
        assertFalse(ResumeProtocol.validRange(p, "\"v1\"", "bytes 99-999/1000", 901))
        assertFalse(ResumeProtocol.validRange(p, "\"v1\"", "bytes 100-999/1001", 900))
        assertFalse(ResumeProtocol.validRange(p, "\"v1\"", "bytes 100-999/1000", 899))
        assertNull(ResumeProtocol.strongEtag("W/\"v1\""))
    }
    @Test fun cacheIsBoundToBookAndCredentialAndCanBeCleared() {
        val dir = Files.createTempDirectory("partials").toFile()
        try {
            val cache = EpubPartialCache(dir)
            val id = UUID.randomUUID().toString()
            val binding = cache.identity("book", "synthetic-token")
            cache.begin(id, binding, "\"v1\"", 1000)
            cache.file(id).writeBytes(ByteArray(100))
            assertEquals(PartialTransfer(100,1000,"\"v1\""), cache.load(id, binding))
            assertNull(cache.load(id, cache.identity("book", "different-token")))
            assertNull(cache.load(id, cache.identity("other", "synthetic-token")))
            cache.clear(id)
            assertNull(cache.load(id))
            assertFalse(cache.file(id).exists())
        } finally { dir.deleteRecursively() }
    }
    @Test fun largeTransferRetainsExactLongLengthAndRange() {
        val dir = Files.createTempDirectory("large-partials").toFile()
        try {
            val cache = EpubPartialCache(dir)
            val id = UUID.randomUUID().toString()
            val binding = cache.identity("book","fixture")
            val total = 6L*1024*1024*1024
            cache.begin(id,binding,"\"v1\"",total)
            cache.file(id).writeBytes(ByteArray(100))
            val saved = requireNotNull(cache.load(id,binding))
            assertEquals(PartialTransfer(100,total,"\"v1\""),saved)
            assertTrue(ResumeProtocol.validRange(saved,"\"v1\"","bytes 100-${total-1}/$total",total-100))
            assertFalse(ResumeProtocol.validRange(saved,"\"v1\"","bytes 100-${total-2}/$total",total-100))
        } finally { dir.deleteRecursively() }
    }

    @Test fun weakOrMissingValidatorsCannotBeResumed() {
        val dir = Files.createTempDirectory("partials").toFile()
        try {
            val cache = EpubPartialCache(dir)
            val id = UUID.randomUUID().toString()
            cache.begin(id, cache.identity("book","fixture"), "W/\"v1\"", 1000)
            cache.file(id).writeBytes(ByteArray(100))
            assertNull(cache.load(id))
        } finally { dir.deleteRecursively() }
    }
}
