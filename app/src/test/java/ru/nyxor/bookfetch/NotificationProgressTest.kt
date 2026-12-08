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
        assertEquals(25,jobNotificationPercent(row.copy(bookId="AudioBook:book",bookKind="AudioBook",chaptersDone=2,
            chaptersTotal=10,chapterBytes=50,chapterTotalBytes=100)))
        assertNull(jobNotificationPercent(row.copy(stage="save")))
    }

    @Test fun chapterAndOverallCountersAreIndependentAndStageBoundariesAreImmediate() {
        val row = DownloadJobEntity("id","yandex","AudioBook:book","Title",createdAt=1,
            state=QueueStates.RUNNING,stage="audio_transcode",chaptersDone=13,chaptersTotal=13,
            currentChapter=2,chapterBytes=1360,chapterTotalBytes=13000,
            audioContainer="mp3",audioEncoding="vbr4",transcodeChapterPermille=360,
            transcodeStartedAtMs=1000,transcodeReusedChapters=0)
        val snapshot=NotificationSnapshot(listOf(row),0)
        assertEquals(36,notificationChapterPercent(row))
        assertEquals(10,jobNotificationPercent(row))
        assertNull(notificationChapterPercent(row.copy(transcodeChapterPermille=null)))
        assertNull(notificationChapterPercent(row.copy(stage="save")))
        assertNull(jobNotificationPercent(row.copy(stage="save")))
        assertTrue(snapshot.needsClock)
        assertEquals(snapshot.key,NotificationSnapshot(listOf(row.copy(chapterBytes=1400)),0).key)
        assertNotEquals(snapshot.key,NotificationSnapshot(listOf(row.copy(currentChapter=3)),0).key)
        assertNotEquals(snapshot.key,NotificationSnapshot(listOf(row.copy(stage="save")),0).key)
        assertNotEquals(snapshot.key,NotificationSnapshot(listOf(row.copy(state=QueueStates.PAUSING)),0).key)
        assertNotEquals(snapshot.key,NotificationSnapshot(listOf(row),1).key)
        assertFalse(NotificationSnapshot(listOf(row,row.copy(id="other")),0).needsClock)
    }

    @Test fun transferUsesIndependentChapterAndBookProgressWithoutConversionTiming() {
        val row=DownloadJobEntity("id","yandex","AudioBook:book","Book",createdAt=1,
            state=QueueStates.RUNNING,stage="download",chaptersDone=1,chaptersTotal=10,
            currentChapter=2,chapterBytes=50,chapterTotalBytes=100)
        assertEquals(50,notificationChapterPercent(row))
        assertEquals(15,jobNotificationPercent(row))
        assertNull(notificationChapterPercent(row.copy(chapterTotalBytes=null)))
        assertNull(notificationChapterPercent(row.copy(currentChapter=null)))
        assertNull(notificationChapterPercent(row.copy(stage="metadata_network_retry")))
        assertNull(jobNotificationPercent(row.copy(stage="metadata_network_retry")))
        assertFalse(NotificationSnapshot(listOf(row),0).needsClock)
        assertEquals(50,notificationChapterPercent(row.copy(stage="audio_network_retry")))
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
