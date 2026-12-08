package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookKind

class ProviderDownloadRequestTest {
    @Test fun preservesAllTransferInputs() {
        val row = DownloadJobEntity("job","another","opaque","Title",createdAt=1,
            state="PAUSED", bytesDownloaded=123, exportAuthorized=true, coverUrl="https://example.org/cover",
            chaptersDone=2, chaptersTotal=5, audioQuality="min", mergeAudio=true,
            audioContainer="m4b", audioEncoding="vbr4", comicFormat="pdf", bookKind=BookKind.AUDIO)
        assertEquals(ProviderDownloadRequest("job","another","opaque","Title",BookKind.AUDIO,
            true,"https://example.org/cover",123,2,5,"min",true,"m4b","vbr4","pdf"),
            row.toProviderDownloadRequest())
    }
}
