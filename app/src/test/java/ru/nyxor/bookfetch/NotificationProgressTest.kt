package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class NotificationProgressTest {
    @Test fun singleJobNotificationUsesActualMergeAndVerificationCounters() {
        val row = DownloadJobEntity("id","yandex","AudioBook:book","Title",createdAt=1,
            state=QueueStates.RUNNING,stage="audio_merge",chaptersDone=82,chaptersTotal=82,
            bytesDownloaded=400000000L,totalBytes=400000000L,chapterBytes=34,chapterTotalBytes=82)
        assertEquals(41,jobNotificationPercent(row))
        assertEquals(50,jobNotificationPercent(row.copy(stage="audio_transcode",chapterBytes=41000,chapterTotalBytes=82000)))
        assertEquals(0,jobNotificationPercent(row.copy(chapterBytes=0)))
        assertEquals(100,jobNotificationPercent(row.copy(chapterBytes=82)))
        assertNull(jobNotificationPercent(row.copy(stage="audio_merge_finalize")))
        assertEquals(50,jobNotificationPercent(row.copy(stage="audio_merge_verify",chapterBytes=500,chapterTotalBytes=1000)))
        assertNull(jobNotificationPercent(row.copy(stage="audio_merge_verify",chapterTotalBytes=null)))
        assertNull(jobNotificationPercent(row.copy(state=QueueStates.CANCELLING)))
        assertNull(aggregateNotificationPercent(listOf(row,row.copy(id="other",stage="download"))))
    }

    @Test fun existingDownloadNotificationProgressStillWorks() {
        val row = DownloadJobEntity("id","yandex","TextBook:book","Title",createdAt=1,
            state=QueueStates.RUNNING,stage="download",bytesDownloaded=650,totalBytes=1000)
        assertEquals(65,jobNotificationPercent(row))
        assertEquals(25,jobNotificationPercent(row.copy(bookId="AudioBook:book",chaptersDone=2,
            chaptersTotal=10,chapterBytes=50,chapterTotalBytes=100)))
        assertNull(jobNotificationPercent(row.copy(stage="save")))
    }

    @Test fun indeterminateWhenTotalUnknown() {
        assertNull(notificationPercent(12, null))
        assertNull(notificationPercent(12, 0))
    }
    @Test fun percentClampsAndHandlesLargeCounters() {
        assertEquals(65, notificationPercent(650, 1000))
        assertEquals(0, notificationPercent(-1, 1000))
        assertEquals(100, notificationPercent(1200, 1000))
        assertEquals(100, notificationPercent(Long.MAX_VALUE, Long.MAX_VALUE))
    }
}
