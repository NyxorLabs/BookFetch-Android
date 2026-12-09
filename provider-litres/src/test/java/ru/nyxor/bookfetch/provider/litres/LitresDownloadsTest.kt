package ru.nyxor.bookfetch.provider.litres

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.*
import ru.nyxor.bookfetch.provider.BookKind

class LitresDownloadsTest {
    private fun job(kind: String = BookKind.TEXT, provider: String = "litres", authorized: Boolean = true) =
        ProviderDownloadRequest("job", provider, "123", "Test", kind, authorized,
            null, 0L, null, null, null, false, null, null, null, "epub")

    @Test fun textDelegatesUnchanged() = runBlocking {
        val original = job()
        var called = false
        val router = LitresDownloads(ProviderTransfer { request, folder, _ ->
            assertSame(original, request)
            assertEquals("folder", folder)
            called = true
            throw EpubFailure("test_delegate")
        })
        try {
            router.download(original, "folder") {}
            fail("Expected delegated failure")
        } catch (e: EpubFailure) { assertEquals("test_delegate", e.code) }
        assertTrue(called)
    }

    @Test fun unsupportedKindsAndForeignJobsNeverReachEbook() = runBlocking {
        val router = LitresDownloads(ProviderTransfer { _, _, _ ->
            throw AssertionError("Unexpected ebook transfer")
        })
        val cases = listOf(
            job(BookKind.AUDIO) to "unavailable",
            job(BookKind.COMIC) to "unavailable",
            job(BookKind.SERIAL) to "unavailable",
            job(BookKind.UNKNOWN) to "unavailable",
            job(provider = "yandex") to "unavailable",
            job(authorized = false) to "consent"
        )
        for ((request, code) in cases) {
            try {
                router.download(request, null) {}
                fail("Expected refusal")
            } catch (e: EpubFailure) { assertEquals(code, e.code) }
        }
    }
}
