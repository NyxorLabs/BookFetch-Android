package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookKind

class ProviderDownloadRequestTest {
    @Test fun selectedEbookFormatSurvivesTransferAndQueueReset() {
        for (format in ru.nyxor.bookfetch.provider.EbookFormat.entries) {
            val row=DownloadJobEntity("job","fixture","opaque","Title",createdAt=1,
                state="PAUSED",exportAuthorized=true,bookKind=BookKind.TEXT,ebookFormat=format.id)
            assertEquals(format.id,row.toProviderDownloadRequest().ebookFormat)
            assertEquals(format.id,QueueStates.reset(row).toProviderDownloadRequest().ebookFormat)
        }
        val legacy=DownloadJobEntity("old","yandex","TextBook:1","Title",createdAt=1)
        assertNull(legacy.toProviderDownloadRequest().ebookFormat)
    }

    @Test fun preservesAllTransferInputs() {
        val row = DownloadJobEntity("job","another","opaque","Title",createdAt=1,
            state="PAUSED", bytesDownloaded=123, exportAuthorized=true, coverUrl="https://example.org/cover",
            chaptersDone=2, chaptersTotal=5, audioQuality="min", mergeAudio=true,
            audioContainer="m4b", audioEncoding="vbr4", comicFormat="pdf", bookKind=BookKind.AUDIO)
        assertEquals(ProviderDownloadRequest("job","another","opaque","Title",BookKind.AUDIO,
            true,"https://example.org/cover",123,2,5,"min",true,"m4b","vbr4","pdf", audioOutput=AudioSelection(AudioSaveMode.M4B)),
            row.toProviderDownloadRequest())
    }
}
