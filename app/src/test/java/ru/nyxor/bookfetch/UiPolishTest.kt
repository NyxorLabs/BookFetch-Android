package ru.nyxor.bookfetch

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.YandexCatalogProvider

class UiPolishTest {
    @Test fun previousTransferCountersNeverMeasureFinalization() {
        val row=DownloadJobEntity("id","yandex","AudioBook:fixture","Fixture",createdAt=1,
            state=QueueStates.RUNNING,stage="download",chaptersDone=13,chaptersTotal=13,
            bytesDownloaded=1000,totalBytes=1000,chapterBytes=100,chapterTotalBytes=100)
        assertEquals(1f,requireNotNull(DownloadPresentation.activeFraction(row)),0.0001f)
        for(stage in listOf("save","prepare","metadata","audio_cover","audio_metadata","audio_merge_finalize","validate")) {
            assertNull(stage,DownloadPresentation.activeFraction(row.copy(stage=stage)))
            assertNull(stage,jobNotificationPercent(row.copy(stage=stage)))
        }
        assertNull(DownloadPresentation.activeFraction(row.copy(state=QueueStates.CANCELLING)))
        assertEquals(1f,requireNotNull(DownloadPresentation.retainedFraction(row.copy(state=QueueStates.PAUSED))),0.0001f)
        assertNull(aggregateNotificationPercent(listOf(row,row.copy(id="other"))))
    }

    @Test fun actualEditionMetadataIsOptionalAndDistinctIdsAreNotCollapsed() {
        val result=YandexCatalogProvider.normalize(JSONObject("""{"data":{"search":{"page":[
            {"__typename":"AudioBook","book":{"uuid":"a","name":"Same","publisher":{"name":" Publisher "},"translators":[{"name":"Translator"},{"name":123}]},"narrators":[{"name":"Reader A"},{"name":"Reader A"}]},
            {"__typename":"AudioBook","book":{"uuid":"b","name":"Same"},"narrators":[{"name":"Reader B"}]},
            {"__typename":"TextBook","book":{"uuid":"c","name":"Same"}}
        ]}}}"""))
        assertEquals(3,result.books.size)
        assertEquals("Publisher",result.books[0].publisher)
        assertEquals(listOf("Translator"),result.books[0].translators)
        assertEquals(listOf("Reader A"),result.books[0].narrators)
        assertEquals(listOf("Reader B"),result.books[1].narrators)
        assertNull(result.books[2].publisher)
        assertTrue(result.books[2].narrators.isEmpty())
    }
}
